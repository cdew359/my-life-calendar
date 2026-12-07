package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.entity.BadgeOrderState;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 执行实际迁移与目录初始化，用两个独立数据源验证 MySQL 的商城持久化约束。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BadgeShopMySqlIT extends BadgeShopDaoContract {

    private ConfigurableApplicationContext left;
    private ConfigurableApplicationContext right;

    /** 仅允许隔离的本机库，迁移前写入旧奖励，迁移后核对原钱包与流水保留。 */
    @BeforeAll
    void openApplications() throws Exception {
        String url = System.getenv("GROWTH_MYSQL_TEST_URL");
        if (
            url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/growth_wallet_it\\?.+")
        ) throw new IllegalArgumentException("仅允许专用本机测试库");
        var source = new DriverManagerDataSource(
            url,
            System.getenv("GROWTH_MYSQL_TEST_USER"),
            System.getenv("GROWTH_MYSQL_TEST_PASSWORD")
        );
        try (var connection = source.getConnection()) {
            assertTrue(connection.getMetaData().getDatabaseProductVersion().startsWith("8.4."));
            assertEquals("growth_wallet_it", connection.getCatalog());
        }
        new ResourceDatabasePopulator(
            new ClassPathResource("db/manual/001_growth_base.sql")
        ).execute(source);
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO growth_wallet VALUES ('migration_old',2,1,1000,1000)");
        String ledger = id();
        jdbc.update(
            "INSERT INTO growth_coin_transaction VALUES (?,'migration_old',1,'ACHIEVEMENT','achievement:first_plan',2,2,1000)",
            ledger
        );
        new ResourceDatabasePopulator(
            new ClassPathResource("db/manual/002_coin_pool.sql"),
            new ClassPathResource("db/manual/004_badge_shop.sql")
        ).execute(source);
        assertEquals(
            2L,
            jdbc.queryForObject(
                "SELECT balance FROM growth_wallet WHERE account_id='migration_old'",
                Long.class
            )
        );
        assertEquals(
            ledger,
            jdbc.queryForObject(
                "SELECT id FROM growth_coin_transaction WHERE account_id='migration_old'",
                String.class
            )
        );
        assertEquals(
            0L,
            jdbc.queryForObject("SELECT COUNT(*) FROM growth_badge_definition", Long.class)
        );
        left = application("badge-dao-left");
        right = application("badge-dao-right");
        left.getAutowireCapableBeanFactory().autowireBean(this);
        assertNotSame(
            left.getBean(javax.sql.DataSource.class),
            right.getBean(javax.sql.DataSource.class)
        );
    }

    /** 关闭两套连接池，容器与卷由外部运行器只清理本次拥有的资源。 */
    @AfterAll
    void closeApplications() {
        if (right != null) right.close();
        if (left != null) left.close();
    }

    /** 实际种子脚本只补三件商品，重复执行不恢复售罄库存或覆盖人工配置。 */
    @Test
    void manualSeedIsRepeatableWithoutResettingSoldProducts() {
        var seed = new ResourceDatabasePopulator(
            new ClassPathResource("db/manual/005_seed_badges.sql")
        );
        seed.setSqlScriptEncoding("UTF-8");
        seed.execute(left.getBean(javax.sql.DataSource.class));
        assertEquals(3, definitions.listVisible(null, 10).size());
        for (var badge : definitions.listVisible(null, 10)) {
            assertEquals(1, badge.price());
            assertEquals(1, badge.remainingStock());
        }
        assertEquals("猫爪印", definitions.find("cat_paw").name());
        assertEquals("小星星", definitions.find("little_star").name());
        assertEquals("四叶草", definitions.find("four_leaf_clover").name());
        long now = definitions.find("cat_paw").updatedAt();
        assertEquals(1, definitions.trySell("cat_paw", 1, 0, now));
        db.update(
            "UPDATE growth_badge_definition SET price=2,version=2,enabled=FALSE WHERE code='cat_paw'"
        );
        var sold = definitions.find("cat_paw");
        seed.execute(left.getBean(javax.sql.DataSource.class));
        assertEquals(sold, definitions.find("cat_paw"));
        assertEquals(
            3,
            db.queryForObject("SELECT COUNT(*) FROM growth_badge_definition", Integer.class)
        );
    }

    /** 一百个跨实例条件更新竞争唯一库存，数据库只允许一次从一扣到零。 */
    @Test
    void stockAcrossInstancesCanBeDeductedOnlyOnce() throws Exception {
        definitions.insertMissing(definition("cat_paw"));
        assertEquals(
            1,
            race(context ->
                inTransaction(context).execute(status ->
                    context.getBean(BadgeDefinitionDao.class).trySell("cat_paw", 1, 0, NOW + 1)
                )
            )
        );
        assertEquals(0, definitions.find("cat_paw").remainingStock());
        assertEquals(1, definitions.find("cat_paw").stockVersion());
    }

    /** 单独验证扣款 SQL 的并发条件：相同钱包版本的一百次竞争只扣一次，不代表购买业务已实现。 */
    @Test
    void conditionalDebitAcrossInstancesNeverOverdraws() throws Exception {
        fund("alice", 1);
        assertEquals(
            1,
            race(context ->
                inTransaction(context).execute(status ->
                    context.getBean(WalletDao.class).tryDebit("alice", 1, 1, NOW + 2)
                )
            )
        );
        assertEquals(0, wallets.find("alice").balance());
        assertEquals(2, wallets.find("alice").version());
    }

    /** 同账号同请求只插入一个终态，失败方退出事务后处理重复键，不覆盖原记录。 */
    @Test
    void terminalRequestAcrossInstancesCannotBeOverwritten() throws Exception {
        definitions.insertMissing(definition("cat_paw"));
        String request = id();
        assertEquals(
            1,
            race(context -> {
                try {
                    return inTransaction(context).execute(status -> {
                        context.getBean(WalletDao.class).findForUpdate("alice");
                        return context
                            .getBean(BadgeOrderDao.class)
                            .insert(failed("alice", request, BadgeOrderState.SOLD_OUT));
                    });
                } catch (DuplicateKeyException expected) {
                    return 0;
                }
            })
        );
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_badge_order", Integer.class)
        );
        assertEquals(BadgeOrderState.SOLD_OUT, orders.findByRequest("alice", request).status());
        assertEquals(0, wallets.find("alice").balance());
    }

    /** 商品行锁会阻塞另一实例，持锁事务回滚后等待者可以正常扣库存。 */
    @Test
    void waitingUpdateContinuesAfterProductLockRollsBack() throws Exception {
        definitions.insertMissing(definition("cat_paw"));
        var executor = Executors.newSingleThreadExecutor();
        var entered = new CountDownLatch(1);
        var result = new java.util.concurrent.atomic.AtomicReference<Future<Integer>>();
        try {
            transaction().executeWithoutResult(status -> {
                assertNotNull(definitions.findForUpdate("cat_paw"));
                result.set(
                    executor.submit(() ->
                        inTransaction(right).execute(other -> {
                            entered.countDown();
                            return right
                                .getBean(BadgeDefinitionDao.class)
                                .trySell("cat_paw", 1, 0, NOW + 1);
                        })
                    )
                );
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () ->
                        result.get().get(150, TimeUnit.MILLISECONDS)
                    );
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
                status.setRollbackOnly();
            });
            assertEquals(1, result.get().get(5, TimeUnit.SECONDS));
            assertEquals(0, definitions.find("cat_paw").remainingStock());
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 普通 RR 快照查不到的新结果，锁定当前读仍能看到另一实例刚提交的终态。 */
    @Test
    void lockedRequestReadSeesCommitOutsideRepeatableReadSnapshot() throws Exception {
        definitions.insertMissing(definition("cat_paw"));
        String request = id();
        var expected = failed("alice", request, BadgeOrderState.SOLD_OUT);
        var executor = Executors.newSingleThreadExecutor();
        var tx = inTransaction(left);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            tx.executeWithoutResult(status -> {
                assertNull(orders.findByRequest("alice", request));
                try {
                    executor
                        .submit(() ->
                            inTransaction(right).executeWithoutResult(other -> {
                                right.getBean(WalletDao.class).findForUpdate("alice");
                                right.getBean(BadgeOrderDao.class).insert(expected);
                            })
                        )
                        .get(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
                assertNull(orders.findByRequest("alice", request));
                wallets.findForUpdate("alice");
                assertEquals(expected, orders.findByRequestForUpdate("alice", request));
            });
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 八个工作线程交错使用两套连接池，不依赖同一 JVM 的业务锁保证库存。 */
    private int race(ToIntFunction<ConfigurableApplicationContext> operation) throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 100; i++) {
                var context = i % 2 == 0 ? left : right;
                results.add(
                    executor.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return operation.applyAsInt(context);
                    })
                );
            }
            start.countDown();
            int total = 0;
            for (var result : results) total += result.get(15, TimeUnit.SECONDS);
            return total;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 各实例显式开启自己的 RC 事务，连接与锁不会借用另一个实例的上下文。 */
    private TransactionTemplate inTransaction(ConfigurableApplicationContext context) {
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    /** 禁止自动建表和服务注册，使用外部运行器提供的专用随机端口。 */
    private ConfigurableApplicationContext application(String name) {
        return new SpringApplicationBuilder(BadgeShopDaoTest.Fixture.class)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.config.location=classpath:/wallet-mysql-test.yml",
                "--spring.application.name=" + name
            );
    }
}
