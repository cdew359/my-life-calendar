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

/** 只验证隔离测试表约束，不模拟入账 Service，也不代表 MySQL 锁或账本一致性已验收。 */
class WalletSchemaTest {

    private Connection db;

    /** 每项测试使用独立 H2 数据库，由测试显式加载钱包表，不修改应用启动配置。 */
    @BeforeEach
    void createSchema() throws Exception {
        db = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        try (
            var reader = new InputStreamReader(
                Objects.requireNonNull(getClass().getResourceAsStream("/wallet-test-schema.sql")),
                StandardCharsets.UTF_8
            )
        ) {
            RunScript.execute(db, reader);
        }
    }

    /** 关闭最后一个连接即销毁本项测试数据，不创建本地数据库文件。 */
    @AfterEach
    void closeDatabase() throws SQLException {
        if (db != null) db.close();
    }

    /** 同一账号仅有一个钱包，不同账号独立创建，初始余额和版本均为零。 */
    @Test
    void walletIsUniquePerAccountAndStartsAtZero() throws SQLException {
        addWallet("alice");
        assertUnique(assertThrows(SQLException.class, () -> addWallet("alice")));
        addWallet("bob");
        try (
            var statement = db.createStatement();
            var rows = statement.executeQuery("SELECT * FROM growth_wallet ORDER BY account_id")
        ) {
            assertTrue(rows.next());
            assertEquals("alice", rows.getString("account_id"));
            assertEquals(0, rows.getLong("balance"));
            assertEquals(0, rows.getLong("version"));
            assertTrue(rows.next());
            assertEquals("bob", rows.getString("account_id"));
            assertEquals(0, rows.getLong("balance"));
            assertEquals(0, rows.getLong("version"));
            assertFalse(rows.next());
        }
    }

    /** 钱包拒绝负余额、负版本及必填字段缺失，失败的修改不改变原记录。 */
    @Test
    void rejectsInvalidWalletValues() throws SQLException {
        addWallet("alice");
        for (String assignment : List.of(
            "balance=-1",
            "version=-1",
            "balance=NULL",
            "version=NULL",
            "created_at=NULL",
            "updated_at=NULL"
        )) {
            assertConstraint("UPDATE growth_wallet SET " + assignment);
        }
        assertEquals(0, scalar("SELECT balance FROM growth_wallet"));
        assertEquals(0, scalar("SELECT version FROM growth_wallet"));
    }

    /** 同账号同来源的第二笔被来源唯一键拒绝，其他账号仍可获得同一奖励。 */
    @Test
    void rewardSourceIsUniqueWithinAccount() throws SQLException {
        addWallet("alice");
        addWallet("bob");
        insertLedger("alice", "achievement:first_plan", 1, 1, 1);
        var failure = assertThrows(SQLException.class, () ->
            insertLedger("alice", "achievement:first_plan", 2, 2, 3)
        );
        assertUnique(failure);
        assertTrue(failure.getMessage().contains("UQ_COIN_SOURCE"));
        insertLedger("bob", "achievement:first_plan", 1, 2, 2);
        assertEquals(2, scalar("SELECT COUNT(*) FROM growth_coin_transaction"));
    }

    /** 同账号同版本只能对应一笔流水，不同来源不能共用版本，其他账号可用相同版本。 */
    @Test
    void walletVersionIsUniqueWithinAccount() throws SQLException {
        addWallet("alice");
        addWallet("bob");
        insertLedger("alice", "achievement:first_plan", 1, 1, 1);
        var failure = assertThrows(SQLException.class, () ->
            insertLedger("alice", "achievement:ten_plans", 1, 2, 3)
        );
        assertUnique(failure);
        assertTrue(failure.getMessage().contains("UQ_COIN_WALLET_VERSION"));
        insertLedger("bob", "achievement:ten_plans", 1, 2, 2);
        assertEquals(2, scalar("SELECT COUNT(*) FROM growth_coin_transaction"));
    }

    /** 来源仅允许成就且奖励只能为一或二，流水版本、历史余额及必填字段也有约束。 */
    @Test
    void rejectsInvalidLedgerValues() throws SQLException {
        addWallet("alice");
        insertLedger("alice", "achievement:first_plan", 1, 1, 1);
        for (String assignment : List.of(
            "source_type='UNKNOWN'",
            "source_type='POOL_CLAIM'",
            "source_type='BADGE_PURCHASE'",
            "delta=-1",
            "delta=0",
            "delta=3",
            "wallet_version=0",
            "wallet_version=-1",
            "balance_after=-1",
            "source_type=NULL",
            "source_reference=NULL",
            "delta=NULL",
            "wallet_version=NULL",
            "balance_after=NULL",
            "created_at=NULL"
        )) {
            assertConstraint("UPDATE growth_coin_transaction SET " + assignment);
        }
        assertEquals(1, scalar("SELECT delta FROM growth_coin_transaction"));
        insertLedger("alice", "achievement:ten_plans", 2, 2, 3);
        assertEquals(2, scalar("SELECT COUNT(*) FROM growth_coin_transaction"));
    }

