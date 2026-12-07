package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.dto.WalletPostingResult;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import cn.imlaomi.cloud.growth.service.WalletService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实 Spring 事务代理、MyBatis 和隔离 H2 验证钱包业务，不模拟 DAO 或访问真实账号。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-wallet-service;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
    }
)
class WalletServiceTest {

    @Autowired
    WalletService service;

    @Autowired
    WalletDao wallets;

    @Autowired
    CoinTransactionDao coins;

    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    /** 只清理当前隔离库中的合成钱包和流水，恢复每项测试的事务入口。 */
    @BeforeEach
    void resetWallets() {
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        transaction = new TransactionTemplate(transactionManager);
    }

    /** 零余额来自合法账号尚无钱包的真实状态，读取不会生成钱包或流水。 */
    @Test
    void absentBalanceIsZeroWithoutCreatingRows() {
        assertEquals(0, service.balance("alice"));
        assertNull(wallets.find("alice"));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 一枚和两枚奖励按顺序累加，钱包版本、流水合计和同笔时间一致。 */
    @Test
    void postsSmallAndLargeRewardsWithMatchingSnapshots() {
        var first = post(command("alice", "first_plan", 1));
        var second = post(command("alice", "ten_plans", 2));
        assertFalse(first.replayed());
        assertFalse(second.replayed());
        assertEquals(1, first.balanceAfter());
        assertEquals(1, first.walletVersion());
        assertEquals(3, second.balanceAfter());
        assertEquals(2, second.walletVersion());
        assertEquals(UUID.fromString(first.transactionId()).toString(), first.transactionId());
        assertNotEquals(first.transactionId(), second.transactionId());
        assertTrue(first.createdAt() > 0);
        assertEquals(second.createdAt(), wallets.find("alice").updatedAt());
        transaction.executeWithoutResult(status -> {
            service.lock("alice");
            var stored = coins.findBySourceForUpdate(
                "alice",
                CoinSource.ACHIEVEMENT,
                "achievement:ten_plans"
            );
            assertNotNull(stored);
            assertEquals(second.transactionId(), stored.id());
            assertEquals(2, stored.delta());
            assertEquals(3, stored.balanceAfter());
            assertEquals(2, stored.walletVersion());
            assertEquals(second.createdAt(), stored.createdAt());
        });
        assertTotals("alice", 3, 2);
    }

    /** 同事务和跨事务重复请求均返回原历史结果，其他奖励不会改写该结果。 */
    @Test
    void retriesReturnHistoricalResultWithoutFurtherWrites() {
        var request = command("alice", "first_plan", 1);
        var first = transaction.execute(status -> {
            var created = service.post(request);
            var replay = service.post(request);
            assertEquals(created.transactionId(), replay.transactionId());
            assertTrue(replay.replayed());
            return created;
        });
        assertNotNull(first);
        post(command("alice", "ten_plans", 2));
        var before = wallets.find("alice");
        var replay = post(request);
        assertEquals(
            new WalletPostingResult(
                first.transactionId(),
                CoinSource.ACHIEVEMENT,
                "achievement:first_plan",
                1,
                1,
                1,
                first.createdAt(),
                true
            ),
            replay
        );
        assertEquals(before, wallets.find("alice"));
        assertTotals("alice", 3, 2);
    }

    /** 已提交但调用方丢弃响应时，保留同一来源重试恢复结果，不发第二份奖励。 */
    @Test
    void committedOutcomeCanBeRecoveredWithSameReference() {
        post(command("alice", "first_plan", 1));
        var recovered = post(command("alice", "first_plan", 1));
        assertTrue(recovered.replayed());
        assertTotals("alice", 1, 1);
    }

    /** 相同来源换金额明确冲突，已有钱包和流水均保持原样。 */
    @Test
    void changedAmountForSameSourceIsRejected() {
        var first = post(command("alice", "first_plan", 1));
        var before = wallets.find("alice");
        var failure = assertThrows(ApiException.class, () ->
            post(command("alice", "first_plan", 2))
        );
        assertEquals(409, failure.status);
        assertEquals(before, wallets.find("alice"));
        assertEquals(
            first.transactionId(),
            post(command("alice", "first_plan", 1)).transactionId()
        );
        assertTotals("alice", 1, 1);
    }

    /** 非法账号、来源、来源键或金额在初始化钱包前拒绝，不能靠换配置版本重新领奖。 */
    @Test
    void invalidCommandsDoNotCreateRows() {
        List<WalletPostingCommand> invalid = new ArrayList<>();
        invalid.add(null);
        for (String account : List.of("", "a".repeat(49), "alice' OR '1'='1", "用户"))
            invalid.add(command(account, "first_plan", 1));
        invalid.add(command(null, "first_plan", 1));
        invalid.add(new WalletPostingCommand("alice", null, "achievement:first_plan", 1));
        invalid.add(
            new WalletPostingCommand(
                "alice",
                CoinSource.SHOP_PURCHASE,
                "shop-purchase:00000000-0000-4000-8000-000000000001",
                -1
            )
        );
        invalid.add(
            new WalletPostingCommand(
                "alice",
                CoinSource.SHOP_PURCHASE,
                "shop-purchase:00000000-0000-4000-8000-000000000001",
                1
            )
        );
        invalid.add(
            new WalletPostingCommand(
                "alice",
                CoinSource.POOL_CLAIM,
                "coin-claim:00000000-0000-0000-0000-000000000001",
                2
            )
        );
        invalid.add(new WalletPostingCommand("alice", CoinSource.ACHIEVEMENT, null, 1));
        for (String reference : List.of(
            "achievement:",
            "pool:first_plan",
            "achievement:first_plan:v2",
            "achievement:" + "a".repeat(49),
            " achievement:first_plan",
            "achievement:first_plan "
        ))
            invalid.add(new WalletPostingCommand("alice", CoinSource.ACHIEVEMENT, reference, 1));
        for (long amount : new long[] { -1, 0, 3, Long.MAX_VALUE })
            invalid.add(command("alice", "first_plan", amount));
        for (var request : invalid) {
            var failure = assertThrows(ApiException.class, () -> post(request));
            assertEquals(400, failure.status);
        }
        assertThrows(ApiException.class, () -> service.balance(""));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 两个写入口都必须经真实 Spring 事务代理加入已有事务，不能各自提交。 */
    @Test
    void writesRequireExistingTransaction() {
        assertThrows(IllegalTransactionStateException.class, () -> service.lock("alice"));
        assertThrows(IllegalTransactionStateException.class, () ->
            service.post(command("alice", "first_plan", 1))
        );
        assertNull(wallets.find("alice"));
    }

    /** 只读事务也不允许初始化或入账，避免依赖数据库对只读提示的不同处理。 */
    @Test
    void writesRejectReadOnlyTransaction() {
        var readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class, () ->
            readOnly.execute(status -> service.lock("alice"))
        );
        assertThrows(IllegalTransactionStateException.class, () ->
            readOnly.execute(status -> service.post(command("alice", "first_plan", 1)))
        );
        assertNull(wallets.find("alice"));
    }

    /** 返回入账结果后外层仍可失败，新钱包和新流水必须随外层一起回滚。 */
    @Test
    void outerFailureRollsBackNewWalletAndLedger() {
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                var result = service.post(command("alice", "first_plan", 1));
                assertFalse(result.replayed());
                assertEquals(1, service.balance("alice"));
                throw new IllegalStateException("test-only outer failure");
            })
        );
        assertNull(wallets.find("alice"));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 已有钱包的新奖励回滚时，原余额、版本、时间和原流水不受影响。 */
    @Test
    void outerFailurePreservesExistingWalletAndLedger() {
        post(command("alice", "first_plan", 1));
        var before = wallets.find("alice");
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                service.post(command("alice", "ten_plans", 2));
                assertEquals(3, service.balance("alice"));
                throw new IllegalStateException("test-only outer failure");
            })
        );
        assertEquals(before, wallets.find("alice"));
        assertTotals("alice", 1, 1);
    }

    /** 用测试库约束真实阻断余额更新，确认已初始化的钱包也不会提前提交。 */
    @Test
    void databaseUpdateFailureRollsBackWalletInitialization() {
        db.execute(
            "ALTER TABLE growth_wallet ADD CONSTRAINT test_reject_balance_update CHECK (balance=0)"
        );
        try {
            assertThrows(DataIntegrityViolationException.class, () ->
                post(command("alice", "first_plan", 1))
            );
            assertNull(wallets.find("alice"));
            assertEquals(
                0,
                db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
            );
        } finally {
            db.execute("ALTER TABLE growth_wallet DROP CONSTRAINT test_reject_balance_update");
        }
    }

    /** 合成冲突版本让流水插入失败，先完成的余额更新必须回滚，排除故障后可原键重试。 */
    @Test
    void ledgerInsertFailureRollsBackBalanceUpdate() {
        wallets.insertMissing("alice", 1000);
        coins.insert(
            new CoinTransactionEntity(
                UUID.randomUUID().toString(),
                "alice",
                1,
                CoinSource.ACHIEVEMENT,
                "achievement:occupied",
                1,
                1,
                1000
            )
        );
        var before = wallets.find("alice");
        assertThrows(DataIntegrityViolationException.class, () ->
            post(command("alice", "first_plan", 1))
        );
        assertEquals(before, wallets.find("alice"));
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_coin_transaction WHERE source_reference='achievement:first_plan'",
                Integer.class
            )
        );
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
        db.update(
            "DELETE FROM growth_coin_transaction WHERE source_reference='achievement:occupied'"
        );
        assertFalse(post(command("alice", "first_plan", 1)).replayed());
        assertTotals("alice", 1, 1);
    }

    /** 使用合成边界状态验证余额和版本的加法溢出不会改写数据或生成流水。 */
    @Test
    void numericOverflowLeavesWalletAndLedgerUnchanged() {
        for (String account : List.of("balance_limit", "version_limit")) {
            wallets.insertMissing(account, 1000);
            db.update(
                "UPDATE growth_wallet SET balance=?,version=? WHERE account_id=?",
                account.equals("balance_limit") ? Long.MAX_VALUE : 0,
                account.equals("version_limit") ? Long.MAX_VALUE : 0,
                account
            );
            var before = wallets.find(account);
            var failure = assertThrows(ApiException.class, () ->
                post(command(account, "first_plan", 1))
            );
            assertEquals(409, failure.status);
            assertEquals(before, wallets.find(account));
        }
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 测试库表临时不可用时明确抛错，不能用零余额掩盖存储故障。 */
    @Test
    void databaseFailureIsNotReportedAsZeroBalance() {
        db.execute("ALTER TABLE growth_wallet RENAME TO test_unavailable_wallet");
        try {
            assertThrows(DataAccessException.class, () -> service.balance("alice"));
        } finally {
            db.execute("ALTER TABLE test_unavailable_wallet RENAME TO growth_wallet");
        }
    }

    /** 人工准备不一致的来源流水，服务拒绝把它当作可信的已入账结果。 */
    @Test
    void inconsistentStoredRewardIsNotReplayed() {
        wallets.insertMissing("alice", 1000);
        coins.insert(
            new CoinTransactionEntity(
                UUID.randomUUID().toString(),
                "alice",
                1,
                CoinSource.ACHIEVEMENT,
                "achievement:first_plan",
                1,
                1,
                1000
            )
        );
        var before = wallets.find("alice");
        var failure = assertThrows(ApiException.class, () ->
            post(command("alice", "first_plan", 1))
        );
        assertEquals(503, failure.status);
        assertEquals(before, wallets.find("alice"));
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 构造可信成就命令，固定来源类型和前缀，不在钱包里查询成就定义。 */
    private WalletPostingCommand command(String account, String code, long amount) {
        return new WalletPostingCommand(
            account,
            CoinSource.ACHIEVEMENT,
            "achievement:" + code,
            amount
        );
    }

    /** 测试调用方显式开启事务，只有 execute 正常返回才代表测试事务已提交。 */
    private WalletPostingResult post(WalletPostingCommand command) {
        return transaction.execute(status -> service.post(command));
    }

    /** 从权威表核对余额、版本、流水数量和总额，而非只检查方法返回值。 */
    private void assertTotals(String account, long balance, long count) {
        var wallet = wallets.find(account);
        assertNotNull(wallet);
        assertEquals(balance, service.balance(account));
        assertEquals(count, wallet.version());
        assertEquals(
            count,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_coin_transaction WHERE account_id=?",
                Long.class,
                account
            )
        );
        assertEquals(
            balance,
            db.queryForObject(
                "SELECT COALESCE(SUM(delta),0) FROM growth_coin_transaction WHERE account_id=?",
                Long.class,
                account
            )
        );
    }
}
