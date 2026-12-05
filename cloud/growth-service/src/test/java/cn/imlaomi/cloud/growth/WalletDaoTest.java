package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.entity.WalletEntity;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.h2.api.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实 MyBatis XML 和 Spring 事务下的隔离 H2 测试，不代表 MySQL 并发验收。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-wallet-dao;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
    }
)
class WalletDaoTest {

    @Autowired
    WalletDao wallets;

    @Autowired
    JdbcTemplate db;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    /** 每项测试清理合成钱包与流水，并创建复用应用事务管理器的测试入口。 */
    @BeforeEach
    void resetWallets() {
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        transaction = new TransactionTemplate(transactionManager);
    }

    /** 普通及事务内锁定查询均不隐式创建钱包，缺失与已有零余额明确区分。 */
    @Test
    void missingQueriesDoNotCreateWallet() {
        assertNull(wallets.find("alice"));
        transaction.executeWithoutResult(status -> assertNull(wallets.findForUpdate("alice")));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
    }

    /** 初始化固定写入零余额和零版本，SQL 列顺序能正确构造完整钱包 record。 */
    @Test
    void createsZeroWalletAndMapsRecord() {
        assertEquals(1, wallets.insertMissing("alice", 1000));
        assertEquals(new WalletEntity("alice", 0, 0, 1000, 1000), wallets.find("alice"));
        db.update(
            "UPDATE growth_wallet SET balance=?,version=?,updated_at=? WHERE account_id=?",
            9007199254740993L,
            2147483648L,
            1785744000000L,
            "alice"
        );
        assertEquals(
            new WalletEntity("alice", 9007199254740993L, 2147483648L, 1000, 1785744000000L),
            wallets.find("alice")
        );
    }

    /** 重复补缺不覆盖已有余额、版本或任一时间，也不会创建第二个钱包。 */
    @Test
    void repeatedInitializationPreservesExistingWallet() {
        wallets.insertMissing("alice", 1000);
        db.update(
            "UPDATE growth_wallet SET balance=3,version=2,updated_at=2000 WHERE account_id='alice'"
        );
        wallets.insertMissing("alice", 9000);
        assertEquals(new WalletEntity("alice", 3, 2, 1000, 2000), wallets.find("alice"));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
    }

    /** 查询严格按账号匹配，大小写独立，带 SQL 片段的参数不能读取其他账号。 */
    @Test
    void accountQueriesAreIsolatedAndParameterized() {
        wallets.insertMissing("alice", 1000);
        wallets.insertMissing("Alice", 2000);
        wallets.insertMissing("bob", 3000);
        assertEquals(new WalletEntity("alice", 0, 0, 1000, 1000), wallets.find("alice"));
        assertEquals(new WalletEntity("Alice", 0, 0, 2000, 2000), wallets.find("Alice"));
        transaction.executeWithoutResult(status -> {
            assertEquals(new WalletEntity("bob", 0, 0, 3000, 3000), wallets.findForUpdate("bob"));
            assertNull(wallets.findForUpdate("alice' OR '1'='1"));
        });
        assertNull(wallets.find("alice' OR '1'='1"));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
    }

