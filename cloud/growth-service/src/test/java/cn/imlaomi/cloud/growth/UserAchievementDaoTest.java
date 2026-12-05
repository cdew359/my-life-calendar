package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.UserAchievementDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.AchievementMetric;
import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import java.sql.SQLException;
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

/** 使用真实 Mapper 验证解锁快照持久化；不通过测试写入模拟业务发奖成功。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-user-achievement-dao;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
    }
)
class UserAchievementDaoTest {

    @Autowired
    UserAchievementDao achievements;

    @Autowired
    WalletDao wallets;

    @Autowired
    AchievementDefinitionService definitions;

    @Autowired
    JdbcTemplate db;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    /** 清理专属测试库，重建默认定义和合成钱包，不触及其他测试数据库。 */
    @BeforeEach
    void resetAchievements() {
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        definitions.initializeDefaults();
        wallets.insertMissing("alice", 1000);
        wallets.insertMissing("Alice", 1000);
        wallets.insertMissing("bob", 1000);
        transaction = new TransactionTemplate(transactionManager);
    }

    /** 十一字段完整往返，保留枚举、中文快照和超出 JavaScript 精度范围的 long。 */
    @Test
    void restoresAllSnapshotFieldsAndEnums() {
        var row = sample("alice", "first_plan", AchievementLevel.LARGE, 9007199254740993L);
        assertEquals(1, insertInTransaction(row));
        assertEquals(row, findInTransaction("alice", "first_plan"));
        assertSame(
            AchievementMetric.PLAN_COMPLETED_COUNT,
            findInTransaction("alice", "first_plan").metricTypeSnapshot()
        );
        var diary = new UserAchievementEntity(
            "alice",
            "first_diary",
            1,
            "初次落笔",
            AchievementMetric.DIARY_ENTRY_COUNT,
            1,
            1,
            AchievementLevel.SMALL,
            1,
            "achievement:first_diary",
            1785744000000L
        );
        insertInTransaction(diary);
        assertEquals(diary, findInTransaction("alice", "first_diary"));
    }

    /** 缺失查询不插入成就、不补建钱包，也不增加已有钱包余额或版本。 */
    @Test
    void missingLookupDoesNotWrite() {
        assertNull(findInTransaction("alice", "first_plan"));
        assertNull(findInTransaction("missing", "first_plan"));
        assertNull(wallets.find("missing"));
        assertEquals(0, countAchievements());
        assertEquals(0, wallets.find("alice").balance());
        assertEquals(0, wallets.find("alice").version());
    }

    /** 联合键隔离账号与成就编码，大小写精确匹配，SQL 片段只能作为普通参数。 */
    @Test
    void lookupIsAccountScopedCaseSensitiveAndParameterized() {
        db.update(
            "INSERT INTO growth_achievement_definition VALUES ('FIRST_PLAN','大写编码','合成定义','PLAN_COMPLETED_COUNT',1,'SMALL',TRUE,1,1,1)"
        );
        var alice = sample("alice", "first_plan", AchievementLevel.SMALL, 1);
        var upperAccount = sample("Alice", "first_plan", AchievementLevel.LARGE, 10);
        var bob = sample("bob", "first_plan", AchievementLevel.SMALL, 2);
        var upperCode = sample("alice", "FIRST_PLAN", AchievementLevel.SMALL, 3);
        insertInTransaction(alice);
        insertInTransaction(upperAccount);
        insertInTransaction(bob);
        insertInTransaction(upperCode);
        assertEquals(alice, findInTransaction("alice", "first_plan"));
        assertEquals(upperAccount, findInTransaction("Alice", "first_plan"));
        assertEquals(bob, findInTransaction("bob", "first_plan"));
        assertEquals(upperCode, findInTransaction("alice", "FIRST_PLAN"));
        assertNull(findInTransaction("ALICE", "first_plan"));
        assertNull(findInTransaction("alice' OR '1'='1", "first_plan"));
        assertNull(findInTransaction("alice", "first_plan' OR '1'='1"));
        assertEquals(4, countAchievements());
    }

    /** 同账号同编码重复写入必须报错，不能用新等级、进度或奖励覆盖旧快照。 */
    @Test
    void duplicateInsertPreservesOriginalSnapshot() {
        var original = sample("alice", "first_plan", AchievementLevel.SMALL, 1);
        insertInTransaction(original);
        var replacement = sample("alice", "first_plan", AchievementLevel.LARGE, 20);
        assertThrows(DuplicateKeyException.class, () -> insertInTransaction(replacement));
        assertEquals(original, findInTransaction("alice", "first_plan"));
        assertEquals(1, countAchievements());
    }

    /** 关闭并更改现有定义后，历史解锁仍可读取且所有快照保持原值。 */
    @Test
    void definitionEditsAndDisablingDoNotRewriteHistory() {
        var original = sample("alice", "first_plan", AchievementLevel.SMALL, 1);
        insertInTransaction(original);
        assertEquals(
            1,
            db.update(
                "UPDATE growth_achievement_definition SET name='修改后的名称',metric_type='DIARY_ENTRY_COUNT',target_value=100,level='LARGE',enabled=FALSE,version=8,updated_at=2000 WHERE code='first_plan'"
            )
        );
        assertEquals(original, findInTransaction("alice", "first_plan"));
        assertEquals(1, countAchievements());
    }

    /** 解锁写入加入外层事务，后续失败时连同钱包初始化一起回滚。 */
    @Test
    void outerFailureRollsBackUnlockAndWalletInitialization() {
        var row = sample("new_account", "first_plan", AchievementLevel.SMALL, 1);
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                wallets.insertMissing(row.accountId(), 1000);
                assertNotNull(wallets.findForUpdate(row.accountId()));
                assertEquals(1, achievements.insert(row));
                assertEquals(
                    row,
                    achievements.findForUpdate(row.accountId(), row.achievementCode())
                );
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertNull(wallets.find(row.accountId()));
        assertEquals(0, countAchievements());
    }

    /** 行在锁定前可由第二连接更新，锁定后更新超时，提交后恢复；仅证明 H2 锁行为。 */
    @Test
    void lookupLocksExistingUnlockUntilTransactionEnds() {
        var row = sample("alice", "first_plan", AchievementLevel.SMALL, 1);
        insertInTransaction(row);
        transaction.executeWithoutResult(status -> {
            assertNotNull(wallets.findForUpdate("alice"));
            try (
                var contender = dataSource.getConnection();
                var options = contender.createStatement()
            ) {
                options.execute("SET LOCK_TIMEOUT 100");
                try (
                    var update = contender.prepareStatement(
                        "UPDATE growth_user_achievement SET unlocked_at=? WHERE account_id=? AND achievement_code=?"
                    )
                ) {
                    update.setString(2, "alice");
                    update.setString(3, "first_plan");
                    update.setLong(1, 2000);
                    assertEquals(1, update.executeUpdate());
                    assertEquals(
                        2000,
                        achievements.findForUpdate("alice", "first_plan").unlockedAt()
                    );
                    update.setLong(1, 3000);
                    var failure = assertThrows(SQLException.class, update::executeUpdate);
                    assertEquals(ErrorCode.LOCK_TIMEOUT_1, failure.getErrorCode());
                } finally {
                    options.execute("SET LOCK_TIMEOUT 1000");
                }
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
        assertEquals(
            1,
            db.update(
                "UPDATE growth_user_achievement SET unlocked_at=3000 WHERE account_id='alice' AND achievement_code='first_plan'"
            )
        );
        assertEquals(3000, findInTransaction("alice", "first_plan").unlockedAt());
    }

    /** 创建合成快照，仅验证持久化，不代表已经执行门槛核对或钱包发奖。 */
    private UserAchievementEntity sample(
        String account,
        String code,
        AchievementLevel level,
        long metricValue
    ) {
        return new UserAchievementEntity(
            account,
            code,
            2147483648L,
            "解锁时的名称",
            AchievementMetric.PLAN_COMPLETED_COUNT,
            1,
            metricValue,
            level,
            level == AchievementLevel.SMALL ? 1 : 2,
            "achievement:" + code,
            1785744000000L
        );
    }

    /** 测试遵守钱包先锁的调用约定，DAO 自身不创建独立事务。 */
    private int insertInTransaction(UserAchievementEntity row) {
        return transaction.execute(status -> {
            assertNotNull(wallets.findForUpdate(row.accountId()));
            return achievements.insert(row);
        });
    }

    /** 锁定已有钱包后读取指定账号与编码，缺失钱包不在查询时补建。 */
    private UserAchievementEntity findInTransaction(String account, String code) {
        return transaction.execute(status -> {
            wallets.findForUpdate(account);
            return achievements.findForUpdate(account, code);
        });
    }

    /** 直接核对数据库行数，避免仅依赖返回对象判断是否发生意外写入。 */
    private int countAchievements() {
        return db.queryForObject("SELECT COUNT(*) FROM growth_user_achievement", Integer.class);
    }
}
