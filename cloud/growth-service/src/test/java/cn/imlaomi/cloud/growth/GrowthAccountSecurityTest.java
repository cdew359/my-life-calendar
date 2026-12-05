package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.common.util.Tokens;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** 完整登录过滤器与真实 Feign 联调，只连接本机临时用户提供方。 */
@SpringBootTest(
    classes = GrowthApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-auth;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "LEGACY_TOKEN_SECRET=test-only-previous-login-key-at-least-32-characters",
    }
)
@Import(GrowthAccountSecurityTest.ProbeConfiguration.class)
class GrowthAccountSecurityTest {

    private static final String KEY = "test-only-growth-user-internal-key";
    private static final Provider USER = new Provider();
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .build();

    @LocalServerPort
    int port;

    @Autowired
    Tokens tokens;

    /** 通过本机服务发现替换用户服务实例，保留固定 Feign 名称和接口路径。 */
    @DynamicPropertySource
    static void discovery(DynamicPropertyRegistry properties) {
        properties.add(
            "spring.cloud.discovery.client.simple.instances.user-service[0].uri",
            USER::uri
        );
    }

    /** 每个用例恢复提供方正常响应及请求计数。 */
    @BeforeEach
    void resetProvider() {
        USER.status = 200;
        USER.body = "{\"exists\":true}";
        USER.delay = 0;
        USER.calls.set(0);
        USER.redirects.set(0);
        USER.account.set(null);
        USER.invalidHeaders.set(false);
    }

    /** 关闭模拟用户服务、端口和线程，不留下常驻进程。 */
    @AfterAll
    static void stopProvider() {
        USER.server.stop(0);
        USER.executor.shutdownNow();
    }

    /** 无令牌、错误前缀、签名篡改和过期令牌均在本地拒绝，不调用用户服务。 */
    @Test
    void rejectsInvalidLoginBeforeCallingUsers() throws Exception {
        assertError(send(null), 401, "未登录或登录已过期");
        assertError(send("Basic abc"), 401, "未登录或登录已过期");
        assertError(send("Bearer invalid"), 401, "未登录或登录已过期");
        String valid = tokens.issue("alice", 1);
        assertError(
            send("Bearer " + (valid.charAt(0) == 'a' ? "b" : "a") + valid.substring(1)),
            401,
            "未登录或登录已过期"
        );
        assertError(send("Bearer " + tokens.issue("alice", -1)), 401, "未登录或登录已过期");
        assertEquals(0, USER.calls.get());
    }

    /** 请求头和查询参数不能覆盖签名账号，用户服务只收到独立内部密钥。 */
    @Test
    void bindsAccountToLoginAndSeparatesInternalCredentials() throws Exception {
        var alice = send("Bearer " + tokens.issue("alice", 1));
        assertEquals(200, alice.statusCode());
        assertEquals("{\"account\":\"alice\"}", alice.body());
        assertEquals("alice", USER.account.get());
        var bob = send("Bearer " + tokens.issue("bob", 1));
        assertEquals("{\"account\":\"bob\"}", bob.body());
        assertEquals("bob", USER.account.get());
        assertEquals(2, USER.calls.get());
        assertFalse(USER.invalidHeaders.get());
    }

    /** 签名有效但账号格式非法时不把账号拼入内部路径。 */
    @Test
    void refusesInvalidSignedAccount() throws Exception {
        for (String account : new String[] { "../bob", "a/b", "a".repeat(49), "" }) {
            assertError(send("Bearer " + tokens.issue(account, 1)), 401, "未登录或登录已过期");
        }
        assertEquals(0, USER.calls.get());
    }

    /** 每次确认账号，不缓存上一次存在状态，账号删除立即使后续请求失效。 */
    @Test
    void checksAccountAgainAfterDeletion() throws Exception {
        String header = "Bearer " + tokens.issue("alice", 1);
        assertEquals(200, send(header).statusCode());
        USER.body = "{\"exists\":false}";
        assertError(send(header), 401, "未登录或登录已过期");
        assertEquals(2, USER.calls.get());
    }

    /** 旧密钥仅用于验证已有兼容登录，账号存在性仍重新查询。 */
    @Test
    void acceptsConfiguredLegacyLogin() throws Exception {
        var previous = new Tokens("test-only-previous-login-key-at-least-32-characters");
        assertEquals(200, send("Bearer " + previous.issue("alice", 1)).statusCode());
        assertEquals(1, USER.calls.get());
    }

    /** 用户服务错误不能伪装为登录失效，也不能传播错误正文或自动重试。 */
    @Test
    void mapsProviderErrorsToStableUnavailable() throws Exception {
        for (int status : new int[] { 403, 500, 503 }) {
            USER.status = status;
            USER.body = "private-provider-error " + KEY;
            int before = USER.calls.get();
            assertError(send("Bearer " + tokens.issue("alice", 1)), 503, "账号服务暂时不可用");
            assertEquals(before + 1, USER.calls.get());
        }
    }

