package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.AchievementDefinitionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.entity.AchievementDefinitionEntity;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.AchievementMetric;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.h2.api.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 验证配置复核的真实事务代理和 Mapper；H2 不代替 MySQL 的可重复读与竞争验收。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-definition-lock;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
    }
)
class AchievementDefinitionLockTest {

    @Autowired
    AchievementDefinitionService service;

    @Autowired
    AchievementDefinitionDao definitions;

    @Autowired
    WalletDao wallets;

    @Autowired
    JdbcTemplate db;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    /** 只清理专属测试库并补齐默认定义，各项测试使用实际事务管理器。 */
    @BeforeEach
    void resetDefinitions() {
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        service.initializeDefaults();
        transaction = new TransactionTemplate(transactionManager);
    }

    /** 成功返回实际数据库中的完整配置，锁定操作本身不修改配置或发奖。 */
    @Test
    void matchingEnabledDefinitionIsReturnedWithoutAwarding() {
        var expected = service
            .listEnabled()
            .stream()
            .filter(row -> row.code().equals("first_plan"))
            .findFirst()
            .orElseThrow();
        assertEquals(expected, lockInTransaction("first_plan", 1));
        var large = lockInTransaction("ten_plans", 1);
        assertEquals(AchievementLevel.LARGE, large.level());
        assertEquals(10, large.targetValue());
        var diary = lockInTransaction("first_diary", 1);
        assertEquals(AchievementMetric.DIARY_ENTRY_COUNT, diary.metricType());
        assertEquals(
            3,
            db.queryForObject("SELECT COUNT(*) FROM growth_achievement_definition", Integer.class)
        );
        assertNoAwards();
    }

    /** 评估后 DBX 更改配置时旧版本被拒绝，传入新版本才返回新配置。 */
    @Test
    void readsFreshDefinitionAndRejectsOldEvaluationVersion() {
        var old = service
            .listEnabled()
            .stream()
            .filter(row -> row.code().equals("first_plan"))
            .findFirst()
            .orElseThrow();
        db.update(
            "UPDATE growth_achievement_definition SET name='新门槛',description='新说明',metric_type='DIARY_ENTRY_COUNT',target_value=20,level='LARGE',version=2,updated_at=2000 WHERE code='first_plan'"
        );
        assertConflict("first_plan", old.version());
        var fresh = lockInTransaction("first_plan", 2);
        assertEquals("新门槛", fresh.name());
        assertEquals("新说明", fresh.description());
        assertEquals(AchievementMetric.DIARY_ENTRY_COUNT, fresh.metricType());
        assertEquals(20, fresh.targetValue());
        assertEquals(AchievementLevel.LARGE, fresh.level());
        assertEquals(2, fresh.version());
        assertEquals(2000, fresh.updatedAt());
        assertNoAwards();
    }

    /** 缺失、停用及预期版本超前都属于评估冲突，失败回滚调用方初始化的钱包。 */
    @Test
    void missingDisabledAndMismatchedDefinitionsAreRejected() {
        assertConflict("missing", 1);
        assertConflict("first_plan", 2);
        db.update("UPDATE growth_achievement_definition SET enabled=FALSE WHERE code='first_plan'");
        assertConflict("first_plan", 1);
        assertNull(wallets.find("alice"));
        assertNoAwards();
    }

    /** 非法编码和非正版本在查库前拒绝，不把输入拼进 SQL。 */
    @Test
    void malformedCodeAndVersionAreRejected() {
        for (String code : new String[] {
            null,
            "",
            " ",
            "x".repeat(49),
            "first_plan' OR '1'='1",
        }) {
            var failure = assertThrows(ApiException.class, () -> lockInTransaction(code, 1));
            assertEquals(400, failure.status);
        }
        for (long version : new long[] { 0, -1, Long.MIN_VALUE }) {
            var failure = assertThrows(ApiException.class, () ->
                lockInTransaction("first_plan", version)
            );
            assertEquals(400, failure.status);
        }
        assertNull(wallets.find("alice"));
        assertNoAwards();
    }

