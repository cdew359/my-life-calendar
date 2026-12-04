package cn.imlaomi.cloud.growth;

import static cn.imlaomi.cloud.common.util.GrowthBridgeTokens.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import cn.imlaomi.cloud.growth.client.CalendarProgressClient;
import cn.imlaomi.cloud.growth.client.DiaryProgressClient;
import cn.imlaomi.cloud.growth.service.GrowthProgressService;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 两个本机 HTTP 提供方、真实 Feign 与服务发现联调，不使用 Nacos 或真实用户数据。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "GROWTH_BRIDGE_SECRET=test-only-growth-bridge-key-at-least-32-characters",
    }
)
class GrowthProgressClientTest {

    private static final String SECRET = "test-only-growth-bridge-key-at-least-32-characters";
    private static final Provider CALENDAR = new Provider(
        CALENDAR_PROGRESS,
        "/internal/growth/calendar-progress",
        "completedPlanCount"
    );
    private static final Provider DIARY = new Provider(
        DIARY_PROGRESS,
        "/internal/growth/diary-progress",
        "diaryEntryCount"
    );

    @Autowired
    GrowthProgressService progress;

    @Autowired
    CalendarProgressClient calendars;

    @Autowired
    DiaryProgressClient diaries;

    @Autowired
    PlatformTransactionManager transactions;

    /** 仅替换服务发现地址，Feign 仍按生产的固定服务名和路径发起真实 HTTP 请求。 */
    @DynamicPropertySource
    static void discovery(DynamicPropertyRegistry properties) {
        properties.add(
            "spring.cloud.discovery.client.simple.instances.calendar-service[0].uri",
            CALENDAR::uri
        );
        properties.add(
            "spring.cloud.discovery.client.simple.instances.diary-service[0].uri",
            DIARY::uri
        );
    }

    /** 每个测试重置模拟提供方的响应、数量与请求计数。 */
    @BeforeEach
    void resetProviders() {
        CALENDAR.reset();
        DIARY.reset();
    }

    /** 关闭端口及模拟 HTTP 工作线程，不留下常驻服务。 */
    @AfterAll
    static void stopProviders() {
        CALENDAR.close();
        DIARY.close();
    }

    /** 两个提供方各自验签，证明原始正文、不同用途和同一账号贯穿真实 Feign 链路。 */
    @Test
    void retrievesBothMetricsWithBoundIdentity() {
        CALENDAR.count = 10;
        DIARY.count = 3;
        var result = progress.retrieve("alice");
        assertEquals(10, result.completedPlanCount());
        assertEquals(3, result.diaryEntryCount());
        assertTrue(result.calendarObservedAt() > 0);
        assertTrue(result.diaryObservedAt() > 0);
        assertEquals("alice", CALENDAR.account.get());
        assertEquals("alice", DIARY.account.get());
        assertEquals(1, CALENDAR.calls.get());
        assertEquals(1, DIARY.calls.get());
    }

    /** 合法零值保留，后续调用重新读取，不重放上次响应或串用账号。 */
    @Test
    void preservesZeroAndRefreshesOnEachCall() {
        assertEquals(0, progress.retrieve("alice").completedPlanCount());
        CALENDAR.count = 8;
        DIARY.count = 2;
        var next = progress.retrieve("bob");
        assertEquals(8, next.completedPlanCount());
        assertEquals(2, next.diaryEntryCount());
        assertEquals("bob", CALENDAR.account.get());
        assertEquals("bob", DIARY.account.get());
        assertEquals(2, CALENDAR.calls.get());
        assertEquals(2, DIARY.calls.get());
    }

    /** 任一依赖失败均不返回半份进度或默认零值，不自动重试失败调用。 */
    @Test
    void refusesPartialResultsAndDoesNotRetryErrors() {
        CALENDAR.status = 503;
        assertUnavailable();
        assertEquals(1, CALENDAR.calls.get());
        assertEquals(0, DIARY.calls.get());
        resetProviders();
        DIARY.status = 403;
        assertUnavailable();
        assertEquals(1, CALENDAR.calls.get());
        assertEquals(1, DIARY.calls.get());
    }

    /** 严格解码拒绝缺失、负数、数字字符串、小数、错用响应及额外字段。 */
    @Test
    void rejectsMalformedAndOversizedResponses() {
        for (String body : List.of(
            "{}",
            "null",
            "not-json",
            "{\"completedPlanCount\":0}",
            "{\"completedPlanCount\":-1,\"observedAt\":1}",
            "{\"completedPlanCount\":\"1\",\"observedAt\":1}",
            "{\"completedPlanCount\":1.9,\"observedAt\":1}",
            "{\"diaryEntryCount\":1,\"observedAt\":1}",
            "{\"completedPlanCount\":1,\"observedAt\":1,\"extra\":true}",
            "{\"completedPlanCount\":1,\"observedAt\":1} {}",
            "{\"completedPlanCount\":1,\"observedAt\":1}" + " ".repeat(8193)
        )) {
            // 保持观测时间有效，确保失败确实来自协议/大小校验而不是旧时间兜底拒绝。
            CALENDAR.override = body.replace(
                "\"observedAt\":1",
                "\"observedAt\":" + System.currentTimeMillis()
            );
            assertUnavailable();
        }
        CALENDAR.override = null;
        DIARY.override =
            "{\"diaryEntryCount\":null,\"observedAt\":" + System.currentTimeMillis() + "}";
        assertUnavailable();
    }

