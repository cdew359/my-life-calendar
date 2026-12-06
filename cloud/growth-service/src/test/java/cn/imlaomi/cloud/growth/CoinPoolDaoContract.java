package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.entity.*;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** H2 与 MySQL 共用同一组真实 Mapper 契约，所有测试仅在独立测试库执行。 */
abstract class CoinPoolDaoContract {

    static final LocalDate START = LocalDate.of(2026, 12, 5);
    static final long NOW = 1796428800000L;

    @Autowired
    CoinPoolDao pools;

    @Autowired
    CoinIssueDao issues;

    @Autowired
    CoinRequestDao requests;

    @Autowired
    WalletDao wallets;

    @Autowired
    CoinTransactionDao coins;

    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager manager;

    /** 清理本次隔离库的依赖记录，不重新创建表或修改其他数据库。 */
    @BeforeEach
    void resetRows() {
        db.update("DELETE FROM growth_coin_request");
        db.update("DELETE FROM growth_coin_issue");
        db.update("DELETE FROM growth_coin_pool");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        wallets.insertMissing("alice", NOW);
        wallets.insertMissing("Alice", NOW);
        wallets.insertMissing("bob", NOW);
    }

    /** 缺失查询不建池、不发币，显式初始化不允许覆盖已有上线日期。 */
    @Test
    void explicitInitializationAndReadOnlyMissingLookup() {
        assertNull(pools.find());
        assertNull(issues.findByDate(START));
        assertNull(requests.find("alice", id()));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_coin_pool", Integer.class));
        assertEquals(1, pools.insertInitial(START, NOW));
        var row = pools.find();
        assertEquals(new CoinPoolEntity("daily", START, null, 0, 0, 0, 0, NOW, NOW), row);
        rejected(() -> pools.insertInitial(START.plusDays(10), NOW + 1));
        assertEquals(row, pools.find());
    }

    /** 发行日期与完整池记录往返，批次日期和数量必须连续匹配且有版本保护。 */
    @Test
    void recordsConsecutiveIssueBatchesAndRejectsStaleOrInvalidUpdates() {
        pools.insertInitial(START, NOW);
        issueDays(3);
        var row = pools.find();
        assertEquals(START.plusDays(2), row.issuedThrough());
        assertEquals(3, row.totalIssued());
        assertEquals(3, row.available());
        assertEquals(1, row.version());
        assertEquals(3, issues.listBetween(START, START.plusDays(2)).size());
        assertEquals(new CoinIssueEntity("daily", START, 1, NOW + 1), issues.findByDate(START));
        assertEquals(0, pools.recordIssues(0, START.plusDays(3), 1, NOW + 2));
        assertEquals(0, pools.recordIssues(1, START.plusDays(5), 1, NOW + 2));
        assertEquals(0, pools.recordIssues(1, START.plusDays(1), 1, NOW + 2));
        assertEquals(0, pools.recordIssues(1, START.plusDays(34), 32, NOW + 2));
        assertEquals(0, pools.recordIssues(1, START.plusDays(3), 0, NOW + 2));
        assertEquals(row, pools.find());
        issueDays(31);
        assertEquals(34, pools.find().available());
        assertEquals(START.plusDays(33), pools.find().issuedThrough());
    }

    /** 数据库直接拒绝负库存、破坏守恒的计数和不连续日期。 */
    @Test
    void protectsPoolAccountingConstraints() {
        pools.insertInitial(START, NOW);
        rejected(() -> db.update("UPDATE growth_coin_pool SET available=-1"));
        rejected(() -> db.update("UPDATE growth_coin_pool SET total_claimed=1"));
        rejected(() ->
            db.update(
                "UPDATE growth_coin_pool SET total_issued=2,available=2,issued_through=?",
                START
            )
        );
        rejected(() -> db.update("UPDATE growth_coin_pool SET version=-1"));
        rejected(() -> db.update("UPDATE growth_coin_pool SET pool_id='other'"));
        assertEquals(0, pools.find().available());
    }

    /** 每天只允许一枚和一个凭据，重复及外键错误不覆盖原记录。 */
    @Test
    void protectsIssueUniquenessAmountAndForeignKey() {
        pools.insertInitial(START, NOW);
        var row = new CoinIssueEntity("daily", START, 1, NOW);
        assertEquals(1, issues.insert(row));
        rejected(() -> issues.insert(new CoinIssueEntity("daily", START, 1, NOW + 1)));
        rejected(() -> issues.insert(new CoinIssueEntity("daily", START.plusDays(1), 2, NOW)));
        rejected(() -> issues.insert(new CoinIssueEntity("missing", START, 1, NOW)));
        assertEquals(row, issues.findByDate(START));
        assertTrue(issues.listBetween(START.plusDays(1), START.plusDays(2)).isEmpty());
    }