    /** 外键拒绝无钱包流水，并阻止删除或重命名已有流水所属的钱包。 */
    @Test
    void foreignKeyProtectsWalletAndHistory() throws SQLException {
        var failure = assertThrows(SQLException.class, () ->
            insertLedger("missing", "achievement:first_plan", 1, 1, 1)
        );
        assertTrue(failure.getSQLState().startsWith("23"));
        addWallet("alice");
        insertLedger("alice", "achievement:first_plan", 1, 1, 1);
        assertConstraint("DELETE FROM growth_wallet WHERE account_id='alice'");
        assertConstraint("UPDATE growth_wallet SET account_id='renamed' WHERE account_id='alice'");
        assertEquals(1, scalar("SELECT COUNT(*) FROM growth_wallet"));
        assertEquals(1, scalar("SELECT COUNT(*) FROM growth_coin_transaction"));
    }

    /** 更新当前钱包及增加新流水不会覆盖第一笔保存的历史余额、版本和时间。 */
    @Test
    void laterWalletChangesPreserveEarlierLedgerSnapshot() throws SQLException {
        addWallet("alice");
        insertLedger("alice", "achievement:first_plan", 1, 1, 1);
        execute("UPDATE growth_wallet SET balance=1,version=1,updated_at=1");
        insertLedger("alice", "achievement:ten_plans", 2, 2, 3);
        execute("UPDATE growth_wallet SET balance=3,version=2,updated_at=2");
        assertEquals(3, scalar("SELECT balance FROM growth_wallet"));
        try (
            var statement = db.createStatement();
            var rows = statement.executeQuery(
                "SELECT * FROM growth_coin_transaction WHERE source_reference='achievement:first_plan'"
            )
        ) {
            assertTrue(rows.next());
            assertEquals(1, rows.getLong("delta"));
            assertEquals(1, rows.getLong("balance_after"));
            assertEquals(1, rows.getLong("wallet_version"));
            assertEquals(1, rows.getLong("created_at"));
            assertFalse(rows.next());
        }
    }

    /** H2 账号和来源键区分大小写；正式 MySQL 必须另验 ASCII 二进制排序规则。 */
    @Test
    void accountAndSourceIdentifiersAreCaseSensitive() throws SQLException {
        addWallet("alice");
        addWallet("Alice");
        insertLedger("alice", "achievement:first_plan", 1, 1, 1);
        insertLedger("Alice", "achievement:first_plan", 1, 1, 1);
        insertLedger("alice", "achievement:FIRST_PLAN", 2, 1, 2);
        var failure = assertThrows(SQLException.class, () ->
            insertLedger("ALICE", "achievement:first_plan", 1, 1, 1)
        );
        assertTrue(failure.getSQLState().startsWith("23"));
        assertEquals(2, scalar("SELECT COUNT(*) FROM growth_wallet"));
        assertEquals(3, scalar("SELECT COUNT(*) FROM growth_coin_transaction"));
    }

    /** 使用参数绑定创建合成钱包，让数据库默认值确定初始余额与版本。 */
    private void addWallet(String account) throws SQLException {
        try (
            var statement = db.prepareStatement(
                "INSERT INTO growth_wallet (account_id,created_at,updated_at) VALUES (?,1,1)"
            )
        ) {
            statement.setString(1, account);
            statement.executeUpdate();
        }
    }

    /** 直接准备一条合成约束样本，不模拟钱包 Service 的余额更新或事务流程。 */
    private void insertLedger(
        String account,
        String source,
        long version,
        long delta,
        long balanceAfter
    ) throws SQLException {
        try (
            var statement = db.prepareStatement(
                "INSERT INTO growth_coin_transaction " +
                    "(id,account_id,wallet_version,source_type,source_reference,delta,balance_after,created_at) " +
                    "VALUES (?,?,?,'ACHIEVEMENT',?,?,?,?)"
            )
        ) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, account);
            statement.setLong(3, version);
            statement.setString(4, source);
            statement.setLong(5, delta);
            statement.setLong(6, balanceAfter);
            statement.setLong(7, version);
            statement.executeUpdate();
        }
    }

    /** 失败必须来自唯一键冲突，避免把其他约束或 SQL 错误误认成防重成功。 */
    private void assertUnique(SQLException failure) {
        assertEquals("23505", failure.getSQLState());
    }

    /** 仅执行测试内固定的非法赋值，确认失败原因属于完整性约束。 */
    private void assertConstraint(String sql) {
        var failure = assertThrows(SQLException.class, () -> execute(sql));
        assertTrue(failure.getSQLState().startsWith("23"), failure::getMessage);
    }

    /** 读取一行一列的测试结果，用于核对约束拒绝后的数据库状态。 */
    private long scalar(String sql) throws SQLException {
        try (var statement = db.createStatement(); var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            long value = rows.getLong(1);
            assertFalse(rows.next());
            return value;
        }
    }

    /** 执行测试代码内固定的更新，不接收外部请求中的 SQL。 */
    private void execute(String sql) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.executeUpdate(sql);
        }
    }
}