    /** 正文格式正确也不能使用明显过旧或超前的提供方观测时间。 */
    @Test
    void rejectsStaleAndFutureObservations() {
        CALENDAR.clockOffset = -60000;
        assertUnavailable();
        CALENDAR.clockOffset = 60000;
        assertUnavailable();
        CALENDAR.clockOffset = 0;
        DIARY.clockOffset = -60000;
        assertUnavailable();
        DIARY.clockOffset = 60000;
        assertUnavailable();
    }

    /** 不跟随重定向，防止把成长凭据发送到 Location 指定的其他地址。 */
    @Test
    void neverFollowsRedirects() {
        CALENDAR.status = 302;
        CALENDAR.redirect = DIARY.uri() + "/leaked-token";
        assertUnavailable();
        assertEquals(1, CALENDAR.calls.get());
        assertEquals(0, DIARY.calls.get());
    }

    /** 实际 3 秒读取超时生效，慢提供方不会自动重试或继续调用第二个接口。 */
    @Test
    void readTimeoutIsBoundedAndNotRetried() {
        CALENDAR.delayMillis = 4000;
        assertUnavailable();
        assertEquals(1, CALENDAR.calls.get());
        assertEquals(0, DIARY.calls.get());
    }

    /** 配置缺失及非法账号在发送前失败，不伪造凭据或请求任何提供方。 */
    @Test
    void refusesMissingSecretAndInvalidAccountBeforeSending() {
        var unconfigured = new GrowthProgressService(
            calendars,
            diaries,
            new GrowthBridgeTokens("")
        );
        var missing = assertThrows(ApiException.class, () -> unconfigured.retrieve("alice"));
        assertEquals(503, missing.status);
        var invalid = assertThrows(ApiException.class, () -> progress.retrieve("bad/account"));
        assertEquals(403, invalid.status);
        assertEquals(0, CALENDAR.calls.get());
        assertEquals(0, DIARY.calls.get());
    }

    /** Spring 事务代理禁止在已有数据库事务内进行远程统计，避免带锁等待网络。 */
    @Test
    void refusesNetworkCallsInsideDatabaseTransaction() {
        assertThrows(IllegalTransactionStateException.class, () ->
            new TransactionTemplate(transactions).execute(status -> progress.retrieve("alice"))
        );
        assertEquals(0, CALENDAR.calls.get());
        assertEquals(0, DIARY.calls.get());
    }

    /** 所有依赖故障统一为稳定 503，不泄露提供方正文、凭据或地址。 */
    private void assertUnavailable() {
        var failure = assertThrows(ApiException.class, () -> progress.retrieve("alice"));
        assertEquals(503, failure.status);
        assertEquals("成长进度暂不可用，请稍后重试", failure.getMessage());
    }

    /** 本机提供方只保存测试断言必需的账号和调用次数，不记录令牌。 */
    private static final class Provider {

        private final HttpServer server;
        private final ExecutorService executor = Executors.newFixedThreadPool(2);
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<String> account = new AtomicReference<>();
        private volatile long count, clockOffset, delayMillis;
        private volatile int status = 200;
        private volatile String override, redirect;

        /** 创建仅监听回环地址的临时端口，独立验证签名、路径、方法及原始正文。 */
        private Provider(String audience, String path, String countField) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.setExecutor(executor);
                server.createContext("/", exchange -> {
                    calls.incrementAndGet();
                    int code = status;
                    String custom = override,
                        location = redirect;
                    long delay = delayMillis,
                        value = count,
                        offset = clockOffset;
                    try {
                        String body = new String(
                            exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8
                        );
                        account.set(
                            new GrowthBridgeTokens(SECRET).verify(
                                exchange.getRequestHeaders().getFirst(HEADER),
                                audience,
                                body
                            )
                        );
                        if (
                            !"POST".equals(exchange.getRequestMethod()) ||
                            !path.equals(exchange.getRequestURI().getPath()) ||
                            !"{}".equals(body) ||
                            exchange.getRequestHeaders().getFirst("Authorization") != null
                        ) throw new IllegalArgumentException();
                    } catch (Exception failure) {
                        code = 403;
                    }
                    try {
                        if (delay > 0) TimeUnit.MILLISECONDS.sleep(delay);
                        String body =
                            custom != null
                                ? custom
                                : "{\"" +
                                  countField +
                                  "\":" +
                                  value +
                                  ",\"observedAt\":" +
                                  (System.currentTimeMillis() + offset) +
                                  "}";
                        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        if (location != null) exchange
                            .getResponseHeaders()
                            .set("Location", location);
                        exchange.sendResponseHeaders(code, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (IOException disconnected) {
                        // 超时测试中客户端主动断开属于预期，不输出任何请求信息。
                    } finally {
                        exchange.close();
                    }
                });
                server.start();
            } catch (IOException failure) {
                executor.shutdownNow();
                throw new IllegalStateException("Cannot start test provider", failure);
            }
        }

        /** 返回测试专用服务发现地址，不接受外部 URL。 */
        private String uri() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        /** 恢复合成响应与计数，供测试独立设置故障。 */
        private void reset() {
            calls.set(0);
            account.set(null);
            count = clockOffset = delayMillis = 0;
            status = 200;
            override = redirect = null;
        }

        /** 停止临时 HTTP 服务并中断未完成的模拟延迟。 */
        private void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