    /** 一枚只可被条件扣减一次，过期版本、空库存和版本溢出都返回零。 */
    @Test
    void conditionalClaimProtectsInventoryVersionAndOverflow() {
        pools.insertInitial(START, NOW);
        assertEquals(0, pools.tryClaim(0, NOW + 1));
        issueDays(1);
        assertEquals(0, pools.tryClaim(0, NOW + 2));
        assertEquals(1, pools.tryClaim(1, NOW + 2));
        assertEquals(0, pools.tryClaim(2, NOW + 3));
        assertEquals(0, pools.find().available());
        assertEquals(1, pools.find().totalClaimed());
        issueDays(1);
        db.update("UPDATE growth_coin_pool SET version=?", Long.MAX_VALUE);
        var before = pools.find();
        assertEquals(0, pools.tryClaim(Long.MAX_VALUE, NOW + 4));
        assertEquals(0, pools.recordIssues(Long.MAX_VALUE, START.plusDays(2), 1, NOW + 4));
        assertEquals(before, pools.find());
    }

    /** 无库存终态的空值保持为空，账号及大小写各自隔离，SQL 参数不拼接。 */
    @Test
    void mapsSoldOutNullsAndIsolatesRequestOwners() {
        String requestId = id();
        var row = soldOut("alice", requestId);
        assertEquals(1, requests.insert(row));
        assertEquals(row, requests.find("alice", requestId));
        assertNull(requests.find("Alice", requestId));
        assertNull(requests.find("bob", requestId));
        assertNull(requests.find("alice' OR '1'='1", requestId));
        assertNull(requests.find("alice", "' OR '1'='1"));
        assertEquals(1, requests.insert(soldOut("bob", requestId)));
        rejected(() -> requests.insert(row));
        assertEquals(
            row,
            transaction().execute(status -> requests.findForUpdate("alice", requestId))
        );
    }

    /** 成功终态关联本人真实流水，拒绝重复关联和跨账号挪用。 */
    @Test
    void mapsSuccessfulResultAndEnforcesLedgerOwnership() {
        String transactionId = ledger("alice", 1);
        var row = new CoinRequestEntity(
            "alice",
            id(),
            CoinRequestOperation.COIN_CLAIM,
            "a".repeat(64),
            CoinRequestState.SUCCEEDED,
            transactionId,
            1,
            1L,
            1L,
            NOW + 1
        );
        assertEquals(1, requests.insert(row));
        assertEquals(row, requests.find("alice", row.requestId()));
        rejected(() ->
            requests.insert(
                new CoinRequestEntity(
                    "alice",
                    id(),
                    row.operation(),
                    row.fingerprint(),
                    row.status(),
                    transactionId,
                    1,
                    1L,
                    1L,
                    NOW + 1
                )
            )
        );
        rejected(() ->
            requests.insert(
                new CoinRequestEntity(
                    "bob",
                    id(),
                    row.operation(),
                    row.fingerprint(),
                    row.status(),
                    transactionId,
                    1,
                    1L,
                    1L,
                    NOW + 1
                )
            )
        );
        rejected(() -> db.update("DELETE FROM growth_coin_transaction WHERE id=?", transactionId));
    }

    /** 约束拒绝未知状态、非法 UUID/摘要以及成功与空值不匹配，不能插入 UNKNOWN。 */
    @Test
    void rejectsMalformedOrInconsistentTerminalResults() {
        String requestId = id();
        requests.insert(soldOut("alice", requestId));
        rejected(() -> db.update("UPDATE growth_coin_request SET status='UNKNOWN'"));
        rejected(() -> db.update("UPDATE growth_coin_request SET amount=1"));
        rejected(() -> db.update("UPDATE growth_coin_request SET balance_after=0"));
        rejected(() -> db.update("UPDATE growth_coin_request SET request_id='not-a-uuid'"));
        rejected(() -> db.update("UPDATE growth_coin_request SET fingerprint=?", "g".repeat(64)));
        rejected(() -> db.update("UPDATE growth_coin_request SET operation='BADGE_PURCHASE'"));
        rejected(() -> db.update("UPDATE growth_coin_request SET status='SUCCEEDED',amount=1"));
        assertEquals(soldOut("alice", requestId), requests.find("alice", requestId));
    }

