package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.CoinIssueDao;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.entity.CoinIssueEntity;
import java.util.ArrayList;
import java.util.concurrent.*;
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

/** 实际执行手动迁移，两个独立上下文验证 MySQL 8.4 的约束与池并发。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CoinPoolMySqlIT extends CoinPoolDaoContract {

    private ConfigurableApplicationContext left;
    private ConfigurableApplicationContext right;

    /** 只允许专用本机库，先保留一笔旧奖励，再运行实际增量并核对数据未丢失。 */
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
            System.out.println(
                "Pool DAO MySQL version: " + connection.getMetaData().getDatabaseProductVersion()
            );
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
        new ResourceDatabasePopulator(new ClassPathResource("db/manual/002_coin_pool.sql")).execute(
            source
        );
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
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM growth_coin_pool", Long.class));
        new ResourceDatabasePopulator(
            new ClassPathResource("db/manual/003_initialize_pool.sql")
        ).execute(source);
        assertEquals(
            jdbc.queryForObject(
                "SELECT DATE(CONVERT_TZ(UTC_TIMESTAMP(3),'+00:00','+08:00'))",
                java.time.LocalDate.class
            ),
            jdbc.queryForObject(
                "SELECT issuance_start_date FROM growth_coin_pool",
                java.time.LocalDate.class
            )
        );
        rejected(() ->
            new ResourceDatabasePopulator(
                new ClassPathResource("db/manual/003_initialize_pool.sql")
            ).execute(source)
        );
        left = application("pool-dao-left");
        right = application("pool-dao-right");
        left.getAutowireCapableBeanFactory().autowireBean(this);
        assertNotSame(
            left.getBean(javax.sql.DataSource.class),
            right.getBean(javax.sql.DataSource.class)
        );
    }

    /** 关闭两套应用和连接池，外部运行器随后删除本次容器及卷。 */
    @AfterAll
    void closeApplications() {
        if (right != null) right.close();
        if (left != null) left.close();
    }

    /** 两个实例的 100 个条件更新竞争最后一枚，只允许一次真实库存扣减。 */
    @Test
    void lastCoinAcrossInstancesCanBeDeductedOnlyOnce() throws Exception {
        pools.insertInitial(START, NOW);
        issueDays(1);
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 100; i++) {
                var context = i % 2 == 0 ? left : right;
                results.add(
                    executor.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        var tx = new TransactionTemplate(
                            context.getBean(PlatformTransactionManager.class)
                        );
                        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                        return tx.execute(status ->
                            context.getBean(CoinPoolDao.class).tryClaim(1, NOW + 2)
                        );
                    })
                );
            }
            start.countDown();
            int successful = 0;
            for (var result : results) successful += result.get(10, TimeUnit.SECONDS);
            assertEquals(1, successful);
            assertEquals(0, pools.find().available());
            assertEquals(1, pools.find().totalClaimed());
            assertEquals(2, pools.find().version());
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 两实例竞争同一天的凭据，重复者整个事务失败，不增加第二枚。 */
    @Test
    void duplicateIssueAcrossInstancesRollsBackLosingTransaction() throws Exception {
        pools.insertInitial(START, NOW);
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<Future<Boolean>>();
            for (var context : new ConfigurableApplicationContext[] { left, right })
                results.add(
                    executor.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        try {
                            new TransactionTemplate(
                                context.getBean(PlatformTransactionManager.class)
                            ).executeWithoutResult(status -> {
                                var pool = context.getBean(CoinPoolDao.class);
                                pool.findForUpdate();
                                context
                                    .getBean(CoinIssueDao.class)
                                    .insert(new CoinIssueEntity("daily", START, 1, NOW + 1));
                                assertEquals(1, pool.recordIssues(0, START, 1, NOW + 1));
                            });
                            return true;
                        } catch (DuplicateKeyException expected) {
                            return false;
                        }
                    })
                );
            start.countDown();
            assertEquals(
                1,
                results
                    .stream()
                    .map(result -> {
                        try {
                            return result.get(10, TimeUnit.SECONDS) ? 1 : 0;
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                    })
                    .mapToInt(Integer::intValue)
                    .sum()
            );
            assertEquals(1, pools.find().totalIssued());
            assertEquals(1, issues.listBetween(START, START).size());
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 第二实例的锁定读等待真实行锁，持有者回滚后可见原库存并继续扣减。 */
    @Test
    void lockedPoolWaitsForRollbackAndReadsCurrentInventory() throws Exception {
        pools.insertInitial(START, NOW);
        issueDays(1);
        var executor = Executors.newSingleThreadExecutor();
        var entered = new CountDownLatch(1);
        var reference = new java.util.concurrent.atomic.AtomicReference<Future<Integer>>();
        try {
            transaction().executeWithoutResult(status -> {
                assertNotNull(pools.findForUpdate());
                assertEquals(1, pools.tryClaim(1, NOW + 2));
                reference.set(
                    executor.submit(() ->
                        new TransactionTemplate(
                            right.getBean(PlatformTransactionManager.class)
                        ).execute(other -> {
                            entered.countDown();
                            var dao = right.getBean(CoinPoolDao.class);
                            var current = dao.findForUpdate();
                            return dao.tryClaim(current.version(), NOW + 3);
                        })
                    )
                );
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () ->
                        reference.get().get(150, TimeUnit.MILLISECONDS)
                    );
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
                status.setRollbackOnly();
            });
            assertEquals(1, reference.get().get(5, TimeUnit.SECONDS));
            assertEquals(1, pools.find().totalClaimed());
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 普通 RR 快照仍缺失时，锁定当前读必须看到另一实例已经提交的原请求。 */
    @Test
    void requestCurrentReadSeesCommitOutsideOldSnapshot() throws Exception {
        String requestId = id();
        var executor = Executors.newSingleThreadExecutor();
        try {
            transaction().executeWithoutResult(status -> {
                assertNull(requests.find("alice", requestId));
                try {
                    executor
                        .submit(() ->
                            new TransactionTemplate(
                                right.getBean(PlatformTransactionManager.class)
                            ).executeWithoutResult(other -> {
                                right
                                    .getBean(cn.imlaomi.cloud.growth.dao.WalletDao.class)
                                    .findForUpdate("alice");
                                right
                                    .getBean(cn.imlaomi.cloud.growth.dao.CoinRequestDao.class)
                                    .insert(soldOut("alice", requestId));
                            })
                        )
                        .get(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
                assertNull(requests.find("alice", requestId));
                wallets.findForUpdate("alice");
                assertEquals(
                    soldOut("alice", requestId),
                    requests.findForUpdate("alice", requestId)
                );
            });
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 使用专用环境配置启动最小上下文，强制 UTC 映射并禁止自动建表和注册。 */
    private ConfigurableApplicationContext application(String name) {
        return new SpringApplicationBuilder(CoinPoolDaoTest.Fixture.class)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.config.location=classpath:/wallet-mysql-test.yml",
                "--spring.application.name=" + name,
                "--spring.datasource.url=" +
                    System.getenv("GROWTH_MYSQL_TEST_URL").replace(
                        "serverTimezone=Asia/Shanghai",
                        "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                    )
            );
    }
}
