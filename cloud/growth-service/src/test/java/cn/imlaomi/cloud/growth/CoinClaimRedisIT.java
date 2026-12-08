package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinClaimLimitDao;
import cn.imlaomi.cloud.growth.service.CoinClaimRateLimiter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.*;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 真实 Redis 双客户端验证流量窗口，不把计数器当库存或永久幂等账本。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CoinClaimRedisIT {

    private LettuceConnectionFactory first, second;
    private StringRedisTemplate redis;
    private CoinClaimLimitDao left, right;
    private final List<String> keys = new ArrayList<>();
    private static final String PREFIX = "miji:growth:{coin-claim-rate}:";

    /** 只允许运行器提供的本机随机端口及测试密码，不读取生产 Redis 配置。 */
    @BeforeAll
    void connect() {
        assertEquals("1", System.getenv("GROWTH_REDIS_IT"));
        int port = Integer.parseInt(System.getenv("GROWTH_REDIS_TEST_PORT"));
        String password = System.getenv("GROWTH_REDIS_TEST_PASSWORD");
        assertTrue(port > 1024 && port < 65536);
        assertNotNull(password);
        assertTrue(password.startsWith("test-only-"));
        first = factory(port, password);
        second = factory(port, password);
        redis = new StringRedisTemplate(first);
        left = new CoinClaimLimitDao(redis);
        right = new CoinClaimLimitDao(new StringRedisTemplate(second));
        keys.add(PREFIX + "global");
    }

    /** 每项仅删除本测试已知的键，不扫描或清空 Redis 数据库。 */
    @BeforeEach
    void reset() {
        redis.delete(keys);
    }

    /** 删除测试键并释放两套独立客户端资源。 */
    @AfterAll
    void close() {
        try {
            if (redis != null) redis.delete(keys);
        } finally {
            if (first != null) first.destroy();
            if (second != null) second.destroy();
        }
    }

    /** 两个客户端 32 个同时请求，同账号一秒窗口只放行五个。 */
    @Test
    void atomicallyLimitsConcurrentRequestsAcrossClients() throws Exception {
        String account = account();
        var executor = Executors.newFixedThreadPool(32);
        var ready = new CountDownLatch(32);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<Long>>();
            for (int i = 0; i < 32; i++) {
                var instance = i % 2 == 0 ? left : right;
                futures.add(
                    executor.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return instance.acquire(account, 5, 20);
                    })
                );
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            var results = new ArrayList<Long>();
            for (var future : futures) results.add(future.get(5, TimeUnit.SECONDS));
            assertEquals(
                5,
                results
                    .stream()
                    .filter(value -> value == 0)
                    .count()
            );
            assertEquals("5", redis.opsForValue().get(PREFIX + "account:" + account));
            assertEquals("5", redis.opsForValue().get(PREFIX + "global"));
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 全局阈值在不同账号间共享，拒绝时不会消耗新账号窗口名额。 */
    @Test
    void enforcesSharedGlobalWindowWithoutCountingRejectedAccount() {
        String a = account(),
            b = account(),
            rejected = account();
        assertEquals(0L, left.acquire(a, 5, 3));
        assertEquals(0L, right.acquire(a, 5, 3));
        assertEquals(0L, right.acquire(b, 5, 3));
        assertTrue(left.acquire(rejected, 5, 3) > 0);
        assertNull(redis.opsForValue().get(PREFIX + "account:" + rejected));
        assertEquals("3", redis.opsForValue().get(PREFIX + "global"));
    }

    /** 账号区分大小写；已拒绝的调用不续期，原窗口过期后恢复准入。 */
    @Test
    void expiresWithoutRenewalAndKeepsAccountsDistinct() throws Exception {
        String lower = account().toLowerCase(),
            upper = lower.toUpperCase();
        keys.add(PREFIX + "account:" + upper);
        assertEquals(0L, left.acquire(lower, 1, 20));
        assertEquals(0L, right.acquire(upper, 1, 20));
        long before = redis.getExpire(PREFIX + "account:" + lower, TimeUnit.MILLISECONDS);
        assertTrue(left.acquire(lower, 1, 20) > 0);
        assertTrue(redis.getExpire(PREFIX + "account:" + lower, TimeUnit.MILLISECONDS) <= before);
        Thread.sleep(1100);
        assertEquals(0L, right.acquire(lower, 1, 20));
    }

    /** 无 TTL、损坏计数、错误类型和非法配置都关闭准入，不改写损坏现场。 */
    @Test
    void failsClosedForCorruptKeysAndInvalidLimits() {
        String account = account(),
            key = PREFIX + "account:" + account;
        redis.opsForValue().set(key, "1");
        assertEquals(-1L, left.acquire(account, 5, 20));
        redis.opsForValue().set(key, "bad", Duration.ofMillis(1000));
        assertEquals(-1L, left.acquire(account, 5, 20));
        redis.delete(key);
        redis.opsForHash().put(key, "bad", "1");
        assertEquals(
            503,
            assertThrows(ApiException.class, () ->
                new CoinClaimRateLimiter(left, 5, 20).check(account)
            ).status
        );
        redis.delete(key);
        assertEquals(-1L, left.acquire(account, 0, 20));
        assertEquals(-1L, left.acquire(account, 5, 20001));
        assertNull(redis.opsForValue().get(PREFIX + "global"));
    }

    /** 临时 Redis 的实际 OOM 拒绝脚本时返回 503；恢复内存配置后正常准入。 */
    @Test
    void failsClosedOnActualRedisOutOfMemory() {
        String account = account();
        try {
            redis.execute(
                (RedisCallback<Void>) connection -> {
                    connection.serverCommands().setConfig("maxmemory", "1");
                    return null;
                }
            );
            assertEquals(
                503,
                assertThrows(ApiException.class, () ->
                    new CoinClaimRateLimiter(left, 5, 20).check(account)
                ).status
            );
        } finally {
            redis.execute(
                (RedisCallback<Void>) connection -> {
                    connection.serverCommands().setConfig("maxmemory", "16mb");
                    return null;
                }
            );
        }
        assertEquals(0L, left.acquire(account, 5, 20));
    }

    /** 商城双客户端竞争独立窗口，抢币窗口不受影响，坏键同样拒绝放行。 */
    @Test
    void shopUsesIndependentAtomicWindowAcrossClients() throws Exception {
        String account = account();
        String prefix = "miji:growth:{badge-shop-rate}:";
        keys.add(prefix + "account:" + account);
        keys.add(prefix + "global");
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<Future<Long>>();
            for (int i = 0; i < 32; i++) {
                var instance = i % 2 == 0 ? left : right;
                results.add(
                    executor.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return instance.acquireShop(account, 5, 20);
                    })
                );
            }
            start.countDown();
            int allowed = 0;
            for (var result : results) if (result.get(5, TimeUnit.SECONDS) == 0L) allowed++;
            assertEquals(5, allowed);
            assertEquals("5", redis.opsForValue().get(prefix + "account:" + account));
            assertEquals("5", redis.opsForValue().get(prefix + "global"));
            assertEquals(0L, left.acquire(account, 5, 20));
            assertEquals("1", redis.opsForValue().get(PREFIX + "global"));
            redis.opsForValue().set(prefix + "global", "broken", Duration.ofMillis(1000));
            assertEquals(
                503,
                assertThrows(ApiException.class, () ->
                    new cn.imlaomi.cloud.growth.service.BadgePurchaseRateLimiter(left, 5, 20).check(
                        account
                    )
                ).status
            );
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 创建仅连接本机测试 Redis 的独立资源。 */
    private LettuceConnectionFactory factory(int port, String password) {
        var configuration = new RedisStandaloneConfiguration("127.0.0.1", port);
        configuration.setPassword(password);
        var connection = new LettuceConnectionFactory(
            configuration,
            LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(2)).build()
        );
        connection.afterPropertiesSet();
        connection.start();
        return connection;
    }

    /** 唯一测试账号及对应清理键，符合业务账号长度限制。 */
    private String account() {
        String value = "it_" + UUID.randomUUID().toString().replace("-", "");
        keys.add(PREFIX + "account:" + value);
        return value;
    }
}