    /** 缺字段、空值、类型转换、额外字段和多段 JSON 都是协议故障，不能作为不存在处理。 */
    @Test
    void refusesMalformedAccountResponses() throws Exception {
        for (String body : new String[] {
            "{}",
            "null",
            "",
            "{\"exists\":null}",
            "{\"exists\":\"true\"}",
            "{\"exists\":1}",
            "{\"exists\":true,\"account\":\"bob\"}",
            "{\"exists\":true} {}",
            "not-json",
        }) {
            USER.body = body;
            assertError(send("Bearer " + tokens.issue("alice", 1)), 503, "账号服务暂时不可用");
        }
        assertEquals(9, USER.calls.get());
    }

    /** 即便布尔响应合法，超过上限的响应也不能继续解析。 */
    @Test
    void refusesOversizedAccountResponse() throws Exception {
        USER.body = "{\"exists\":true}" + " ".repeat(1025);
        assertError(send("Bearer " + tokens.issue("alice", 1)), 503, "账号服务暂时不可用");
        assertEquals(1, USER.calls.get());
    }

    /** 不跟随用户服务重定向，避免内部密钥转发到另一个地址。 */
    @Test
    void refusesRedirectWithoutLeakingKey() throws Exception {
        USER.status = 302;
        assertError(send("Bearer " + tokens.issue("alice", 1)), 503, "账号服务暂时不可用");
        assertEquals(1, USER.calls.get());
        assertEquals(0, USER.redirects.get());
    }

    /** 提供方长时间无响应会在读取超时后返回 503，且不会重复发起请求。 */
    @Test
    void boundsProviderWaitAndDoesNotRetry() throws Exception {
        USER.delay = 4500;
        long started = System.nanoTime();
        assertError(send("Bearer " + tokens.issue("alice", 1)), 503, "账号服务暂时不可用");
        long elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertTrue(elapsed >= 2000 && elapsed < 6000, "Read timeout must bound the request");
        assertEquals(1, USER.calls.get());
    }

    /** 发起真实 HTTP 请求，并尝试用非可信账号参数覆盖签名身份。 */
    private HttpResponse<String> send(String authorization) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/growth/_auth-probe?account=bob")
        )
            .timeout(Duration.ofSeconds(8))
            .header("X-Account-ID", "bob")
            .GET();
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 核对固定错误响应，确保没有泄露上游正文、令牌或密钥。 */
    private void assertError(HttpResponse<String> response, int status, String message) {
        assertEquals(status, response.statusCode());
        assertEquals("{\"error\":\"" + message + "\"}", response.body());
    }

    /** 仅本测试显式导入探针，不进入其他测试或生产组件扫描。 */
    @TestConfiguration(proxyBeanMethods = false)
    @Import(AuthProbe.class)
    static class ProbeConfiguration {}

    /** 只存在于测试代码的控制器，证明业务读取的是过滤器写入的账号。 */
    @TestComponent
    @RestController
    static class AuthProbe {

        /** 返回已经验证的请求账号，不接受用户指定账号。 */
        @GetMapping("/api/growth/_auth-probe")
        Map<String, String> account(@RequestAttribute(ApiSecurity.ACCOUNT) String account) {
            return Map.of("account", account);
        }
    }

    /** 提供固定内部用户接口及可控异常，不依赖 Nacos 或真实账号。 */
    static class Provider {

        final HttpServer server;
        final ExecutorService executor = Executors.newFixedThreadPool(2);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger redirects = new AtomicInteger();
        final AtomicReference<String> account = new AtomicReference<>();
        final AtomicReference<Boolean> invalidHeaders = new AtomicReference<>(false);
        volatile int status = 200;
        volatile String body = "{\"exists\":true}";
        volatile long delay;

        /** 在本机随机端口启动用户查询和重定向目标。 */
        Provider() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.setExecutor(executor);
                server.createContext("/internal/accounts/", this::handle);
                server.createContext("/redirect-target", exchange -> {
                    redirects.incrementAndGet();
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                });
                server.start();
            } catch (IOException failure) {
                executor.shutdownNow();
                throw new IllegalStateException(failure);
            }
        }

        /** 返回本机服务发现实例地址。 */
        String uri() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        /** 记录真实调用路径和认证头，按用例返回协议内容或故障。 */
        void handle(HttpExchange exchange) throws IOException {
            calls.incrementAndGet();
            account.set(
                exchange.getRequestURI().getPath().substring("/internal/accounts/".length())
            );
            invalidHeaders.set(
                !"GET".equals(exchange.getRequestMethod()) ||
                    !KEY.equals(exchange.getRequestHeaders().getFirst("X-Internal-Key")) ||
                    exchange.getRequestHeaders().getFirst("Authorization") != null
            );
            int responseStatus = status;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try {
                if (delay > 0) Thread.sleep(delay);
                if (responseStatus == 302) exchange
                    .getResponseHeaders()
                    .add("Location", uri() + "/redirect-target");
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(responseStatus, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        }
    }
}