    /** 数据库新增来源只接受一枚；原成就两枚仍可写，任意来源和负数不放行。 */
    @Test
    void keepsLedgerSourceAmountsRestricted() {
        ledger("alice", 1);
        rejected(() -> db.update("UPDATE growth_coin_transaction SET delta=2"));
        rejected(() -> db.update("UPDATE growth_coin_transaction SET delta=-1"));
        rejected(() ->
            db.update("UPDATE growth_coin_transaction SET source_type='BADGE_PURCHASE'")
        );
        coins.insert(
            new CoinTransactionEntity(
                id(),
                "bob",
                1,
                CoinSource.ACHIEVEMENT,
                "achievement:first_plan",
                2,
                2,
                NOW + 1
            )
        );
        assertEquals(
            2,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 外层回滚会同时撤销池变化、日期凭据和请求记录，DAO 不自行提交。 */
    @Test
    void participatesInCallerRollback() {
        pools.insertInitial(START, NOW);
        String requestId = id();
        assertThrows(IllegalStateException.class, () ->
            transaction().execute(status -> {
                assertNotNull(pools.findForUpdate());
                issues.insert(new CoinIssueEntity("daily", START, 1, NOW + 1));
                assertEquals(1, pools.recordIssues(0, START, 1, NOW + 1));
                requests.insert(soldOut("alice", requestId));
                throw new IllegalStateException("test rollback");
            })
        );
        assertEquals(0, pools.find().available());
        assertNull(issues.findByDate(START));
        assertNull(requests.find("alice", requestId));
    }

    /** 从数据库取得 Instant，转换后时刻与本次实际调用窗口相符。 */
    @Test
    void mapsDatabaseClockToInstant() {
        long before = System.currentTimeMillis();
        var now = transaction().execute(status -> pools.currentTime());
        assertNotNull(now);
        assertTrue(Math.abs(now.toEpochMilli() - before) < 5000);
    }

    /** 在测试事务内模拟连续日期凭据及池更新，尚不是完整发行 Service。 */
    void issueDays(int amount) {
        transaction().executeWithoutResult(status -> {
            var pool = pools.findForUpdate();
            var from =
                pool.issuedThrough() == null
                    ? pool.issuanceStartDate()
                    : pool.issuedThrough().plusDays(1);
            for (int i = 0; i < amount; i++) issues.insert(
                new CoinIssueEntity("daily", from.plusDays(i), 1, NOW + 1)
            );
            assertEquals(
                1,
                pools.recordIssues(pool.version(), from.plusDays(amount - 1), amount, NOW + 1)
            );
        });
    }

    /** 测试专用流水数据，只证明 DAO 约束映射，不冒充已实现钱包抢领业务。 */
    String ledger(String account, long version) {
        String transactionId = id();
        coins.insert(
            new CoinTransactionEntity(
                transactionId,
                account,
                version,
                CoinSource.POOL_CLAIM,
                "coin-claim:" + id(),
                1,
                version,
                NOW + 1
            )
        );
        return transactionId;
    }

    /** 创建没有任何成功入账字段的固定无库存终态。 */
    CoinRequestEntity soldOut(String account, String requestId) {
        return new CoinRequestEntity(
            account,
            requestId,
            CoinRequestOperation.COIN_CLAIM,
            "a".repeat(64),
            CoinRequestState.SOLD_OUT,
            null,
            0,
            null,
            null,
            NOW + 1
        );
    }

    /** 创建真实 Spring 事务模板，数据访问均经 MyBatis 执行。 */
    TransactionTemplate transaction() {
        return new TransactionTemplate(manager);
    }

    /** 为合成请求和流水生成规范 UUID。 */
    String id() {
        return UUID.randomUUID().toString();
    }

    /** 仅接受真实完整性错误，SQL 语法错误不能冒充约束测试通过。 */
    void rejected(Executable operation) {
        var failure = assertThrows(DataAccessException.class, operation);
        Throwable cause = failure;
        while (cause != null && !(cause instanceof SQLException)) cause = cause.getCause();
        assertInstanceOf(SQLException.class, cause);
        var sql = (SQLException) cause;
        assertTrue(
            sql.getSQLState().startsWith("23") || sql.getErrorCode() == 3819,
            "Expected integrity violation, got " + sql.getSQLState()
        );
    }
}