    /** DAO 的补缺操作加入当前 Spring 事务，外层失败后新钱包不会独立提交。 */
    @Test
    void initializationRollsBackWithOuterTransaction() {
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                wallets.insertMissing("alice", 1000);
                assertNotNull(wallets.findForUpdate("alice"));
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertNull(wallets.find("alice"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
    }

    /** 正确版本可更新余额和时间，每次将版本加一，并保留创建时间。 */
    @Test
    void updatesBalanceAndAdvancesVersionWithoutChangingCreationTime() {
        wallets.insertMissing("alice", 1000);
        transaction.executeWithoutResult(status -> {
            var original = wallets.findForUpdate("alice");
            assertNotNull(original);
            assertEquals(1, wallets.updateBalance("alice", original.version(), 2, 2000));
            assertEquals(new WalletEntity("alice", 2, 1, 1000, 2000), wallets.find("alice"));
            assertEquals(1, wallets.updateBalance("alice", 1, 3, 3000));
            assertEquals(
                new WalletEntity("alice", 3, 2, 1000, 3000),
                wallets.findForUpdate("alice")
            );
        });
        assertEquals(new WalletEntity("alice", 3, 2, 1000, 3000), wallets.find("alice"));
    }

    /** 旧版本及尚未达到的版本均不能覆盖当前余额、版本或更新时间。 */
    @Test
    void staleAndFutureVersionsDoNotOverwriteCurrentWallet() {
        wallets.insertMissing("alice", 1000);
        transaction.executeWithoutResult(status -> {
            assertNotNull(wallets.findForUpdate("alice"));
            assertEquals(1, wallets.updateBalance("alice", 0, 2, 2000));
            assertEquals(0, wallets.updateBalance("alice", 0, 50, 9000));
            assertEquals(0, wallets.updateBalance("alice", 0, 2, 2000));
            assertEquals(0, wallets.updateBalance("alice", 2, 50, 9000));
            assertEquals(
                new WalletEntity("alice", 2, 1, 1000, 2000),
                wallets.findForUpdate("alice")
            );
        });
    }

    /** 更新按账号绑定且区分大小写，不存在的账号及 SQL 片段不会修改其他钱包。 */
    @Test
    void balanceUpdatesAreAccountScopedAndDoNotCreateMissingWallets() {
        wallets.insertMissing("alice", 1000);
        wallets.insertMissing("Alice", 1000);
        wallets.insertMissing("bob", 1000);
        transaction.executeWithoutResult(status -> {
            assertNotNull(wallets.findForUpdate("alice"));
            assertEquals(1, wallets.updateBalance("alice", 0, 1, 2000));
            assertEquals(0, wallets.updateBalance("missing", 0, 9, 2000));
            assertEquals(0, wallets.updateBalance("alice' OR '1'='1", 0, 9, 2000));
        });
        assertEquals(new WalletEntity("alice", 1, 1, 1000, 2000), wallets.find("alice"));
        assertEquals(new WalletEntity("Alice", 0, 0, 1000, 1000), wallets.find("Alice"));
        assertEquals(new WalletEntity("bob", 0, 0, 1000, 1000), wallets.find("bob"));
        assertNull(wallets.find("missing"));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
    }

    /** 负余额触发数据库约束，整条更新失败，不会单独推进版本或修改时间。 */
    @Test
    void invalidBalanceDoesNotPartiallyUpdateWallet() {
        wallets.insertMissing("alice", 1000);
        assertThrows(DataIntegrityViolationException.class, () ->
            transaction.executeWithoutResult(status -> {
                assertNotNull(wallets.findForUpdate("alice"));
                wallets.updateBalance("alice", 0, -1, 2000);
            })
        );
        assertEquals(new WalletEntity("alice", 0, 0, 1000, 1000), wallets.find("alice"));
    }

    /** 最大版本的前一次更新可成功，到达 long 上限后拒绝继续递增且不改变余额。 */
    @Test
    void versionLimitDoesNotOverflowOrPartiallyUpdateWallet() {
        wallets.insertMissing("alice", 1000);
        db.update(
            "UPDATE growth_wallet SET version=? WHERE account_id='alice'",
            Long.MAX_VALUE - 1
        );
        transaction.executeWithoutResult(status -> {
            assertNotNull(wallets.findForUpdate("alice"));
            assertEquals(1, wallets.updateBalance("alice", Long.MAX_VALUE - 1, 2, 2000));
            assertEquals(0, wallets.updateBalance("alice", Long.MAX_VALUE, 3, 3000));
            assertEquals(
                new WalletEntity("alice", 2, Long.MAX_VALUE, 1000, 2000),
                wallets.find("alice")
            );
        });
    }

    /** 余额更新加入已有事务，外层失败时余额、版本和时间一起回滚。 */
    @Test
    void balanceUpdateRollsBackWithOuterTransaction() {
        wallets.insertMissing("alice", 1000);
        assertThrows(IllegalStateException.class, () ->
            transaction.executeWithoutResult(status -> {
                assertNotNull(wallets.findForUpdate("alice"));
                assertEquals(1, wallets.updateBalance("alice", 0, 2, 2000));
                assertEquals(new WalletEntity("alice", 2, 1, 1000, 2000), wallets.find("alice"));
                throw new IllegalStateException("test-only rollback");
            })
        );
        assertEquals(new WalletEntity("alice", 0, 0, 1000, 1000), wallets.find("alice"));
    }

    /** 真实锁定查询阻止第二条连接修改同一钱包，其他账号仍可更新，提交后释放锁。 */
    @Test
    void lockingQueryHoldsOnlySelectedWalletUntilTransactionEnds() {
        wallets.insertMissing("alice", 1000);
        wallets.insertMissing("bob", 1000);
        transaction.executeWithoutResult(status -> {
            assertNotNull(wallets.find("alice"));
            assertEquals(
                new WalletEntity("alice", 0, 0, 1000, 1000),
                wallets.findForUpdate("alice")
            );
            try (
                var contender = dataSource.getConnection();
                var statement = contender.createStatement()
            ) {
                statement.execute("SET LOCK_TIMEOUT 100");
                try {
                    assertEquals(
                        1,
                        statement.executeUpdate(
                            "UPDATE growth_wallet SET updated_at=2000 WHERE account_id='bob'"
                        )
                    );
                    var failure = assertThrows(SQLException.class, () ->
                        statement.executeUpdate(
                            "UPDATE growth_wallet SET updated_at=2000 WHERE account_id='alice'"
                        )
                    );
                    assertEquals(ErrorCode.LOCK_TIMEOUT_1, failure.getErrorCode());
                } finally {
                    statement.execute("SET LOCK_TIMEOUT 1000");
                }
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
        assertEquals(
            1,
            db.update("UPDATE growth_wallet SET updated_at=3000 WHERE account_id='alice'")
        );
        assertEquals(3000, wallets.find("alice").updatedAt());
        assertEquals(2000, wallets.find("bob").updatedAt());
    }
}
