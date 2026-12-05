package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.UserAchievementDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult.Status;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import cn.imlaomi.cloud.growth.service.AchievementUnlockService;
import cn.imlaomi.cloud.growth.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 使用真实 Spring 代理、Mapper 和隔离 H2 核对成就、钱包、流水的原子性。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-unlock-service;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
    }
)
class AchievementUnlockServiceTest {

    @Autowired
    AchievementUnlockService service;

    @Autowired
    AchievementDefinitionService definitions;

    @Autowired
    WalletService walletService;

    @Autowired
    WalletDao wallets;

    @Autowired
    CoinTransactionDao coins;

    @Autowired
    UserAchievementDao achievements;

    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    /** 仅清理测试专用库，重新补齐默认配置并使用真实事务管理器。 */
    @BeforeEach
    void resetAchievements() {
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        definitions.initializeDefaults();
        transaction = new TransactionTemplate(transactionManager);
    }

    /** 三条默认成就分别提交，保存门槛及进度快照，奖励合计四枚。 */
    @Test
    void unlocksDefaultAchievementsWithFourCoinsAndMatchingSnapshots() {
        var first = unlock("alice", "first_plan", 10, 1);
        var ten = unlock("alice", "ten_plans", 10, 1);
        var diary = unlock("alice", "first_diary", 10, 1);
        assertEquals(Status.UNLOCKED, first.status());
        assertEquals(Status.UNLOCKED, ten.status());
        assertEquals(Status.UNLOCKED, diary.status());
        assertEquals(1, first.achievement().rewardCoins());
        assertEquals(2, ten.achievement().rewardCoins());
        assertEquals(1, diary.achievement().rewardCoins());
        assertEquals(10, ten.achievement().targetValueSnapshot());
        assertEquals(10, first.achievement().metricValueSnapshot());
        assertEquals(1, diary.achievement().metricValueSnapshot());
        for (var result : new AchievementUnlockResult[] { first, ten, diary }) {
            var saved = result.achievement();
            assertEquals(saved, stored("alice", saved.achievementCode()));
            var ledger = transaction.execute(status ->
                coins.findBySourceForUpdate(
                    "alice",
                    CoinSource.ACHIEVEMENT,
                    saved.rewardReference()
                )
            );
            assertNotNull(ledger);
            assertEquals(saved.rewardCoins(), ledger.delta());
            assertEquals(saved.unlockedAt(), ledger.createdAt());
        }
        assertTotals("alice", 4, 3);
    }

    /** 未达标时返回明确状态，不生成解锁或奖励；显式写入口允许初始化零钱包。 */
    @Test
    void notReachedDoesNotWriteUnlockOrLedger() {
        var first = unlock("alice", "first_plan", 0, 0);
        var ten = unlock("alice", "ten_plans", 9, 0);
        var diary = unlock("alice", "first_diary", 100, 0);
        for (var result : new AchievementUnlockResult[] { first, ten, diary }) {
            assertEquals(Status.NOT_REACHED, result.status());
            assertNull(result.achievement());
        }
        assertTotals("alice", 0, 0);
    }

    /** 提交后响应丢失可原键重试，进度下降或定义停用、改等级都不改变历史奖励。 */
    @Test
    void replayPreservesHistoryAfterProgressAndConfigurationChanges() {
        var original = unlock("alice", "first_plan", 1, 0).achievement();
        var retry = unlock("alice", "first_plan", 1, 0);
        assertEquals(Status.ALREADY_UNLOCKED, retry.status());
        assertEquals(original, retry.achievement());
        db.update(
            "UPDATE growth_achievement_definition SET name='新名字',target_value=100,level='LARGE',version=2,enabled=FALSE WHERE code='first_plan'"
        );
        var historical = service.unlock("alice", "first_plan", 2, progress(0, 0));
        assertEquals(Status.ALREADY_UNLOCKED, historical.status());
        assertEquals(original, historical.achievement());
        assertEquals(AchievementLevel.SMALL, historical.achievement().levelSnapshot());
        assertTotals("alice", 1, 1);
    }

