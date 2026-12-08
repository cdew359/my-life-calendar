package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.service.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntFunction;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 两个实际应用/连接池完整执行购买、扣款、所有权和展示事务，验证跨实例守恒。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BadgePurchaseMySqlIT extends BadgeShopContract {

    private ConfigurableApplicationContext left, right;

    /** 只允许本机专用容器库，执行真实迁移后创建两套独立上下文。 */
    @BeforeAll
    void open() throws Exception {
        String url = System.getenv("GROWTH_MYSQL_TEST_URL");
        if (
            url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/growth_wallet_it\\?.+")
        ) throw new IllegalArgumentException("仅允许本机隔离库");
        var source = new DriverManagerDataSource(
            url,
            System.getenv("GROWTH_MYSQL_TEST_USER"),
            System.getenv("GROWTH_MYSQL_TEST_PASSWORD")
        );
        try (var connection = source.getConnection()) {
            assertEquals("growth_wallet_it", connection.getCatalog());
            assertTrue(connection.getMetaData().getDatabaseProductVersion().startsWith("8.4."));
        }
        var migration = new ResourceDatabasePopulator(
            new ClassPathResource("db/manual/001_growth_base.sql"),
            new ClassPathResource("db/manual/002_coin_pool.sql"),
            new ClassPathResource("db/manual/004_badge_shop.sql")
        );
        migration.setSqlScriptEncoding("UTF-8");
        migration.execute(source);
        left = application("badge-purchase-left");
        right = application("badge-purchase-right");
        left.getAutowireCapableBeanFactory().autowireBean(this);
        assertNotSame(
            left.getBean(javax.sql.DataSource.class),
            right.getBean(javax.sql.DataSource.class)
        );
    }

    /** MySQL 专项直接使用生产数据库时钟，不用合成时刻代替时间映射验证。 */
    @BeforeEach
    void useDatabaseClock() {
        clock.databaseClock = true;
        var other = right.getBean(BadgeShopFixture.TestClock.class);
        other.fixed = null;
        other.databaseClock = true;
    }

    /** 释放两套连接池，容器和卷由运行器按本次标签清理。 */
    @AfterAll
    void close() {
        if (right != null) right.close();
        if (left != null) left.close();
    }

    /** 一百个有足额余额的不同用户竞争一枚徽章，恰好一份扣款和所有权。 */
    @Test
    void oneHundredBuyersCanBuyUniqueBadgeOnlyOnce() throws Exception {
        for (int i = 0; i < 100; i++) fund("buyer_" + i, 1);
        var results = parallel(i -> instance(i).purchase("buyer_" + i, command("cat_paw")));
        assertEquals(
            1,
            results
                .stream()
                .filter(r -> r.status() == Status.SUCCEEDED)
                .count()
        );
        assertEquals(
            99,
            results
                .stream()
                .filter(r -> r.status() == Status.SOLD_OUT)
                .count()
        );
        assertEquals(99L, db.queryForObject("SELECT SUM(balance) FROM growth_wallet", Long.class));
        assertConserved();
    }

    /** 相同账号/编号一百次并发只提交一单，其余重放同一交易号。 */
    @Test
    void oneHundredDuplicateRequestsNeverDoubleCharge() throws Exception {
        fund("alice", 1);
        var command = command("cat_paw");
        var results = parallel(i -> instance(i).purchase("alice", command));
        assertTrue(results.stream().allMatch(r -> r.status() == Status.SUCCEEDED));
        assertEquals(
            1,
            results
                .stream()
                .filter(r -> !r.replayed())
                .count()
        );
        assertEquals(
            1,
            results
                .stream()
                .map(r -> r.result().transactionId())
                .distinct()
                .count()
        );
        assertEquals(2, walletRows.find("alice").version());
        assertConserved();
    }

    /** 同一用户同时购买不同商品但只有一枚币，只有一笔可以成功，不超扣。 */
    @Test
    void concurrentDifferentProductsCannotOverspendOneWallet() throws Exception {
        fund("alice", 1);
        var codes = List.of("cat_paw", "little_star", "four_leaf_clover");
        var results = parallel(i -> instance(i).purchase("alice", command(codes.get(i % 3))));
        assertEquals(
            1,
            results
                .stream()
                .filter(r -> r.status() == Status.SUCCEEDED)
                .count()
        );
        assertTrue(
            results
                .stream()
                .allMatch(
                    r ->
                        r.status() == Status.SUCCEEDED ||
                        r.status() == Status.SOLD_OUT ||
                        r.status() == Status.INSUFFICIENT_BALANCE
                )
        );
        assertEquals(0, walletRows.find("alice").balance());
        assertConserved();
    }

    /** 多实例同时修改展示的同一个版本，只允许一次成功，取消不能重置版本。 */
    @Test
    void concurrentDisplayUpdatesUseOneVersion() throws Exception {
        fund("alice", 1);
        purchases.purchase("alice", command("cat_paw"));
        var results = parallel(i -> {
            try {
                context(i)
                    .getBean(BadgeDisplayTransactionService.class)
                    .select("alice", new DisplayCommand(i % 2 == 0 ? "cat_paw" : null, 0));
                return 1;
            } catch (ApiException conflict) {
                assertEquals(409, conflict.status);
                return 0;
            }
        });
        assertEquals(1, results.stream().mapToInt(Integer::intValue).sum());
        assertEquals(1, displayRows.find("alice").version());
        assertConserved();
    }

    /** 尚未提交的完整购买，另一实例 GET 必须是 UNKNOWN；提交后原 ID 可核对成功。 */
    @Test
    void unknownDuringUncommittedPurchaseDoesNotMeanFailure() throws Exception {
        fund("alice", 1);
        var command = command("cat_paw");
        var executor = Executors.newSingleThreadExecutor();
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            tx.executeWithoutResult(status -> {
                purchases.purchase("alice", command);
                try {
                    var pending = executor
                        .submit(() ->
                            right
                                .getBean(BadgeShopReadService.class)
                                .result("alice", command.requestId())
                        )
                        .get(5, TimeUnit.SECONDS);
                    assertEquals(Status.UNKNOWN, pending.status());
                    assertNull(pending.result());
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
            assertEquals(
                Status.SUCCEEDED,
                right
                    .getBean(BadgeShopReadService.class)
                    .result("alice", command.requestId())
                    .status()
            );
            assertTrue(
                right
                    .getBean(BadgePurchaseTransactionService.class)
                    .purchase("alice", command)
                    .replayed()
            );
            assertConserved();
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 返回轮换实例的业务代理，事务不会借用对方连接。 */
    private BadgePurchaseTransactionService instance(int i) {
        return context(i).getBean(BadgePurchaseTransactionService.class);
    }

    /** 两个上下文使用各自真实 Spring 事务管理器。 */
    private ConfigurableApplicationContext context(int i) {
        return i % 2 == 0 ? left : right;
    }

    /** 八个有限工作线程提交一百次竞争，错误直接传播使验收失败。 */
    private <T> List<T> parallel(IntFunction<T> action) throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<T>>();
            for (int i = 0; i < 100; i++) {
                int index = i;
                futures.add(
                    executor.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return action.apply(index);
                    })
                );
            }
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 隔离配置不注册 Nacos、不自动建表、不访问正式 Redis。 */
    private ConfigurableApplicationContext application(String name) {
        return new SpringApplicationBuilder(BadgeShopFixture.class)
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
