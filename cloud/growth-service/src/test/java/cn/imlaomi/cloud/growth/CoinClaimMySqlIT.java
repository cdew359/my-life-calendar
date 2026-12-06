package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dto.CoinClaimResponse;
import cn.imlaomi.cloud.growth.service.CoinClaimTransactionService;
import cn.imlaomi.cloud.growth.service.CoinIssuanceService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.IntFunction;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** 实际 MySQL 8.4、两套独立上下文/连接池，验证完整领取事务而非裸库存 SQL。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CoinClaimMySqlIT extends CoinClaimContract {

    private ConfigurableApplicationContext left;
    private ConfigurableApplicationContext right;

    /** 只允许本机专用测试库，运行真实基础与增量 DDL 后创建两套独立服务。 */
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
        new ResourceDatabasePopulator(
            new ClassPathResource("db/manual/001_growth_base.sql"),
            new ClassPathResource("db/manual/002_coin_pool.sql")
        ).execute(source);
        left = application("claim-left");
        left.getAutowireCapableBeanFactory().autowireBean(this);
        right = application("claim-right");
    }

    /** 每项用例恢复第二套时钟，第一套时钟由共享基类重置。 */
    @BeforeEach
    void resetRight() {
        var other = right.getBean(CoinClaimFixture.TestClock.class);
        other.fixed = NOW;
        other.readings.clear();
    }

    /** 关闭独立连接池，不保留任何后台 JVM 或生产数据连接。 */
    @AfterAll
    void close() {
        if (right != null) right.close();
        if (left != null) left.close();
    }

    /** 最后一枚 100 个不同用户请求，只能一位成功，其余为确定无库存。 */
    @Test
    void onlyOneOfOneHundredClaimsCanTakeLastCoin() throws Exception {
        issuance.issueBatch();
        var responses = parallel(i -> instance(i).claim("race_" + i, id()));
        assertEquals(
            1,
            responses
                .stream()
                .filter(r -> r.status().name().equals("SUCCEEDED"))
                .count()
        );
        assertEquals(
            99,
            responses
                .stream()
                .filter(r -> r.status().name().equals("SOLD_OUT"))
                .count()
        );
        assertConserved();
    }

    /** 相同账号与 ID 的 100 次并发只提交一次，其他结果均是原结果重放。 */
    @Test
    void concurrentDuplicateIdsOnlyPostOneLedger() throws Exception {
        issuance.issueBatch();
        String id = id();
        var results = parallel(i -> instance(i).claim("alice", id));
        assertEquals(
            1,
            results
                .stream()
                .filter(r -> !r.replayed())
                .count()
        );
        assertEquals(99, results.stream().filter(CoinClaimResponse::replayed).count());
        assertEquals(1, results.stream().map(CoinClaimResponse::transactionId).distinct().count());
        assertEquals(1, walletRows.find("alice").version());
        assertConserved();
    }

    /** 允许同一账号不同 ID 连续竞争全部 100 枚，余额与版本均连续到 100。 */
    @Test
    void sameAccountCanClaimOneHundredDifferentRequests() throws Exception {
        clock.fixed = NOW.plusSeconds(99 * 86400L);
        right.getBean(CoinClaimFixture.TestClock.class).fixed = clock.fixed;
        for (int batch = 0; batch < 4; batch++) issuance.issueBatch();
        assertEquals(100, pools.find().available());
        var responses = parallel(i -> instance(i).claim("alice", id()));
        assertTrue(
            responses.stream().allMatch(r -> r.status().name().equals("SUCCEEDED") && !r.replayed())
        );
        assertEquals(100, walletRows.find("alice").balance());
        assertEquals(100, walletRows.find("alice").version());
        assertConserved();
    }

    /** 多个实例同日重复触发补发，不会因为实例数增加发行量。 */
    @Test
    void concurrentIssuersCreateOneReceiptPerDate() throws Exception {
        clock.fixed = NOW.plusSeconds(3 * 86400L);
        right.getBean(CoinClaimFixture.TestClock.class).fixed = clock.fixed;
        parallel(i ->
            (i % 2 == 0 ? issuance : right.getBean(CoinIssuanceService.class)).issueBatch()
        );
        assertEquals(4, pools.find().totalIssued());
        assertConserved();
    }

    /** 8 个工作线程发起 100 次调用，避免测试自身创建无界线程或占满服务器连接。 */
    private <T> List<T> parallel(IntFunction<T> operation) throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        var ready = new CountDownLatch(8);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<T>>();
            for (int i = 0; i < 100; i++) {
                int index = i;
                futures.add(
                    executor.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return operation.apply(index);
                    })
                );
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            var results = new ArrayList<T>();
            for (var result : futures) results.add(result.get(30, TimeUnit.SECONDS));
            return results;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 请求交错经过两个独立的事务代理与连接池。 */
    private CoinClaimTransactionService instance(int index) {
        return index % 2 == 0 ? claims : right.getBean(CoinClaimTransactionService.class);
    }

    /** 强制 UTC JDBC 映射，数据库实际时刻与确定性时间由独立测试时钟区分。 */
    private ConfigurableApplicationContext application(String name) {
        return new SpringApplicationBuilder(CoinClaimFixture.class)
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
