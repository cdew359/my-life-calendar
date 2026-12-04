package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.AchievementMetric;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 使用真实 Spring 事务代理和 MyBatis XML 验证配置读取，不模拟 DAO。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = "spring.config.location=classpath:/growth-test.yml"
)
class AchievementDefinitionTest {

    @Autowired
    AchievementDefinitionService definitions;

    @Autowired
    JdbcTemplate db;

    /** 清理虚构数据后重建默认定义，每项测试保持独立。 */
    @BeforeEach
    void resetDefinitions() {
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        definitions.initializeDefaults();
    }

    /** XML 列顺序与 record 构造参数一致，MyBatis 将规则和等级还原为枚举。 */
    @Test
    void readsDefaultRecordsAndEnums() {
        var rows = definitions.listEnabled();
        assertEquals(3, rows.size());
        var first = rows
            .stream()
            .filter(row -> row.code().equals("first_plan"))
            .findFirst()
            .orElseThrow();
        assertEquals("初次行动", first.name());
        assertEquals("完成第一个自己创建的计划", first.description());
        assertEquals(AchievementMetric.PLAN_COMPLETED_COUNT, first.metricType());
        assertEquals(AchievementLevel.SMALL, first.level());
        assertEquals(1, first.targetValue());
        assertTrue(first.enabled());
        assertEquals(1, first.version());
        assertTrue(first.createdAt() > 0);
        assertEquals(first.createdAt(), first.updatedAt());
        var diary = rows
            .stream()
            .filter(row -> row.code().equals("first_diary"))
            .findFirst()
            .orElseThrow();
        assertEquals(AchievementMetric.DIARY_ENTRY_COUNT, diary.metricType());
        var large = rows
            .stream()
            .filter(row -> row.code().equals("ten_plans"))
            .findFirst()
            .orElseThrow();
        assertEquals(10, large.targetValue());
        assertEquals(AchievementLevel.LARGE, large.level());
    }

    /** 模拟 DBX 修改，再重复初始化，名称、门槛、停用状态、等级和版本保持不变。 */
    @Test
    void repeatedInitializationPreservesEditedDefaults() {
        db.update(
            "UPDATE growth_achievement_definition SET name='自定义',description='自定义说明'," +
                "metric_type='DIARY_ENTRY_COUNT',target_value=20,level='LARGE',enabled=FALSE," +
                "version=7,created_at=123,updated_at=456 WHERE code='first_plan'"
        );
        definitions.initializeDefaults();
        definitions.initializeDefaults();
        db.query("SELECT * FROM growth_achievement_definition WHERE code='first_plan'", rows -> {
            assertEquals("自定义", rows.getString("name"));
            assertEquals("自定义说明", rows.getString("description"));
            assertEquals("DIARY_ENTRY_COUNT", rows.getString("metric_type"));
            assertEquals(20, rows.getLong("target_value"));
            assertEquals("LARGE", rows.getString("level"));
            assertFalse(rows.getBoolean("enabled"));
            assertEquals(7, rows.getLong("version"));
            assertEquals(123, rows.getLong("created_at"));
            assertEquals(456, rows.getLong("updated_at"));
        });
        assertEquals(
            3,
            db.queryForObject("SELECT COUNT(*) FROM growth_achievement_definition", Integer.class)
        );
        assertEquals(2, definitions.listEnabled().size());
    }

    /** 配置查询不缓存旧结果，停用和重新启用都在下次调用生效。 */
    @Test
    void enableChangesAreVisibleOnNextRead() {
        assertEquals(3, definitions.listEnabled().size());
        db.update(
            "UPDATE growth_achievement_definition SET enabled=FALSE,version=2 WHERE code='first_plan'"
        );
        assertEquals(2, definitions.listEnabled().size());
        db.update(
            "UPDATE growth_achievement_definition SET enabled=TRUE,version=3 WHERE code='first_plan'"
        );
        assertEquals(3, definitions.listEnabled().size());
    }

    /** 新增已支持规则的新门槛即可被读取，无需增加 Java 分支。 */
    @Test
    void readsNewThresholdWithoutCodeChanges() {
        definitions.listEnabled();
        db.update(
            "INSERT INTO growth_achievement_definition VALUES " +
                "('hundred_plans','百次行动','完成一百个计划','PLAN_COMPLETED_COUNT',100,'LARGE',TRUE,1,1,1)"
        );
        var added = definitions
            .listEnabled()
            .stream()
            .filter(row -> row.code().equals("hundred_plans"))
            .findFirst()
            .orElseThrow();
        assertEquals(100, added.targetValue());
        assertEquals(AchievementMetric.PLAN_COMPLETED_COUNT, added.metricType());
        definitions.initializeDefaults();
        assertEquals(4, definitions.listEnabled().size());
    }

    /** 数据库允许的空白名称仍会被业务层拒绝，不把非法配置送入后续评估。 */
    @Test
    void serviceRejectsBlankName() {
        db.update("UPDATE growth_achievement_definition SET name='   ' WHERE code='first_plan'");
        var failure = assertThrows(IllegalStateException.class, () -> definitions.listEnabled());
        assertEquals("成就配置无效", failure.getMessage());
    }

    /** 模拟补齐中途失败，验证前面插入的默认配置也被同一 Spring 事务回滚。 */
    @Test
    void initializationFailureRollsBackAllInserts() {
        db.update("DELETE FROM growth_achievement_definition");
        db.execute(
            "ALTER TABLE growth_achievement_definition ADD CONSTRAINT reject_test_seed CHECK(code <> 'ten_plans')"
        );
        try {
            assertThrows(DataIntegrityViolationException.class, () ->
                definitions.initializeDefaults()
            );
            assertEquals(
                0,
                db.queryForObject(
                    "SELECT COUNT(*) FROM growth_achievement_definition",
                    Integer.class
                )
            );
        } finally {
            db.execute(
                "ALTER TABLE growth_achievement_definition DROP CONSTRAINT reject_test_seed"
            );
        }
    }
}
