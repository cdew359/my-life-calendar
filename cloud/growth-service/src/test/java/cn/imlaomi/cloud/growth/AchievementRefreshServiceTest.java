package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import cn.imlaomi.cloud.growth.client.CalendarProgressClient;
import cn.imlaomi.cloud.growth.client.DiaryProgressClient;
import cn.imlaomi.cloud.growth.dto.AchievementRefreshResult;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult.Status;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import cn.imlaomi.cloud.growth.service.AchievementRefreshService;
import cn.imlaomi.cloud.growth.service.AchievementUnlockService;
import cn.imlaomi.cloud.growth.service.GrowthProgressService;
import cn.imlaomi.cloud.growth.service.WalletService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实 Service/Mapper/事务集成，替换可信统计提供方，不模拟钱包或解锁 DAO。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AchievementRefreshServiceTest {

    private static final String SECRET = "test-only-refresh-bridge-key-at-least-32-characters";
    private ConfigurableApplicationContext context;
    private AchievementRefreshService refresh;
    private AchievementDefinitionService definitions;
    private WalletService wallets;
    private JdbcTemplate db;
    private Probe probe;

    /** 显式启动最小测试上下文，固定 H2 URL 和测试 schema，不扫描业务启动类或 Feign 端点。 */
    @BeforeAll
    void startApplication() {
        context = new SpringApplicationBuilder(RefreshFixture.class)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.config.location=classpath:/growth-test.yml",
                "--spring.datasource.url=jdbc:h2:mem:growth-refresh;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.sql.init.mode=always",
                "--spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
                "--spring.cloud.nacos.discovery.enabled=false"
            );
        refresh = context.getBean(AchievementRefreshService.class);
        definitions = context.getBean(AchievementDefinitionService.class);
        wallets = context.getBean(WalletService.class);
        db = context.getBean(JdbcTemplate.class);
        probe = context.getBean(Probe.class);
    }

    /** 关闭连接池和应用上下文，不留下测试进程或远程注册。 */
    @AfterAll
    void stopApplication() {
        if (context != null) context.close();
    }

    /** 清理本库合成记录与故障开关，再显式补齐三条默认成就定义。 */
    @BeforeEach
    void resetRows() {
        probe.reset();
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        definitions.initializeDefaults();
    }

    /** 首次完成三项共四枚，再次刷新只返回历史；每次各查询两个提供方一次。 */
    @Test
    void completeRefreshAwardsFourAndRetryAwardsZero() {
        var first = refresh.refresh("alice");
        assertTrue(first.complete());
        assertEquals(4, first.awardedCoins());
        assertEquals(List.of("first_diary", "first_plan", "ten_plans"), codes(first));
        assertTrue(
            first
                .evaluated()
                .stream()
                .allMatch(item -> item.result().status() == Status.UNLOCKED)
        );
        assertEquals(10, first.progress().completedPlanCount());
        assertEquals(1, first.progress().diaryEntryCount());
        var second = refresh.refresh("alice");
        assertTrue(second.complete());
        assertEquals(0, second.awardedCoins());
        assertTrue(
            second
                .evaluated()
                .stream()
                .allMatch(item -> item.result().status() == Status.ALREADY_UNLOCKED)
        );
        assertEquals(
            List.of("calendar:alice", "diary:alice", "calendar:alice", "diary:alice"),
            probe.calls
        );
        assertTotals("alice", 4, 3);
    }

    /** 未达标项也有编码和明确状态，真实零进度不产生解锁或流水。 */
    @Test
    void zeroProgressIsNotReachedWithoutAwards() {
        probe.plans = 0;
        probe.diaries = 0;
        var result = refresh.refresh("alice");
        assertTrue(result.complete());
        assertEquals(0, result.awardedCoins());
        assertEquals(3, result.evaluated().size());
        assertTrue(
            result
                .evaluated()
                .stream()
                .allMatch(
                    item ->
                        item.result().status() == Status.NOT_REACHED &&
                        item.result().achievement() == null
                )
        );
        assertTotals("alice", 0, 0);
    }

    /** 账号切换后重新取进度，不能复用另一个账号的数量、快照或奖励。 */
    @Test
    void accountSwitchRetrievesFreshBoundProgress() {
        refresh.refresh("alice");
        probe.plans = 1;
        probe.diaries = 0;
        var bob = refresh.refresh("bob");
        assertTrue(bob.complete());
        assertEquals(1, bob.awardedCoins());
        assertEquals(
            List.of("calendar:alice", "diary:alice", "calendar:bob", "diary:bob"),
            probe.calls
        );
        assertTotals("alice", 4, 3);
        assertTotals("bob", 1, 1);
    }

    /** 两提供方任一失败均在发奖前终止，错误正文不透传，且不生成钱包。 */
    @Test
    void unavailableProgressDoesNotAwardFromPartialCounts() {
        probe.failCalendar = true;
        assertUnavailable(() -> refresh.refresh("alice"));
        assertEquals(List.of("calendar:alice"), probe.calls);
        assertNoWallet();
        probe.reset();
        probe.failDiary = true;
        assertUnavailable(() -> refresh.refresh("alice"));
        assertEquals(List.of("calendar:alice", "diary:alice"), probe.calls);
        assertNoWallet();
    }

    /** 配置损坏在查询进度和发奖之前拒绝，不用空定义或零进度伪装可用。 */
    @Test
    void invalidDefinitionsFailBeforeProviderCalls() {
        db.update("UPDATE growth_achievement_definition SET name=' ' WHERE code='first_plan'");
        assertUnavailable(() -> refresh.refresh("alice"));
        assertTrue(probe.calls.isEmpty());
        assertNoWallet();
    }

    /** 非法账号与外层事务均在远程统计前拒绝，避免持锁等待网络或整批误回滚。 */
    @Test
    void invalidAccountAndOuterTransactionAreRejected() {
        var failure = assertThrows(ApiException.class, () -> refresh.refresh("alice' OR '1'='1"));
        assertEquals(403, failure.status);
        var transaction = new TransactionTemplate(
            context.getBean(PlatformTransactionManager.class)
        );
        assertThrows(IllegalTransactionStateException.class, () ->
            transaction.execute(status -> refresh.refresh("alice"))
        );
        assertTrue(probe.calls.isEmpty());
        assertNoWallet();
    }

    /** 第二项的真实解锁写入失败后第一项保留，失败项及未处理项待确认，修复后安全续领。 */
    @Test
    void realDatabaseFailureKeepsCommittedItemsAndRetryContinues() {
        db.execute(
            "ALTER TABLE growth_user_achievement ADD CONSTRAINT test_refresh_reject_plan CHECK(achievement_code <> 'first_plan')"
        );
        try {
            var partial = refresh.refresh("alice");
            assertFalse(partial.complete());
            assertEquals(1, partial.awardedCoins());
            assertEquals(List.of("first_diary"), codes(partial));
            assertEquals(List.of("first_plan", "ten_plans"), partial.pendingCodes());
            assertTotals("alice", 1, 1);
        } finally {
            db.execute(
                "ALTER TABLE growth_user_achievement DROP CONSTRAINT test_refresh_reject_plan"
            );
        }
        var recovered = refresh.refresh("alice");
        assertTrue(recovered.complete());
        assertEquals(3, recovered.awardedCoins());
        assertEquals(Status.ALREADY_UNLOCKED, recovered.evaluated().get(0).result().status());
        assertTotals("alice", 4, 3);
    }

    /** 统计期间配置版本变化，不沿用旧版本发奖；后续刷新读取新配置并复用前项。 */
    @Test
    void configurationChangeReturnsPendingAndNextRefreshReevaluates() {
        probe.afterDiary = () ->
            db.update("UPDATE growth_achievement_definition SET version=2 WHERE code='first_plan'");
        var partial = refresh.refresh("alice");
        assertFalse(partial.complete());
        assertEquals(1, partial.awardedCoins());
        assertEquals(List.of("first_plan", "ten_plans"), partial.pendingCodes());
        assertTotals("alice", 1, 1);
        probe.afterDiary = () -> {};
        var recovered = refresh.refresh("alice");
        assertTrue(recovered.complete());
        assertEquals(3, recovered.awardedCoins());
        assertEquals(2, recovered.evaluated().get(1).result().achievement().definitionVersion());
        assertTotals("alice", 4, 3);
    }

    /** 数据已真实提交但回执丢失时不猜测失败或自动补发，下一次按持久化记录恢复。 */
    @Test
    void lostCommitAcknowledgementRemainsPendingUntilNextRefresh() {
        probe.loseAcknowledgement.set(true);
        var uncertain = refresh.refresh("alice");
        assertFalse(uncertain.complete());
        assertEquals(0, uncertain.awardedCoins());
        assertTrue(uncertain.evaluated().isEmpty());
        assertEquals(List.of("first_diary", "first_plan", "ten_plans"), uncertain.pendingCodes());
        assertTotals("alice", 1, 1);
        var recovered = refresh.refresh("alice");
        assertTrue(recovered.complete());
        assertEquals(3, recovered.awardedCoins());
        assertEquals(Status.ALREADY_UNLOCKED, recovered.evaluated().get(0).result().status());
        assertTotals("alice", 4, 3);
    }

    /** 无启用定义时仍返回本次真实进度，评估列表为空，不因此创建钱包。 */
    @Test
    void emptyEnabledDefinitionsDoNotInventProgressOrCreateWallet() {
        db.update("UPDATE growth_achievement_definition SET enabled=FALSE");
        var result = refresh.refresh("alice");
        assertTrue(result.complete());
        assertEquals(10, result.progress().completedPlanCount());
        assertTrue(result.evaluated().isEmpty());
        assertEquals(0, result.awardedCoins());
        assertEquals(List.of("calendar:alice", "diary:alice"), probe.calls);
        assertNoWallet();
    }

    /** 读取已评估项编码，未达标时也不能依赖不存在的解锁快照获取编码。 */
    private List<String> codes(AchievementRefreshResult result) {
        return result
            .evaluated()
            .stream()
            .map(AchievementRefreshResult.Item::achievementCode)
            .toList();
    }

    /** 核对稳定 503，不能将提供方诊断、数据库细节或凭据返回调用方。 */
    private void assertUnavailable(Runnable action) {
        var failure = assertThrows(ApiException.class, action::run);
        assertEquals(503, failure.status);
        assertFalse(failure.getMessage().contains("private-provider-detail"));
    }

    /** 在三张真实表上核对余额、流水总额和解锁数量，确认已提交项没有一起回滚。 */
    private void assertTotals(String account, long balance, long count) {
        assertEquals(balance, wallets.balance(account));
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

    /** 统计或配置失败时不初始化任何账号钱包，也没有成就或流水写入。 */
    private void assertNoWallet() {
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
        assertTotals("alice", 0, 0);
    }

    /** 合成提供方核对签名账号并检查事务边界，不代替既有真实 Feign 协议测试。 */
    static class Probe {

        long plans;
        long diaries;
        boolean failCalendar;
        boolean failDiary;
        Runnable afterDiary;
        final List<String> calls = new ArrayList<>();
        final AtomicBoolean loseAcknowledgement = new AtomicBoolean();

        /** 重置本次合成统计、调用轨迹及单次回执丢失开关。 */
        void reset() {
            plans = 10;
            diaries = 1;
            failCalendar = false;
            failDiary = false;
            afterDiary = () -> {};
            calls.clear();
            loseAcknowledgement.set(false);
        }

        /** 日历提供方在无数据库事务的环境核验账号及正文绑定，再返回合成数量。 */
        CalendarProgressResponse calendar(String token, String body) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            String account = new GrowthBridgeTokens(SECRET).verify(
                token,
                GrowthBridgeTokens.CALENDAR_PROGRESS,
                body
            );
            calls.add("calendar:" + account);
            if (failCalendar) throw new IllegalStateException("private-provider-detail");
            return new CalendarProgressResponse(plans, System.currentTimeMillis());
        }

        /** 日记提供方同样核验独立用途签名，测试钩子仅用于模拟统计期间配置变化。 */
        DiaryProgressResponse diary(String token, String body) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            String account = new GrowthBridgeTokens(SECRET).verify(
                token,
                GrowthBridgeTokens.DIARY_PROGRESS,
                body
            );
            calls.add("diary:" + account);
            if (failDiary) throw new IllegalStateException("private-provider-detail");
            afterDiary.run();
            return new DiaryProgressResponse(diaries, System.currentTimeMillis());
        }
    }

    /** 真正 JDBC 提交之后只丢弃一次成就事务回执，不伪造数据库成功或模拟 DAO。 */
    static class AcknowledgementFaultManager implements PlatformTransactionManager {

        private final JdbcTransactionManager delegate;
        private final Probe probe;

        /** 真实事务委托使用与 Mapper 相同的 DataSource，故障仅影响返回回执。 */
        AcknowledgementFaultManager(DataSource source, Probe probe) {
            delegate = new JdbcTransactionManager(source);
            this.probe = probe;
        }

        /** 由真实 Spring JDBC 管理器创建或加入事务。 */
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return delegate.getTransaction(definition);
        }

        /** 参与事务的内层方法不会触发故障，只有单项解锁的新事务真实提交后才丢回执。 */
        public void commit(TransactionStatus status) {
            String name = TransactionSynchronizationManager.getCurrentTransactionName();
            boolean lose =
                status.isNewTransaction() &&
                name != null &&
                name.endsWith("AchievementUnlockService.unlock") &&
                probe.loseAcknowledgement.compareAndSet(true, false);
            delegate.commit(status);
            if (lose) throw new TransactionSystemException("test-only lost commit acknowledgement");
        }

        /** 异常路径交给真实事务管理器回滚，不改变数据库状态来迎合测试。 */
        public void rollback(TransactionStatus status) {
            delegate.rollback(status);
        }
    }

    /** 最小上下文显式导入真实业务 Bean，避免扫描 Feign 地址或业务启动初始化器。 */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    @Import({
        AchievementRefreshService.class,
        AchievementDefinitionService.class,
        GrowthProgressService.class,
        AchievementUnlockService.class,
        WalletService.class,
    })
    static class RefreshFixture {

        /** 提供可重置的合成服务端统计及回执故障状态。 */
        @Bean
        Probe probe() {
            return new Probe();
        }

        /** 仅替换日历提供方，生产进度 Service 与签名工具保持真实实现。 */
        @Bean
        CalendarProgressClient calendars(Probe probe) {
            return probe::calendar;
        }

        /** 仅替换日记提供方，返回前检查远程读取未处于数据库事务内。 */
        @Bean
        DiaryProgressClient diaries(Probe probe) {
            return probe::diary;
        }

        /** 使用虚构的测试专属密钥，不加载本机或服务器真实凭据。 */
        @Bean
        GrowthBridgeTokens tokens() {
            return new GrowthBridgeTokens(SECRET);
        }

        /** 故障包装保留真实 JDBC 事务语义，仅用于验证提交回执不确定的恢复流程。 */
        @Bean
        PlatformTransactionManager transactionManager(DataSource source, Probe probe) {
            return new AcknowledgementFaultManager(source, probe);
        }
    }
}