    /** 大小写不同的账号和编码分别解锁，其他账号不得取得已有用户快照。 */
    @Test
    void accountAndCodeIsolationKeepRewardsIndependent() {
        db.update(
            "INSERT INTO growth_achievement_definition VALUES ('FIRST_PLAN','大写成就','合成定义','PLAN_COMPLETED_COUNT',1,'SMALL',TRUE,1,1,1)"
        );
        assertEquals("alice", unlock("alice", "first_plan", 1, 0).achievement().accountId());
        assertEquals("Alice", unlock("Alice", "first_plan", 1, 0).achievement().accountId());
        assertEquals("bob", unlock("bob", "first_plan", 1, 0).achievement().accountId());
        assertEquals(Status.UNLOCKED, unlock("alice", "FIRST_PLAN", 1, 0).status());
        assertTotals("alice", 2, 2);
        assertTotals("Alice", 1, 1);
        assertTotals("bob", 1, 1);
    }

    /** 新增已有指标类型的门槛即可参与评估，未达标后达到门槛才能奖励。 */
    @Test
    void newConfiguredThresholdUsesExistingMetricRules() {
        db.update(
            "INSERT INTO growth_achievement_definition VALUES ('hundred_plans','百次行动','合成定义','PLAN_COMPLETED_COUNT',100,'LARGE',TRUE,7,1,1)"
        );
        assertEquals(
            Status.NOT_REACHED,
            service.unlock("alice", "hundred_plans", 7, progress(99, 100)).status()
        );
        var result = service.unlock("alice", "hundred_plans", 7, progress(100, 0));
        assertEquals(Status.UNLOCKED, result.status());
        assertEquals(7, result.achievement().definitionVersion());
        assertEquals(100, result.achievement().targetValueSnapshot());
        assertTotals("alice", 2, 1);
    }

    /** 缺失、停用、版本变化或损坏配置均不能提交钱包初始化或奖励。 */
    @Test
    void invalidOrChangedDefinitionRollsBackWithoutAwards() {
        assertEquals(
            409,
            assertThrows(ApiException.class, () -> unlock("alice", "missing", 1, 0)).status
        );
        db.update("UPDATE growth_achievement_definition SET version=2 WHERE code='first_plan'");
        assertEquals(
            409,
            assertThrows(ApiException.class, () -> unlock("alice", "first_plan", 1, 0)).status
        );
        db.update("UPDATE growth_achievement_definition SET enabled=FALSE WHERE code='ten_plans'");
        assertEquals(
            409,
            assertThrows(ApiException.class, () -> unlock("alice", "ten_plans", 10, 0)).status
        );
        db.update("UPDATE growth_achievement_definition SET name=' ' WHERE code='first_diary'");
        assertThrows(IllegalStateException.class, () -> unlock("alice", "first_diary", 0, 1));
        assertNull(wallets.find("alice"));
        assertTotals("alice", 0, 0);
    }

    /** 身份格式、编码、版本及不完整进度在写库前拒绝，不能将无效进度当成零。 */
    @Test
    void invalidArgumentsAndProgressAreRejectedBeforeWrites() {
        for (String account : new String[] { null, "", "alice' OR '1'='1", "x".repeat(49) })
            assertEquals(
                400,
                assertThrows(ApiException.class, () -> unlock(account, "first_plan", 1, 0)).status
            );
        for (String code : new String[] { null, "", " ", "first_plan' OR '1'='1", "x".repeat(49) })
            assertEquals(
                400,
                assertThrows(ApiException.class, () -> unlock("alice", code, 1, 0)).status
            );
        assertEquals(
            400,
            assertThrows(ApiException.class, () ->
                service.unlock("alice", "first_plan", 0, progress(1, 0))
            ).status
        );
        for (AchievementProgress invalid : new AchievementProgress[] {
            null,
            progress(-1, 0),
            progress(0, -1),
            new AchievementProgress(1, 0, 0, 1),
            new AchievementProgress(1, 0, 1, -1),
        })
            assertEquals(
                503,
                assertThrows(ApiException.class, () ->
                    service.unlock("alice", "first_plan", 1, invalid)
                ).status
            );
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
        assertTotals("alice", 0, 0);
    }

