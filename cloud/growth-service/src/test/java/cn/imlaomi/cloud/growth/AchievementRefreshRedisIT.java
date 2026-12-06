package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.AchievementRefreshLimitDao;
import cn.imlaomi.cloud.growth.exception.AchievementRefreshThrottled;
import cn.imlaomi.cloud.growth.service.AchievementRefreshRateLimiter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 显式运行的真实 Redis 验收；两个独立连接工厂模拟两个成长实例。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AchievementRefreshRedisIT {

    private LettuceConnectionFactory first;
    private LettuceConnectionFactory second;
    private StringRedisTemplate redis;
    private AchievementRefreshLimitDao left;
    private AchievementRefreshLimitDao right;
    private final List<String> ownedKeys = new ArrayList<>();

    /** 仅允许隔离运行器提供本机端口与测试专用密码，缺参数时拒绝连接。 */
    @BeforeAll
    void connect() {
        assertEquals("1", System.getenv("GROWTH_REDIS_IT"));
        int port = Integer.parseInt(System.getenv("GROWTH_REDIS_TEST_PORT"));
        assertTrue(port > 1024 && port < 65536);
        String password = System.getenv("GROWTH_REDIS_TEST_PASSWORD");
        assertNotNull(password);
        assertTrue(password.startsWith("test-only-"));
        first = factory(port, password);
        second = factory(port, password);
        redis = new StringRedisTemplate(first);
        left = new AchievementRefreshLimitDao(redis);
        right = new AchievementRefreshLimitDao(new StringRedisTemplate(second));
    }

    /** 每个实例使用独立客户端及连接资源，只连接本机临时 Redis。 */
    private LettuceConnectionFactory factory(int port, String password) {
        var configuration = new RedisStandaloneConfiguration("127.0.0.1", port);
        configuration.setPassword(password);
        var client = LettuceClientConfiguration.builder()
            .commandTimeout(Duration.ofSeconds(2))
            .build();
        var factory = new LettuceConnectionFactory(configuration, client);
        factory.afterPropertiesSet();
        factory.start();
        return factory;
    }

    /** 只清理本测试生成的键，不执行 FLUSHDB；最后关闭两套客户端。 */
    @AfterAll
    void close() {
        try {
            if (redis != null && !ownedKeys.isEmpty()) redis.delete(ownedKeys);
        } finally {
            if (first != null) first.destroy();
            if (second != null) second.destroy();
        }
    }

    /** 32 个同步竞争者通过两个独立客户端请求同账号，只有一个开始刷新。 */
    @Test
    void admitsOnlyOneConcurrentRequestAcrossInstances() throws Exception {
        String account = account();
        var executor = Executors.newFixedThreadPool(32);
        var ready = new CountDownLatch(32);
        var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<java.util.concurrent.Future<Long>>();
            for (int i = 0; i < 32; i++) {
                var instance = i % 2 == 0 ? left : right;
                results.add(
                    executor.submit(() -> {
                        ready.countDown();
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return instance.acquire(account);
                    })
                );
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int allowed = 0;
            for (var result : results) {
                long remaining = result.get(5, TimeUnit.SECONDS);
                if (remaining == 0) allowed++;
                else assertTrue(remaining > 0 && remaining <= 5000);
            }
            assertEquals(1, allowed);
            assertTrue(redis.getExpire(key(account), TimeUnit.MILLISECONDS) > 0);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 不同账号包括大小写各有独立资格，冷却返回向上取整等待秒数。 */
    @Test
    void isolatesAccountsAndReportsCooldown() {
        String account = account();
        String upper = account.toUpperCase(java.util.Locale.ROOT);
        ownedKeys.add(key(upper));
        var one = new AchievementRefreshRateLimiter(left);
        var two = new AchievementRefreshRateLimiter(right);
        one.check(account);
        two.check(upper);
        var failure = assertThrows(AchievementRefreshThrottled.class, () -> two.check(account));
        assertTrue(failure.retryAfterSeconds() >= 1 && failure.retryAfterSeconds() <= 5);
        assertEquals(429, failure.status);
    }

    /** 被拒绝的请求不续期，TTL 真正到期后另一个实例可重新取得资格。 */
    @Test
    void doesNotExtendCooldownAndAllowsAfterExpiry() throws Exception {
        String account = account();
        assertEquals(0L, left.acquire(account));
        long before = redis.getExpire(key(account), TimeUnit.MILLISECONDS);
        assertTrue(right.acquire(account) > 0);
        long after = redis.getExpire(key(account), TimeUnit.MILLISECONDS);
        assertTrue(after <= before);
        assertTrue(redis.expire(key(account), Duration.ofMillis(30)));
        Thread.sleep(80);
        assertEquals(0L, right.acquire(account));
        assertTrue(left.acquire(account) > 0);
    }

    /** 缺少 TTL 的异常键明确 503，不跳过保护，也不自动删除异常键。 */
    @Test
    void refusesCorruptPersistentKeyWithoutRepair() {
        String account = account();
        redis.opsForValue().set(key(account), "unexpected");
        assertEquals(-1L, left.acquire(account));
        var failure = assertThrows(ApiException.class, () ->
            new AchievementRefreshRateLimiter(right).check(account)
        );
        assertEquals(503, failure.status);
        assertEquals("unexpected", redis.opsForValue().get(key(account)));
        assertEquals(-1L, redis.getExpire(key(account)));
    }

    /** 为每项测试生成不可与真实用户相撞的账号，并记录唯一清理范围。 */
    private String account() {
        String account = "it_" + UUID.randomUUID().toString().replace("-", "");
        ownedKeys.add(key(account));
        return account;
    }

    /** 与生产 DAO 使用一致的固定业务命名空间。 */
    private String key(String account) {
        return "miji:growth:achievement-refresh:" + account;
    }
}