    /** 无事务与只读事务都被拒绝，不能让行锁在自动提交连接上立即释放。 */
    @Test
    void requiresExistingWritableTransaction() {
        assertThrows(IllegalTransactionStateException.class, () ->
            service.lockForAward("first_plan", 1)
        );
        var readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class, () ->
            readOnly.execute(status -> service.lockForAward("first_plan", 1))
        );
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
        assertNoAwards();
    }

    /** 发奖前同样执行原有配置校验，不因版本一致就接受空白名称等损坏配置。 */
    @Test
    void rejectsInvalidStoredConfiguration() {
        db.update("UPDATE growth_achievement_definition SET name='   ' WHERE code='first_plan'");
        var failure = assertThrows(IllegalStateException.class, () ->
            lockInTransaction("first_plan", 1)
        );
        assertEquals("成就配置无效", failure.getMessage());
        assertNull(wallets.find("alice"));
        assertNoAwards();
    }

    /** Mapper 返回停用行而不替业务判断，编码大小写隔离且查询使用绑定参数。 */
    @Test
    void mapperReadsDisabledRowsAndBindsExactCode() {
        db.update("UPDATE growth_achievement_definition SET enabled=FALSE WHERE code='first_plan'");
        db.update(
            "INSERT INTO growth_achievement_definition VALUES ('FIRST_PLAN','大写编码','合成定义','PLAN_COMPLETED_COUNT',5,'LARGE',TRUE,3,1,1)"
        );
        transaction.executeWithoutResult(status -> {
            wallets.insertMissing("alice", 1000);
            assertNotNull(wallets.findForUpdate("alice"));
            var lower = definitions.findForUpdate("first_plan");
            assertFalse(lower.enabled());
            assertEquals(AchievementLevel.SMALL, lower.level());
            var upper = definitions.findForUpdate("FIRST_PLAN");
            assertEquals(3, upper.version());
            assertEquals(5, upper.targetValue());
            assertEquals(AchievementLevel.LARGE, upper.level());
            assertNull(definitions.findForUpdate("First_Plan"));
            assertNull(definitions.findForUpdate("missing"));
            assertNull(definitions.findForUpdate("first_plan' OR '1'='1"));
        });
        assertEquals(
            4,
            db.queryForObject("SELECT COUNT(*) FROM growth_achievement_definition", Integer.class)
        );
        assertNoAwards();
    }

    /** 当前配置被锁期间另一连接无法修改；提交和回滚都释放锁。 */
    @Test
    void definitionLockBlocksChangesAndReleasesAtTransactionEnd() {
        transaction.executeWithoutResult(status -> assertDefinitionLocked());
        assertEquals(
            1,
            db.update("UPDATE growth_achievement_definition SET version=2 WHERE code='first_plan'")
        );
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                wallets.insertMissing("alice", 1000);
                assertNotNull(wallets.findForUpdate("alice"));
                assertEquals(2, service.lockForAward("first_plan", 2).version());
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertEquals(
            1,
            db.update("UPDATE growth_achievement_definition SET version=3 WHERE code='first_plan'")
        );
        assertEquals(3, lockInTransaction("first_plan", 3).version());
        assertNoAwards();
    }

    /** 先锁钱包，再从已提交版本锁定定义，使用第二连接验证实际行锁而非只看注解。 */
    private void assertDefinitionLocked() {
        wallets.insertMissing("alice", 1000);
        assertNotNull(wallets.findForUpdate("alice"));
        long currentVersion = db.queryForObject(
            "SELECT version FROM growth_achievement_definition WHERE code='first_plan'",
            Long.class
        );
        assertEquals(currentVersion, service.lockForAward("first_plan", currentVersion).version());
        try (
            var contender = dataSource.getConnection();
            var options = contender.createStatement()
        ) {
            options.execute("SET LOCK_TIMEOUT 100");
            try (
                var update = contender.prepareStatement(
                    "UPDATE growth_achievement_definition SET description=? WHERE code=?"
                )
            ) {
                update.setString(1, "并发修改");
                update.setString(2, "first_plan");
                var failure = assertThrows(SQLException.class, update::executeUpdate);
                assertEquals(ErrorCode.LOCK_TIMEOUT_1, failure.getErrorCode());
            } finally {
                options.execute("SET LOCK_TIMEOUT 1000");
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 测试按未来发奖调用约定，先在同一事务中补缺并锁钱包。 */
    private AchievementDefinitionEntity lockInTransaction(String code, long version) {
        return transaction.execute(status -> {
            wallets.insertMissing("alice", 1000);
            assertNotNull(wallets.findForUpdate("alice"));
            return service.lockForAward(code, version);
        });
    }

    /** 核对冲突类型与对外稳定说明，不使用任意异常代表复核成功。 */
    private void assertConflict(String code, long version) {
        var failure = assertThrows(ApiException.class, () -> lockInTransaction(code, version));
        assertEquals(409, failure.status);
        assertEquals("成就配置已变化，请重新核对进度", failure.getMessage());
    }

    /** 查询真实数据库，配置复核不得生成成就记录、奖励流水或余额变更。 */
    private void assertNoAwards() {
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_user_achievement", Integer.class)
        );
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
        assertEquals(
            0,
            db.queryForObject("SELECT COALESCE(SUM(balance),0) FROM growth_wallet", Long.class)
        );
        assertEquals(
            0,
            db.queryForObject("SELECT COALESCE(SUM(version),0) FROM growth_wallet", Long.class)
        );
    }
}