    /** 只读外层事务不能偷偷参与写入，结果状态也不能表达不存在的已发奖快照。 */
    @Test
    void readOnlyTransactionAndInconsistentResultAreRejected() {
        var readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class, () ->
            readOnly.execute(status -> unlock("alice", "first_plan", 1, 0))
        );
        assertThrows(IllegalArgumentException.class, () ->
            new AchievementUnlockResult(Status.UNLOCKED, null)
        );
        assertThrows(IllegalArgumentException.class, () ->
            new AchievementUnlockResult(Status.ALREADY_UNLOCKED, null)
        );
        assertThrows(NullPointerException.class, () -> new AchievementUnlockResult(null, null));
        assertNull(wallets.find("alice"));
        assertTotals("alice", 0, 0);
    }

    /** REQUIRED 不会改变已有 RR 隔离级别，业务必须在初始化钱包之前明确拒绝。 */
    @Test
    void repeatableReadOuterTransactionIsRejectedBeforeWalletCreation() {
        var repeatable = new TransactionTemplate(transactionManager);
        repeatable.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(IllegalTransactionStateException.class, () ->
            repeatable.execute(status -> unlock("alice", "first_plan", 1, 0))
        );
        assertNull(wallets.find("alice"));
        assertTotals("alice", 0, 0);
    }

    /** 外层在方法返回后失败，首次钱包、解锁和流水都回滚，原键重试仍可首次领奖。 */
    @Test
    void outerFailureRollsBackNewWalletAndAllAwardRecords() {
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                assertEquals(Status.UNLOCKED, unlock("alice", "first_plan", 1, 0).status());
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertNull(wallets.find("alice"));
        assertTotals("alice", 0, 0);
        assertEquals(Status.UNLOCKED, unlock("alice", "first_plan", 1, 0).status());
        assertTotals("alice", 1, 1);
    }

    /** 后续成就失败只回滚本次事务，已提交的成就和旧余额保持不变。 */
    @Test
    void outerFailurePreservesEarlierCommittedAchievement() {
        var first = unlock("alice", "first_plan", 1, 0).achievement();
        var before = wallets.find("alice");
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                assertEquals(Status.UNLOCKED, unlock("alice", "ten_plans", 10, 0).status());
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertEquals(before, wallets.find("alice"));
        assertEquals(first, stored("alice", "first_plan"));
        assertNull(stored("alice", "ten_plans"));
        assertTotals("alice", 1, 1);
        assertEquals(Status.UNLOCKED, unlock("alice", "ten_plans", 10, 0).status());
        assertTotals("alice", 3, 2);
    }

    /** 实际数据库拒绝更新余额时，不留下解锁记录，撤掉测试故障后原键成功。 */
    @Test
    void walletUpdateFailureRollsBackAndCanRetry() {
        db.execute(
            "ALTER TABLE growth_wallet ADD CONSTRAINT test_unlock_deny_balance CHECK(balance=0)"
        );
        try {
            assertThrows(DataIntegrityViolationException.class, () ->
                unlock("alice", "first_plan", 1, 0)
            );
            assertNull(wallets.find("alice"));
            assertTotals("alice", 0, 0);
        } finally {
            db.execute("ALTER TABLE growth_wallet DROP CONSTRAINT test_unlock_deny_balance");
        }
        assertEquals(Status.UNLOCKED, unlock("alice", "first_plan", 1, 0).status());
        assertTotals("alice", 1, 1);
    }

    /** 流水插入约束失败会回滚前面的钱包更新和初始化，而不是只回滚流水。 */
    @Test
    void ledgerInsertFailureRollsBackAndCanRetry() {
        db.execute(
            "ALTER TABLE growth_coin_transaction ADD CONSTRAINT test_unlock_deny_ledger CHECK(source_reference <> 'achievement:first_plan')"
        );
        try {
            assertThrows(DataIntegrityViolationException.class, () ->
                unlock("alice", "first_plan", 1, 0)
            );
            assertNull(wallets.find("alice"));
            assertTotals("alice", 0, 0);
        } finally {
            db.execute(
                "ALTER TABLE growth_coin_transaction DROP CONSTRAINT test_unlock_deny_ledger"
            );
        }
        assertEquals(Status.UNLOCKED, unlock("alice", "first_plan", 1, 0).status());
        assertTotals("alice", 1, 1);
    }

    /** 解锁写入最后失败时，已写余额和流水也不能提交，消除有币无成就的部分成功。 */
    @Test
    void unlockInsertFailureRollsBackWalletAndLedger() {
        db.execute(
            "ALTER TABLE growth_user_achievement ADD CONSTRAINT test_unlock_deny_snapshot CHECK(achievement_code <> 'first_plan')"
        );
        try {
            assertThrows(DataIntegrityViolationException.class, () ->
                unlock("alice", "first_plan", 1, 0)
            );
            assertNull(wallets.find("alice"));
            assertTotals("alice", 0, 0);
        } finally {
            db.execute(
                "ALTER TABLE growth_user_achievement DROP CONSTRAINT test_unlock_deny_snapshot"
            );
        }
        assertEquals(Status.UNLOCKED, unlock("alice", "first_plan", 1, 0).status());
        assertTotals("alice", 1, 1);
    }

    /** 人工制造有成就无流水的损坏状态，查询重试明确失败，不补发第二份奖励。 */
    @Test
    void missingHistoricalLedgerIsNotSilentlyRepaired() {
        var original = unlock("alice", "first_plan", 1, 0).achievement();
        db.update("DELETE FROM growth_coin_transaction WHERE account_id='alice'");
        var before = wallets.find("alice");
        var failure = assertThrows(ApiException.class, () -> unlock("alice", "first_plan", 1, 0));
        assertEquals(503, failure.status);
        assertEquals(before, wallets.find("alice"));
        assertEquals(original, stored("alice", "first_plan"));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 已有孤立奖励流水时禁止重新创建解锁，不能把未知历史解释成新的成功发奖。 */
    @Test
    void orphanLedgerDoesNotCreateANewUnlockOrReward() {
        transaction.executeWithoutResult(status ->
            walletService.post(
                new WalletPostingCommand(
                    "alice",
                    CoinSource.ACHIEVEMENT,
                    "achievement:first_plan",
                    1
                )
            )
        );
        var before = wallets.find("alice");
        var belowThreshold = assertThrows(ApiException.class, () ->
            unlock("alice", "first_plan", 0, 0)
        );
        assertEquals(503, belowThreshold.status);
        var failure = assertThrows(ApiException.class, () -> unlock("alice", "first_plan", 1, 0));
        assertEquals(503, failure.status);
        assertEquals(before, wallets.find("alice"));
        assertNull(stored("alice", "first_plan"));
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 快照金额与真实奖励流水不一致时失败，不按被改写的等级再发币。 */
    @Test
    void mismatchedHistoricalRewardIsRejectedWithoutChangingMoney() {
        unlock("alice", "first_plan", 1, 0);
        db.update(
            "UPDATE growth_user_achievement SET level_snapshot='LARGE',reward_coins=2 WHERE account_id='alice' AND achievement_code='first_plan'"
        );
        var before = wallets.find("alice");
        var failure = assertThrows(ApiException.class, () -> unlock("alice", "first_plan", 1, 0));
        assertEquals(503, failure.status);
        assertEquals(before, wallets.find("alice"));
        assertEquals(
            1,
            db.queryForObject(
                "SELECT SUM(delta) FROM growth_coin_transaction WHERE account_id='alice'",
                Long.class
            )
        );
    }

    /** 构造本地合成可信进度；不通过此方法替代已实现的提供方鉴权或统计测试。 */
    private AchievementProgress progress(long plans, long diaries) {
        long now = System.currentTimeMillis();
        return new AchievementProgress(plans, diaries, now, now);
    }

    /** 调用真实 Spring 事务代理，默认配置版本为一。 */
    private AchievementUnlockResult unlock(String account, String code, long plans, long diaries) {
        return service.unlock(account, code, 1, progress(plans, diaries));
    }

    /** 从数据库读取历史记录，遵守先锁钱包再锁解锁记录的约定。 */
    private UserAchievementEntity stored(String account, String code) {
        return transaction.execute(status -> {
            assertNotNull(wallets.findForUpdate(account));
            return achievements.findForUpdate(account, code);
        });
    }

    /** 从三张权威表核对解锁数、钱包版本、余额与流水总额，而不只看返回状态。 */
    private void assertTotals(String account, long balance, long count) {
        assertEquals(balance, walletService.balance(account));
        var wallet = wallets.find(account);
        if (wallet != null) assertEquals(count, wallet.version());
        assertEquals(
            count,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_user_achievement WHERE account_id=?",
                Long.class,
                account
            )
        );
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
