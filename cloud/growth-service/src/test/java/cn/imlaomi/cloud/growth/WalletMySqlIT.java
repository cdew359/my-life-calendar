package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult.Status;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.dto.WalletPostingResult;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import cn.imlaomi.cloud.growth.service.AchievementUnlockService;
import cn.imlaomi.cloud.growth.service.WalletService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntFunction;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 显式选择才运行：两个独立应用上下文访问专用本机 MySQL 8.4，禁止连接生产库。 */
@EnabledIfEnvironmentVariable(named = "GROWTH_MYSQL_TEST_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WalletMySqlIT {

    private ConfigurableApplicationContext left;
    private ConfigurableApplicationContext right;
    private JdbcTemplate db;

    /** 校验专用本机库后仅创建不存在的表，再启动两个独立连接池与事务管理器。 */
    @BeforeAll
    void startIsolatedApplications() throws Exception {
        String url = System.getenv("GROWTH_MYSQL_TEST_URL");
        if (
            !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/growth_wallet_it\\?.+")
        ) throw new IllegalArgumentException("仅允许专用本机 growth_wallet_it 测试库");
        var source = new DriverManagerDataSource(
            url,
            System.getenv("GROWTH_MYSQL_TEST_USER"),
            System.getenv("GROWTH_MYSQL_TEST_PASSWORD")
        );
        try (var connection = source.getConnection()) {
            assertTrue(connection.getMetaData().getDatabaseProductVersion().startsWith("8.4."));
            assertEquals("growth_wallet_it", connection.getCatalog());
            System.out.println(
                "Wallet MySQL acceptance version: " +
                    connection.getMetaData().getDatabaseProductVersion()
            );
        }
        new ResourceDatabasePopulator(
            new ClassPathResource("wallet-mysql-test-schema.sql")
        ).execute(source);
        db = new JdbcTemplate(source);
        left = application("growth-wallet-it-left");
        right = application("growth-wallet-it-right");
        assertNotSame(left.getBean(DataSource.class), right.getBean(DataSource.class));
        assertNotSame(
            left.getBean(PlatformTransactionManager.class),
            right.getBean(PlatformTransactionManager.class)
        );
    }

    /** 关闭测试上下文和连接池；临时容器及其数据由外层运行器最终删除。 */
    @AfterAll
    void closeApplications() {
        if (right != null) right.close();
        if (left != null) left.close();
    }

    /** 仅清理本测试新建表的合成数据，显式补齐默认成就而不启动业务初始化器。 */
    @BeforeEach
    void resetRows() {
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        left.getBean(AchievementDefinitionService.class).initializeDefaults();
    }

    /** 两实例同时首次建钱包并抢同一来源，只有一次新增入账，其余返回同一持久化结果。 */
    @Test
    void sameSourceAcrossApplicationsCreditsOnlyOnce() throws Exception {
        var results = race(index -> command("alice", "first_plan", 1));
        assertEquals(
            1,
            results
                .stream()
                .filter(item -> item.result() != null && !item.result().replayed())
                .count()
        );
        assertTrue(results.stream().allMatch(item -> item.status() == 0));
        assertEquals(
            1,
            results
                .stream()
                .map(item -> item.result().transactionId())
                .distinct()
                .count()
        );
        assertLedger("alice", 1, 1);
    }

    /** 两实例并发不同奖励，不丢失更新，版本连续且每笔历史余额与累计流水对应。 */
    @Test
    void differentSourcesAcrossApplicationsDoNotLoseUpdates() throws Exception {
        var results = race(index -> command("alice", "batch_" + index, (index % 2) + 1));
        assertTrue(
            results.stream().allMatch(item -> item.status() == 0 && !item.result().replayed())
        );
        assertLedger("alice", 18, 12);
    }

    /** 同来源不同金额竞争时，以首次提交金额为准，其余同金额重放、异金额明确冲突。 */
    @Test
    void conflictingAmountsDoNotAwardAgain() throws Exception {
        var results = race(index -> command("alice", "first_plan", (index % 2) + 1));
        assertEquals(
            6,
            results
                .stream()
                .filter(item -> item.status() == 409)
                .count()
        );
        assertEquals(
            1,
            results
                .stream()
                .filter(item -> item.result() != null && !item.result().replayed())
                .count()
        );
        long awarded = results
            .stream()
            .filter(item -> item.result() != null)
            .findFirst()
            .orElseThrow()
            .result()
            .delta();
        assertLedger("alice", awarded, 1);
    }

    /** MySQL 二进制排序规则确保账号和来源大小写独立，跨实例重试仍保留历史快照。 */
    @Test
    void identifiersAndHistoricalSnapshotsRemainIsolated() {
        var first = post(left, command("alice", "first_plan", 1));
        post(right, command("Alice", "first_plan", 2));
        post(right, command("alice", "FIRST_PLAN", 2));
        var replay = post(right, command("alice", "first_plan", 1));
        assertEquals(first.transactionId(), replay.transactionId());
        assertEquals(1, replay.balanceAfter());
        assertEquals(1, replay.walletVersion());
        assertTrue(replay.replayed());
        assertLedger("alice", 3, 2);
        assertLedger("Alice", 2, 1);
    }

    /** 旧 RR 快照仍看不到另一实例刚提交的流水，但来源当前读必须正确识别已经入账。 */
    @Test
    void lockingReadSeesCommittedRewardDespiteEarlierSnapshot() {
        tx(left).executeWithoutResult(status -> {
            var snapshot = left.getBean(JdbcTemplate.class);
            assertEquals(
                0,
                snapshot.queryForObject(
                    "SELECT COUNT(*) FROM growth_coin_transaction",
                    Integer.class
                )
            );
            var committed = post(right, command("alice", "first_plan", 1));
            assertEquals(
                0,
                snapshot.queryForObject(
                    "SELECT COUNT(*) FROM growth_coin_transaction",
                    Integer.class
                )
            );
            var recovered = left
                .getBean(WalletService.class)
                .post(command("alice", "first_plan", 1));
            assertTrue(recovered.replayed());
            assertEquals(committed.transactionId(), recovered.transactionId());
        });
        assertLedger("alice", 1, 1);
    }

    /** 先持有未提交奖励的实例回滚，等待实例随后正常入账，不能重放已经回滚的结果。 */
    @Test
    void waitingApplicationCanPostAfterFirstTransactionRollsBack() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var written = new CountDownLatch(1);
        var rollback = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        try {
            var first = executor.submit(() ->
                tx(left).execute(status -> {
                    left.getBean(WalletService.class).post(command("alice", "first_plan", 1));
                    written.countDown();
                    await(rollback);
                    throw new IllegalStateException("test-only rollback before commit");
                })
            );
            assertTrue(written.await(10, TimeUnit.SECONDS));
            var second = executor.submit(() -> {
                secondStarted.countDown();
                return post(right, command("alice", "first_plan", 1));
            });
            assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
            try {
                assertThrows(TimeoutException.class, () -> second.get(200, TimeUnit.MILLISECONDS));
            } finally {
                rollback.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () ->
                first.get(10, TimeUnit.SECONDS)
            );
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertFalse(second.get(10, TimeUnit.SECONDS).replayed());
            assertLedger("alice", 1, 1);
        } finally {
            rollback.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 真实 MySQL 更新约束失败时回滚新钱包，恢复后另一实例可用原来源重试。 */
    @Test
    void databaseUpdateFailureRollsBackAndCanRetry() {
        db.execute("ALTER TABLE growth_wallet ADD CONSTRAINT test_deny_update CHECK (balance=0)");
        try {
            var failure = assertThrows(UncategorizedSQLException.class, () ->
                post(left, command("alice", "first_plan", 1))
            );
            assertNotNull(failure.getSQLException());
            assertEquals(3819, failure.getSQLException().getErrorCode());
            assertEquals("HY000", failure.getSQLException().getSQLState());
            assertTrue(failure.getSQLException().getMessage().contains("test_deny_update"));
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
            assertEquals(
                0,
                db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
            );
        } finally {
            db.execute("ALTER TABLE growth_wallet DROP CHECK test_deny_update");
        }
        assertFalse(post(right, command("alice", "first_plan", 1)).replayed());
        assertLedger("alice", 1, 1);
    }

    /** 真实 MySQL 流水唯一键失败及外层失败，都不能保留已经执行的余额更新。 */
    @Test
    void ledgerAndOuterFailuresDoNotLeavePartialCredit() {
        left.getBean(WalletDao.class).insertMissing("alice", 1000);
        db.update(
            "INSERT INTO growth_coin_transaction VALUES (?, 'alice', 1, 'ACHIEVEMENT', 'achievement:occupied', 1, 1, 1000)",
            UUID.randomUUID().toString()
        );
        assertThrows(DataIntegrityViolationException.class, () ->
            post(left, command("alice", "first_plan", 1))
        );
        assertEquals(0, left.getBean(WalletService.class).balance("alice"));
        assertEquals(
            0,
            db.queryForObject(
                "SELECT version FROM growth_wallet WHERE account_id='alice'",
                Long.class
            )
        );
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
        db.update("DELETE FROM growth_coin_transaction");
        post(right, command("alice", "first_plan", 1));
        assertThrows(IllegalStateException.class, () ->
            tx(left).executeWithoutResult(status -> {
                left.getBean(WalletService.class).post(command("alice", "ten_plans", 2));
                throw new IllegalStateException("test-only outer rollback");
            })
        );
        assertLedger("alice", 1, 1);
        assertTrue(post(left, command("alice", "first_plan", 1)).replayed());
        assertLedger("alice", 1, 1);
    }

    /** 一百个线程同时发起相同成就解锁，两个实例最终只能提交一次解锁和奖励。 */
    @Test
    void hundredConcurrentAchievementRequestsAwardOnlyOnce() throws Exception {
        var results = concurrent(100, 100, index ->
            unlock(index % 2 == 0 ? left : right, "alice", "first_plan", 1)
        );
        assertEquals(
            1,
            results
                .stream()
                .filter(row -> row.status() == Status.UNLOCKED)
                .count()
        );
        assertEquals(
            99,
            results
                .stream()
                .filter(row -> row.status() == Status.ALREADY_UNLOCKED)
                .count()
        );
        assertEquals(
            1,
            results.stream().map(AchievementUnlockResult::achievement).distinct().count()
        );
        assertAchievementState("alice", 1, 1);
    }

    /** 同账号不同成就交错请求，三项各解锁一次、合计四枚，其余返回原快照。 */
    @Test
    void concurrentAchievementsForSameAccountAccumulateAllRewards() throws Exception {
        String[] codes = { "first_plan", "ten_plans", "first_diary" };
        var results = concurrent(4, 12, index ->
            unlock(index % 2 == 0 ? left : right, "alice", codes[index % 3], 1)
        );
        assertEquals(
            3,
            results
                .stream()
                .filter(row -> row.status() == Status.UNLOCKED)
                .count()
        );
        assertEquals(
            9,
            results
                .stream()
                .filter(row -> row.status() == Status.ALREADY_UNLOCKED)
                .count()
        );
        assertAchievementState("alice", 4, 3);
    }

    /** 不同账号与不同规则同时首次解锁，账号大小写独立，数据库锁异常不隐藏重试。 */
    @Test
    void concurrentAccountsAndRulesDoNotBlockEachOtherWithGapLocks() throws Exception {
        String[] codes = { "first_plan", "ten_plans", "first_diary" };
        var results = concurrent(4, 12, index ->
            unlock(index % 2 == 0 ? left : right, account(index), codes[index % 3], 1)
        );
        assertTrue(results.stream().allMatch(row -> row.status() == Status.UNLOCKED));
        for (int index = 0; index < 12; index++) assertAchievementState(
            account(index),
            index % 3 == 1 ? 2 : 1,
            1
        );
    }

    /** 成就 RC 事务在另一实例提交后读取新记录，重复调用复用已解锁结果。 */
    @Test
    void achievementReplaySeesCommitDespiteEarlierReadView() {
        awardTx(left).executeWithoutResult(status -> {
            var snapshot = left.getBean(JdbcTemplate.class);
            assertEquals(
                0,
                snapshot.queryForObject(
                    "SELECT COUNT(*) FROM growth_user_achievement",
                    Integer.class
                )
            );
            var committed = unlock(right, "alice", "first_plan", 1);
            assertEquals(
                1,
                snapshot.queryForObject(
                    "SELECT COUNT(*) FROM growth_user_achievement",
                    Integer.class
                )
            );
            var recovered = unlock(left, "alice", "first_plan", 1);
            assertEquals(Status.ALREADY_UNLOCKED, recovered.status());
            assertEquals(committed.achievement(), recovered.achievement());
        });
        assertAchievementState("alice", 1, 1);
    }

    /** 不能默默加入 RR 外层事务，显式 RR 和继承连接池默认隔离级别均须拒绝。 */
    @Test
    void achievementRejectsIncompatibleOuterIsolationBeforeWriting() {
        for (var outer : List.of(
            tx(left),
            new TransactionTemplate(left.getBean(PlatformTransactionManager.class))
        )) {
            assertThrows(IllegalTransactionStateException.class, () ->
                outer.executeWithoutResult(status -> unlock(left, "alice", "first_plan", 1))
            );
            assertNull(left.getBean(WalletDao.class).find("alice"));
            assertEquals(
                0,
                db.queryForObject("SELECT COUNT(*) FROM growth_user_achievement", Integer.class)
            );
            assertEquals(
                0,
                db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
            );
        }
        assertEquals(Status.UNLOCKED, unlock(right, "alice", "first_plan", 1).status());
        assertAchievementState("alice", 1, 1);
    }

    /** 评估后改配置时拒绝旧版本；新门槛未达标不发奖，解锁后的停用不改历史。 */
    @Test
    void achievementConfigurationChangesRequireNewEvaluationButPreserveHistory() {
        db.update(
            "UPDATE growth_achievement_definition SET target_value=20,level='LARGE',version=2 WHERE code='first_plan'"
        );
        assertEquals(
            409,
            assertThrows(ApiException.class, () -> unlock(left, "alice", "first_plan", 1)).status
        );
        assertNull(left.getBean(WalletDao.class).find("alice"));
        assertEquals(Status.NOT_REACHED, unlock(left, "alice", "first_plan", 2).status());
        long now = System.currentTimeMillis();
        var original = right
            .getBean(AchievementUnlockService.class)
            .unlock("alice", "first_plan", 2, new AchievementProgress(20, 1, now, now));
        assertEquals(2, original.achievement().rewardCoins());
        assertEquals(20, original.achievement().targetValueSnapshot());
        db.update(
            "UPDATE growth_achievement_definition SET enabled=FALSE,version=3,level='SMALL' WHERE code='first_plan'"
        );
        var replay = unlock(left, "alice", "first_plan", 3);
        assertEquals(Status.ALREADY_UNLOCKED, replay.status());
        assertEquals(original.achievement(), replay.achievement());
        assertAchievementState("alice", 2, 1);
    }

    /** 解锁事务持有定义锁时 DBX 式编辑必须等待，提交后编辑不改变已发奖快照。 */
    @Test
    void definitionEditorWaitsUntilAwardTransactionCommits() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var written = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var editing = new CountDownLatch(1);
        try {
            var first = executor.submit(() ->
                awardTx(left).execute(status -> {
                    var result = unlock(left, "alice", "first_plan", 1);
                    written.countDown();
                    await(commit);
                    return result;
                })
            );
            assertTrue(written.await(10, TimeUnit.SECONDS));
            var edit = executor.submit(() -> {
                editing.countDown();
                return db.update(
                    "UPDATE growth_achievement_definition SET target_value=100,version=2 WHERE code='first_plan'"
                );
            });
            assertTrue(editing.await(10, TimeUnit.SECONDS));
            try {
                assertThrows(TimeoutException.class, () -> edit.get(200, TimeUnit.MILLISECONDS));
            } finally {
                commit.countDown();
            }
            var original = first.get(10, TimeUnit.SECONDS);
            assertEquals(1, edit.get(10, TimeUnit.SECONDS));
            assertEquals(
                original.achievement(),
                unlock(right, "alice", "first_plan", 2).achievement()
            );
            assertEquals(1, original.achievement().targetValueSnapshot());
            assertAchievementState("alice", 1, 1);
        } finally {
            commit.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 未提交成就回滚后，等待同账号钱包的另一实例能够首次解锁，三表仅留成功结果。 */
    @Test
    void waitingAchievementRequestCanSucceedAfterOwnerRollsBack() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var written = new CountDownLatch(1);
        var rollback = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        try {
            var first = executor.submit(() ->
                awardTx(left).execute(status -> {
                    unlock(left, "alice", "first_plan", 1);
                    written.countDown();
                    await(rollback);
                    throw new IllegalStateException("test-only achievement rollback");
                })
            );
            assertTrue(written.await(10, TimeUnit.SECONDS));
            var second = executor.submit(() -> {
                secondStarted.countDown();
                return unlock(right, "alice", "first_plan", 1);
            });
            assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
            try {
                assertThrows(TimeoutException.class, () -> second.get(200, TimeUnit.MILLISECONDS));
            } finally {
                rollback.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () ->
                first.get(10, TimeUnit.SECONDS)
            );
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertEquals(Status.UNLOCKED, second.get(10, TimeUnit.SECONDS).status());
            assertAchievementState("alice", 1, 1);
        } finally {
            rollback.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 三个写入阶段分别由真实 MySQL CHECK 拒绝，失败无部分记录，原键恢复后可成功。 */
    @Test
    void achievementWriteFailuresRollBackAllThreeTables() {
        var faults = List.of(
            new AwardFault(
                "growth_wallet",
                "deny_achievement_balance",
                "account_id <> 'fail_wallet' OR balance=0",
                "fail_wallet"
            ),
            new AwardFault(
                "growth_coin_transaction",
                "deny_achievement_ledger",
                "account_id <> 'fail_ledger'",
                "fail_ledger"
            ),
            new AwardFault(
                "growth_user_achievement",
                "deny_achievement_unlock",
                "account_id <> 'fail_unlock'",
                "fail_unlock"
            )
        );
        for (var fault : faults) {
            db.execute(
                "ALTER TABLE " +
                    fault.table() +
                    " ADD CONSTRAINT " +
                    fault.constraint() +
                    " CHECK (" +
                    fault.expression() +
                    ")"
            );
            try {
                var failure = assertThrows(UncategorizedSQLException.class, () ->
                    unlock(left, fault.account(), "first_plan", 1)
                );
                assertEquals(3819, failure.getSQLException().getErrorCode());
                assertEquals("HY000", failure.getSQLException().getSQLState());
                assertTrue(failure.getSQLException().getMessage().contains(fault.constraint()));
                assertNull(left.getBean(WalletDao.class).find(fault.account()));
                assertEquals(
                    0,
                    db.queryForObject(
                        "SELECT COUNT(*) FROM growth_user_achievement WHERE account_id=?",
                        Integer.class,
                        fault.account()
                    )
                );
                assertEquals(
                    0,
                    db.queryForObject(
                        "SELECT COUNT(*) FROM growth_coin_transaction WHERE account_id=?",
                        Integer.class,
                        fault.account()
                    )
                );
            } finally {
                db.execute("ALTER TABLE " + fault.table() + " DROP CHECK " + fault.constraint());
            }
            assertEquals(Status.UNLOCKED, unlock(right, fault.account(), "first_plan", 1).status());
            assertAchievementState(fault.account(), 1, 1);
        }
    }

    /** 在四个工作线程交错访问两套连接池；任何数据库异常都使测试失败，不自动重试。 */
    private List<PostingOutcome> race(IntFunction<WalletPostingCommand> commands) throws Exception {
        return concurrent(4, 12, item -> {
            try {
                return new PostingOutcome(
                    post(item % 2 == 0 ? left : right, commands.apply(item)),
                    0
                );
            } catch (ApiException failure) {
                return new PostingOutcome(null, failure.status);
            }
        });
    }

    /** 所有首批工作线程同时放行，使用固定任务数与有界等待，不隐藏异常或自动重试。 */
    private <T> List<T> concurrent(int workers, int requests, IntFunction<T> operation)
        throws Exception {
        var executor = Executors.newFixedThreadPool(workers);
        var ready = new CountDownLatch(workers);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<T>>();
            for (int index = 0; index < requests; index++) {
                final int item = index;
                futures.add(
                    executor.submit(() -> {
                        ready.countDown();
                        await(start);
                        return operation.apply(item);
                    })
                );
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            var outcomes = new ArrayList<T>();
            for (var future : futures) outcomes.add(future.get(15, TimeUnit.SECONDS));
            return List.copyOf(outcomes);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 调用所选实例的真实成就事务代理；输入是测试合成数据，不调用外部提供方。 */
    private AchievementUnlockResult unlock(
        ConfigurableApplicationContext context,
        String account,
        String code,
        long version
    ) {
        long now = System.currentTimeMillis();
        return context
            .getBean(AchievementUnlockService.class)
            .unlock(account, code, version, new AchievementProgress(10, 1, now, now));
    }

    /** 构造区分大小写的合成账号对，避免把并发隔离仅测成不同编码。 */
    private String account(int index) {
        return (index % 2 == 0 ? "member_" : "Member_") + index / 2;
    }

    /** 双向关联核对成就与流水，杜绝有奖励无成就、有成就无奖励及金额/时间不一致。 */
    private void assertAchievementState(String account, long balance, int count) {
        assertLedger(account, balance, count);
        assertEquals(
            count,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_user_achievement WHERE account_id=?",
                Integer.class,
                account
            )
        );
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_user_achievement a LEFT JOIN growth_coin_transaction c ON c.account_id=a.account_id AND c.source_type='ACHIEVEMENT' AND c.source_reference=a.reward_reference WHERE a.account_id=? AND (c.id IS NULL OR c.delta<>a.reward_coins OR c.created_at<>a.unlocked_at)",
                Integer.class,
                account
            )
        );
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_coin_transaction c LEFT JOIN growth_user_achievement a ON a.account_id=c.account_id AND a.reward_reference=c.source_reference WHERE c.account_id=? AND c.source_type='ACHIEVEMENT' AND a.account_id IS NULL",
                Integer.class,
                account
            )
        );
    }

    /** 显式设置 RR，并限制事务等待时间，避免测试异常时无限占用连接。 */
    private TransactionTemplate tx(ConfigurableApplicationContext context) {
        var template = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        template.setTimeout(10);
        return template;
    }

    /** 成就写入明确使用 RC；钱包单独的既有 RR 测试仍保留原隔离级别。 */
    private TransactionTemplate awardTx(ConfigurableApplicationContext context) {
        var template = tx(context);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    /** 在所选应用自己的事务代理与连接池中完成一次调用，返回时事务已提交。 */
    private WalletPostingResult post(
        ConfigurableApplicationContext context,
        WalletPostingCommand command
    ) {
        return tx(context).execute(status -> context.getBean(WalletService.class).post(command));
    }

    /** 创建服务端合成奖励命令，不连接日历或日记提供方。 */
    private WalletPostingCommand command(String account, String code, long amount) {
        return new WalletPostingCommand(
            account,
            CoinSource.ACHIEVEMENT,
            "achievement:" + code,
            amount
        );
    }

    /** 逐笔核对版本连续、历史余额、汇总余额及两个实例读到的结果一致。 */
    private void assertLedger(String account, long balance, int count) {
        assertEquals(balance, left.getBean(WalletService.class).balance(account));
        assertEquals(balance, right.getBean(WalletService.class).balance(account));
        var rows = db.query(
            "SELECT wallet_version,delta,balance_after FROM growth_coin_transaction WHERE account_id=? ORDER BY wallet_version",
            (row, index) ->
                new LedgerSnapshot(
                    row.getLong("wallet_version"),
                    row.getLong("delta"),
                    row.getLong("balance_after")
                ),
            account
        );
        assertEquals(count, rows.size());
        long total = 0;
        for (int index = 0; index < rows.size(); index++) {
            assertEquals(index + 1L, rows.get(index).version());
            total = Math.addExact(total, rows.get(index).delta());
            assertEquals(total, rows.get(index).balanceAfter());
        }
        assertEquals(balance, total);
        assertEquals(
            count,
            db.queryForObject(
                "SELECT version FROM growth_wallet WHERE account_id=?",
                Long.class,
                account
            )
        );
    }

    /** 等待并发测试信号，遇到中断时保留线程中断标志并让测试失败。 */
    private void await(CountDownLatch signal) {
        try {
            if (!signal.await(10, TimeUnit.SECONDS)) throw new IllegalStateException(
                "test coordination timed out"
            );
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }

    /** 最小上下文仅加载钱包、成就 Service 和真实 MyBatis，不启动业务服务器或注册实例。 */
    private ConfigurableApplicationContext application(String name) {
        return new SpringApplicationBuilder(WalletTestApplication.class)
            .web(WebApplicationType.NONE)
            .initializers(context ->
                context
                    .getEnvironment()
                    .getPropertySources()
                    .addFirst(
                        new MapPropertySource(
                            "isolated-wallet-mysql",
                            Map.of(
                                "spring.datasource.url",
                                System.getenv("GROWTH_MYSQL_TEST_URL"),
                                "spring.datasource.username",
                                System.getenv("GROWTH_MYSQL_TEST_USER"),
                                "spring.datasource.password",
                                System.getenv("GROWTH_MYSQL_TEST_PASSWORD"),
                                "spring.datasource.hikari.maximum-pool-size",
                                "2",
                                "spring.datasource.hikari.transaction-isolation",
                                "TRANSACTION_REPEATABLE_READ",
                                "spring.sql.init.mode",
                                "never",
                                "spring.cloud.nacos.discovery.enabled",
                                "false",
                                "spring.cloud.service-registry.auto-registration.enabled",
                                "false"
                            )
                        )
                    )
            )
            .run(
                "--spring.config.location=classpath:/wallet-mysql-test.yml",
                "--spring.application.name=" + name
            );
    }

    /** 两个上下文各自创建 DataSource、SqlSessionFactory 和事务代理，不加载成就启动补缺。 */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    @Import({
        WalletService.class,
        AchievementDefinitionService.class,
        AchievementUnlockService.class,
    })
    static class WalletTestApplication {}

    /** 并发结果明确区分业务冲突与成功；非业务异常直接传播，不包装成成功。 */
    private record PostingOutcome(WalletPostingResult result, int status) {}

    /** 测试查询直接映射为强类型快照，不通过 Object 或 Map 传递流水字段。 */
    private record LedgerSnapshot(long version, long delta, long balanceAfter) {}

    /** 所有故障表达式均为代码内固定测试常量，不接受外部 SQL 或业务账号。 */
    private record AwardFault(String table, String constraint, String expression, String account) {}
}
