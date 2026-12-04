package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 仅验证隔离内存表的数据约束，不代表 MySQL 并发、钱包或发奖已验收。 */
class AchievementSchemaTest {

    private Connection db;

    /** 每个测试建立独立内存数据库，只写入虚构成就定义。 */
    @BeforeEach
    void createSchema() throws Exception {
        db = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        try (
            var reader = new InputStreamReader(
                Objects.requireNonNull(
                    getClass().getResourceAsStream("/achievement-test-schema.sql")
                ),
                StandardCharsets.UTF_8
            )
        ) {
            RunScript.execute(db, reader);
        }
        execute(
            "INSERT INTO growth_achievement_definition VALUES " +
                "('first_plan','初次行动','完成一个计划','PLAN_COMPLETED_COUNT',1,'SMALL',TRUE,1,1,1)"
        );
    }

    /** 关闭最后一个连接后销毁测试数据库，不保留任何测试记录。 */
    @AfterEach
    void closeDatabase() throws SQLException {
        if (db != null) db.close();
    }

    /** 联合主键阻止同账号重复解锁，同时允许其他账号解锁同一成就。 */
    @Test
    void uniqueUnlockIsScopedToAccount() throws SQLException {
        unlock("alice", "first_plan");
        var failure = assertThrows(SQLException.class, () -> unlock("alice", "first_plan"));
        assertEquals("23505", failure.getSQLState());
        unlock("bob", "first_plan");
        try (
            var statement = db.createStatement();
            var rows = statement.executeQuery("SELECT COUNT(*) FROM growth_user_achievement")
        ) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
    }

    /** 定义表拒绝未知规则、非法等级、越界门槛与无效版本。 */
    @Test
    void rejectsInvalidDefinitions() {
        for (String assignment : List.of(
            "metric_type='UNKNOWN'",
            "level='OTHER'",
            "target_value=0",
            "target_value=1000000001",
            "version=0"
        )) {
            assertConstraint("UPDATE growth_achievement_definition SET " + assignment);
        }
    }

    /** 解锁快照必须已经达标，且奖励金额与等级严格对应。 */
    @Test
    void rejectsInvalidUnlockSnapshots() throws SQLException {
        unlock("alice", "first_plan");
        for (String assignment : List.of(
            "definition_version=0",
            "metric_type_snapshot='UNKNOWN'",
            "target_value_snapshot=0",
            "target_value_snapshot=1000000001",
            "metric_value_snapshot=0",
            "level_snapshot='OTHER'",
            "reward_coins=0",
            "reward_coins=2",
            "level_snapshot='LARGE'"
        )) {
            assertConstraint("UPDATE growth_user_achievement SET " + assignment);
        }
        execute("UPDATE growth_user_achievement SET level_snapshot='LARGE', reward_coins=2");
    }

    /** 外键拒绝不存在的成就，并阻止删除或改名已被解锁记录引用的定义。 */
    @Test
    void protectsReferencedDefinition() throws SQLException {
        var failure = assertThrows(SQLException.class, () -> unlock("alice", "missing"));
        assertTrue(failure.getSQLState().startsWith("23"));
        unlock("alice", "first_plan");
        assertConstraint("DELETE FROM growth_achievement_definition WHERE code='first_plan'");
        assertConstraint("UPDATE growth_achievement_definition SET code='renamed'");
    }

    /** 修改或停用定义不级联覆盖已保存的名称、门槛、等级及奖励快照。 */
    @Test
    void configurationChangesPreserveUnlockHistory() throws SQLException {
        unlock("alice", "first_plan");
        execute(
            "UPDATE growth_achievement_definition SET name='新名称',target_value=10," +
                "level='LARGE',enabled=FALSE,version=2,updated_at=2 WHERE code='first_plan'"
        );
        try (
            var statement = db.createStatement();
            var rows = statement.executeQuery(
                "SELECT * FROM growth_user_achievement WHERE account_id='alice' AND achievement_code='first_plan'"
            )
        ) {
            assertTrue(rows.next());
            assertEquals(1, rows.getLong("definition_version"));
            assertEquals("初次行动", rows.getString("name_snapshot"));
            assertEquals(1, rows.getLong("target_value_snapshot"));
            assertEquals("SMALL", rows.getString("level_snapshot"));
            assertEquals(1, rows.getLong("reward_coins"));
            assertEquals("achievement:first_plan", rows.getString("reward_reference"));
        }
    }

    /** H2 中业务编码及账号区分大小写；正式 MySQL 迁移仍须单独验证排序规则。 */
    @Test
    void identifiersAreCaseSensitive() throws SQLException {
        unlock("alice", "first_plan");
        unlock("Alice", "first_plan");
        var failure = assertThrows(SQLException.class, () -> unlock("bob", "FIRST_PLAN"));
        assertTrue(failure.getSQLState().startsWith("23"));
    }

    /** 写入合成解锁快照，使用参数绑定避免把测试标识拼进 SQL。 */
    private void unlock(String account, String code) throws SQLException {
        try (
            var statement = db.prepareStatement(
                "INSERT INTO growth_user_achievement VALUES (?, ?, 1, '初次行动', " +
                    "'PLAN_COMPLETED_COUNT', 1, 1, 'SMALL', 1, ?, 1)"
            )
        ) {
            statement.setString(1, account);
            statement.setString(2, code);
            statement.setString(3, "achievement:" + code);
            statement.executeUpdate();
        }
    }

    /** 检查失败确实来自完整性约束，而不是 SQL 拼写或连接错误。 */
    private void assertConstraint(String sql) {
        var failure = assertThrows(SQLException.class, () -> execute(sql));
        assertTrue(failure.getSQLState().startsWith("23"), failure::getMessage);
    }

    /** 执行测试代码中固定的建表后写入或配置修改语句。 */
    private void execute(String sql) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.executeUpdate(sql);
        }
    }
}
