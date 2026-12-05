package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.h2.api.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 验证真实流水 Mapper 的映射与事务参与，不模拟入账 Service 或宣称 MySQL 并发已通过。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-coin-dao;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
    }
)
class CoinTransactionDaoTest {

    @Autowired
    CoinTransactionDao coins;

    @Autowired
    WalletDao wallets;

    @Autowired
    JdbcTemplate db;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    /** 每项测试清理合成流水与钱包，使用应用实际事务管理器。 */
    @BeforeEach
    void resetLedger() {
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        transaction = new TransactionTemplate(transactionManager);
    }

    /** 八个字段完整往返，包含固定来源枚举及超出 int 和 JavaScript 精度范围的 long。 */
    @Test
    void insertsAndRestoresRecordAndEnum() {
        var row = sample("alice", "achievement:first_plan", 2147483648L, 2, 9007199254740993L);
        wallets.insertMissing("alice", 1000);
        assertEquals(1, insertInTransaction(row));
        var restored = findInTransaction("alice", "achievement:first_plan");
        assertEquals(row, restored);
        assertSame(CoinSource.ACHIEVEMENT, restored.sourceType());
    }

    /** 查不到来源时返回 null，查询本身不创建流水或改写钱包版本。 */
    @Test
    void missingLookupDoesNotWrite() {
        wallets.insertMissing("alice", 1000);
        assertNull(findInTransaction("alice", "achievement:first_plan"));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
        assertEquals(0, wallets.find("alice").version());
        assertEquals(0, wallets.find("alice").balance());
    }

    /** 相同来源在不同账号独立，账号和来源大小写精确匹配，SQL 片段只能作为参数。 */
    @Test
    void sourceQueriesAreAccountScopedAndParameterized() {
        wallets.insertMissing("alice", 1000);
        wallets.insertMissing("Alice", 1000);
        wallets.insertMissing("bob", 1000);
        var alice = sample("alice", "achievement:first_plan", 1, 1, 1);
        var upperAccount = sample("Alice", "achievement:first_plan", 1, 2, 2);
        var bob = sample("bob", "achievement:first_plan", 1, 1, 1);
        var upperSource = sample("alice", "achievement:FIRST_PLAN", 2, 2, 3);
        insertInTransaction(alice);
        insertInTransaction(upperAccount);
        insertInTransaction(bob);
        insertInTransaction(upperSource);
        assertEquals(alice, findInTransaction("alice", "achievement:first_plan"));
        assertEquals(upperAccount, findInTransaction("Alice", "achievement:first_plan"));
        assertEquals(bob, findInTransaction("bob", "achievement:first_plan"));
        assertEquals(upperSource, findInTransaction("alice", "achievement:FIRST_PLAN"));
        assertNull(findInTransaction("ALICE", "achievement:first_plan"));
        assertNull(findInTransaction("alice' OR '1'='1", "achievement:first_plan"));
        assertNull(findInTransaction("alice", "achievement:first_plan' OR '1'='1"));
        assertEquals(
            4,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 重复来源及重复版本均向上抛出唯一键异常，不使用忽略插入或覆盖历史的 SQL。 */
    @Test
    void duplicateSourceAndVersionAreNotSilentlyIgnored() {
        wallets.insertMissing("alice", 1000);
        var original = sample("alice", "achievement:first_plan", 1, 1, 1);
        insertInTransaction(original);
        var duplicateSource = sample("alice", "achievement:first_plan", 2, 2, 3);
        assertThrows(DuplicateKeyException.class, () -> insertInTransaction(duplicateSource));
        var duplicateVersion = sample("alice", "achievement:ten_plans", 1, 2, 3);
        assertThrows(DuplicateKeyException.class, () -> insertInTransaction(duplicateVersion));
        assertEquals(original, findInTransaction("alice", "achievement:first_plan"));
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 同一外层事务失败时，钱包初始化与流水插入都回滚，不会各自提交。 */
    @Test
    void walletAndLedgerJoinSameOuterTransaction() {
        var row = sample("alice", "achievement:first_plan", 1, 1, 1);
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                wallets.insertMissing("alice", 1000);
                assertNotNull(wallets.findForUpdate("alice"));
                assertEquals(1, coins.insert(row));
                assertEquals(
                    row,
                    coins.findBySourceForUpdate(
                        "alice",
                        CoinSource.ACHIEVEMENT,
                        row.sourceReference()
                    )
                );
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertNull(wallets.find("alice"));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 第二连接先可更新流水，来源查询加锁后更新超时，事务结束后恢复写入。 */
    @Test
    void sourceLookupReallyLocksLedgerAndReleasesItAtCommit() {
        wallets.insertMissing("alice", 1000);
        var row = sample("alice", "achievement:first_plan", 1, 1, 1);
        insertInTransaction(row);
        transaction.executeWithoutResult(status -> {
            assertNotNull(wallets.findForUpdate("alice"));
            try (var contender = dataSource.getConnection()) {
                try (var options = contender.createStatement()) {
                    options.execute("SET LOCK_TIMEOUT 100");
                    try (
                        var update = contender.prepareStatement(
                            "UPDATE growth_coin_transaction SET created_at=? WHERE id=?"
                        )
                    ) {
                        update.setString(2, row.id());
                        update.setLong(1, 2000);
                        assertEquals(1, update.executeUpdate());
                        var locked = coins.findBySourceForUpdate(
                            "alice",
                            CoinSource.ACHIEVEMENT,
                            row.sourceReference()
                        );
                        assertNotNull(locked);
                        assertEquals(2000, locked.createdAt());
                        update.setLong(1, 3000);
                        var failure = assertThrows(SQLException.class, update::executeUpdate);
                        assertEquals(ErrorCode.LOCK_TIMEOUT_1, failure.getErrorCode());
                    } finally {
                        options.execute("SET LOCK_TIMEOUT 1000");
                    }
                }
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
        assertEquals(
            1,
            db.update("UPDATE growth_coin_transaction SET created_at=3000 WHERE id=?", row.id())
        );
        assertEquals(3000, findInTransaction("alice", row.sourceReference()).createdAt());
    }

    /** 创建合成 Mapper 样本，不通过此方法模拟钱包入账或余额计算。 */
    private CoinTransactionEntity sample(
        String account,
        String source,
        long version,
        long delta,
        long balanceAfter
    ) {
        return new CoinTransactionEntity(
            UUID.randomUUID().toString(),
            account,
            version,
            CoinSource.ACHIEVEMENT,
            source,
            delta,
            balanceAfter,
            1785744000000L
        );
    }

    /** 测试按约定先锁钱包再写流水，金额计算和幂等业务仍留给后续 Service。 */
    private int insertInTransaction(CoinTransactionEntity row) {
        return transaction.execute(status -> {
            assertNotNull(wallets.findForUpdate(row.accountId()));
            return coins.insert(row);
        });
    }

    /** 在同一事务中先尝试锁定指定账号钱包，再按完整来源键读取流水。 */
    private CoinTransactionEntity findInTransaction(String account, String source) {
        return transaction.execute(status -> {
            wallets.findForUpdate(account);
            return coins.findBySourceForUpdate(account, CoinSource.ACHIEVEMENT, source);
        });
    }
}
