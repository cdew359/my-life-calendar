package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import cn.imlaomi.cloud.common.util.Tokens;
import cn.imlaomi.cloud.growth.client.UserClient;
import cn.imlaomi.cloud.growth.config.AccountSecurityConfig;
import cn.imlaomi.cloud.growth.controller.*;
import cn.imlaomi.cloud.growth.dao.CoinClaimLimitDao;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.service.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** HTTP 到真实领取事务，仅用户网络与 Redis 准入边界使用合成响应。 */
@SpringBootTest(
    classes = CoinClaimHttpTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-claim-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql",
    }
)
class CoinClaimHttpTest {

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .build();

    @LocalServerPort
    int port;

    @Autowired
    Tokens tokens;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate db;

    @Autowired
    CoinPoolDao pools;

    @Autowired
    CoinClaimFixture.TestClock clock;

    @Autowired
    CoinClaimEndpointService endpoint;

    @Autowired
    PlatformTransactionManager transactions;

    @MockitoBean
    UserClient users;

    @MockitoBean
    CoinClaimLimitDao limits;

    /** 重置虚构起点与时钟，两个网络边界均断言没有数据库事务。 */
    @BeforeEach
    void reset() {
        clock.fixed = CoinClaimContract.NOW;
        clock.readings.clear();
        for (String table : List.of(
            "growth_coin_request",
            "growth_coin_transaction",
            "growth_wallet",
            "growth_coin_issue",
            "growth_coin_pool"
        ))
            db.update("DELETE FROM " + table);
        pools.insertInitial(
            CoinClaimContract.START,
            CoinClaimContract.NOW.minusSeconds(3600).toEpochMilli()
        );
        when(users.exists(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new AccountExistsResponse(true);
        });
        when(limits.acquire(anyString(), eq(5), eq(20))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return 0L;
        });
    }

    /** 匿名或过期请求不进入准入、发行与领取。 */
    @Test
    void authenticatesBeforeAnyBusinessWork() throws Exception {
        String body = body(id());
        assertEquals(401, send(null, body, "application/json").statusCode());
        assertEquals(401, send("Bearer invalid", body, "application/json").statusCode());
        assertEquals(
            401,
            send("Bearer " + tokens.issue("alice", -1), body, "application/json").statusCode()
        );
        verifyNoInteractions(users, limits);
        assertNoBusinessWrites();
    }

    /** 空、重复字段、多段、未知字段与非法 ID 在 Redis 和写库之前拒绝。 */
    @Test
    void strictlyAcceptsOnlyOneCanonicalRequestId() throws Exception {
        String id = id();
        for (String body : List.of(
            "",
            "{}",
            "[]",
            "null",
            "{",
            "{\"requestId\":null}",
            "{\"requestId\":123}",
            "{\"requestId\":\"BAD\"}",
            "{\"requestId\":\"" + id.toUpperCase() + "\"}",
            body(id) + "{}",
            "{\"requestId\":\"" + id + "\",\"requestId\":\"" + id + "\"}",
            "{\"requestId\":\"" + id + "\",\"amount\":100}"
        ))
            assertEquals(400, post("alice", body).statusCode(), body);
        verifyNoInteractions(limits);
        assertNoBusinessWrites();
    }

    /** 大小及媒体类型错误有明确状态，不被当成库存耗尽或服务异常。 */
    @Test
    void enforcesBodySizeAndJsonMediaType() throws Exception {
        assertEquals(413, post("alice", " ".repeat(1025)).statusCode());
        assertEquals(
            415,
            send("Bearer " + tokens.issue("alice", 1), body(id()), "text/plain").statusCode()
        );
        verifyNoInteractions(limits);
        assertNoBusinessWrites();
    }

    /** 首次领取补当天一枚并提交四项写入，响应使用字符串金额及 no-store。 */
    @Test
    void commitsOneCoinAndReplaysBeforeRedis() throws Exception {
        String id = id();
        var first = post("alice", body(id));
        assertEquals(200, first.statusCode());
        assertEquals("no-store", first.headers().firstValue("Cache-Control").orElseThrow());
        var result = json.readTree(first.body());
        assertEquals(9, result.size());
        assertEquals(id, result.path("requestId").asText());
        assertEquals("COIN_CLAIM", result.path("operation").asText());
        assertEquals("SUCCEEDED", result.path("status").asText());
        assertFalse(result.path("replayed").asBoolean());
        for (String field : List.of("amount", "balanceAfter", "walletVersion")) {
            assertTrue(result.path(field).isString());
            assertEquals("1", result.path(field).asText());
        }
        assertFalse(first.body().contains("alice"));
        assertFalse(first.body().contains("fingerprint"));
        when(limits.acquire("alice", 5, 20)).thenThrow(new IllegalStateException("redis down"));
        var replay = json.readTree(post("alice", body(id)).body());
        assertTrue(replay.path("replayed").asBoolean());
        assertEquals(result.path("transactionId"), replay.path("transactionId"));
        assertEquals(result.path("completedAt"), replay.path("completedAt"));
        verify(limits, times(1)).acquire("alice", 5, 20);
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
        assertEquals(0, pools.find().available());
    }

    /** 同一人可用不同请求连续领取，没有每日一枚限制。 */
    @Test
    void allowsMultipleDistinctClaimsForOneAccount() throws Exception {
        clock.fixed = CoinClaimContract.NOW.plusSeconds(2 * 86400);
        for (int i = 0; i < 3; i++) assertEquals(
            "SUCCEEDED",
            json
                .readTree(post("alice", body(id())).body())
                .path("status")
                .asText()
        );
        assertEquals(
            3,
            db.queryForObject(
                "SELECT balance FROM growth_wallet WHERE account_id='alice'",
                Long.class
            )
        );
        assertEquals(3, pools.find().totalClaimed());
    }

    /** 原 SOLD_OUT 后续依然重放零领取量，新币只属于新的主动请求。 */
    @Test
    void keepsSoldOutTerminalEvenAfterNextRelease() throws Exception {
        post("alice", body(id()));
        String id = id();
        var empty = post("bob", body(id));
        assertEquals(200, empty.statusCode());
        var result = json.readTree(empty.body());
        assertEquals("SOLD_OUT", result.path("status").asText());
        assertEquals("0", result.path("amount").asText());
        assertTrue(result.path("balanceAfter").isNull());
        clock.fixed = CoinClaimContract.NOW.plusSeconds(86400);
        when(limits.acquire("bob", 5, 20)).thenThrow(new IllegalStateException("redis down"));
        var replay = json.readTree(post("bob", body(id)).body());
        assertTrue(replay.path("replayed").asBoolean());
        assertEquals("SOLD_OUT", replay.path("status").asText());
        assertEquals(1, pools.find().totalIssued());
    }

    /** 限流带 Retry-After，Redis 不可用及损坏结果关闭准入且无业务写入。 */
    @Test
    void separatesThrottlingAndRedisFailureFromSoldOut() throws Exception {
        when(limits.acquire("alice", 5, 20)).thenReturn(250L);
        var limited = post("alice", body(id()));
        assertEquals(429, limited.statusCode());
        assertEquals("1", limited.headers().firstValue("Retry-After").orElseThrow());
        assertEquals("no-store", limited.headers().firstValue("Cache-Control").orElseThrow());
        for (Long invalid : new Long[] { null, -1L, 1001L }) {
            doReturn(invalid).when(limits).acquire("alice", 5, 20);
            assertEquals(503, post("alice", body(id())).statusCode());
        }
        when(limits.acquire("alice", 5, 20)).thenThrow(new IllegalStateException("OOM test"));
        assertEquals(503, post("alice", body(id())).statusCode());
        assertNoBusinessWrites();
    }

    /** 分享参数或伪造 header 不会把 bob 的领取写到 alice 钱包。 */
    @Test
    void bindsAccountToLoginOnly() throws Exception {
        String id = id();
        assertEquals(200, post("bob", body(id)).statusCode());
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_wallet WHERE account_id='alice'",
                Integer.class
            )
        );
        assertEquals(
            1,
            db.queryForObject(
                "SELECT balance FROM growth_wallet WHERE account_id='bob'",
                Long.class
            )
        );
        var response = query("alice", id);
        assertEquals("UNKNOWN", json.readTree(response.body()).path("status").asText());
    }

    /** 结果插入真实失败时其余写入回滚，恢复后原 ID 可正常领取。 */
    @Test
    void actualWriteFailureRollsBackAndOriginalIdCanRecover() throws Exception {
        String id = id();
        db.execute(
            "ALTER TABLE growth_coin_request ADD CONSTRAINT reject_http_claim CHECK (amount=0)"
        );
        try {
            assertEquals(503, post("alice", body(id)).statusCode());
        } finally {
            db.execute("ALTER TABLE growth_coin_request DROP CONSTRAINT reject_http_claim");
        }
        assertEquals(1, pools.find().available());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
        assertEquals("UNKNOWN", json.readTree(query("alice", id).body()).path("status").asText());
        assertEquals(
            "SUCCEEDED",
            json
                .readTree(post("alice", body(id)).body())
                .path("status")
                .asText()
        );
    }

    /** 对外编排拒绝已有事务，不在持有数据库连接时访问 Redis 或创建发行事务。 */
    @Test
    void refusesOuterTransactionBeforeAdmission() {
        assertThrows(IllegalTransactionStateException.class, () ->
            new TransactionTemplate(transactions).execute(status ->
                endpoint.claim(
                    "alice",
                    body(id()).getBytes(java.nio.charset.StandardCharsets.UTF_8)
                )
            )
        );
        verifyNoInteractions(limits);
        assertNoBusinessWrites();
    }

    /** 使用当前账号的合成登录令牌提交。 */
    private HttpResponse<String> post(String account, String body) throws Exception {
        return send("Bearer " + tokens.issue(account, 1), body, "application/json");
    }

    /** 原始 HTTP 正文用于测试非法 JSON，不输出任何真实凭据。 */
    private HttpResponse<String> send(String token, String body, String media) throws Exception {
        var builder = HttpRequest.newBuilder(
            URI.create(
                "http://127.0.0.1:" + port + "/api/growth/coin-claims?accountId=alice&amount=100"
            )
        )
            .timeout(Duration.ofSeconds(8))
            .header("Content-Type", media)
            .header("X-Account-ID", "alice")
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header("Authorization", token);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 超时或失败后使用原 ID 查询，GET 不承担补发。 */
    private HttpResponse<String> query(String account, String id) throws Exception {
        return http.send(
            HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/growth/requests/" + id)
            )
                .timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + tokens.issue(account, 1))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    /** 未通过身份、格式或准入时不发行、不创建钱包或结果。 */
    private void assertNoBusinessWrites() {
        assertEquals(0, pools.find().totalIssued());
        for (String table : List.of(
            "growth_wallet",
            "growth_coin_transaction",
            "growth_coin_request",
            "growth_coin_issue"
        ))
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
    }

    /** 为新的主动领取生成 UUID。 */
    private String id() {
        return UUID.randomUUID().toString();
    }

    /** 只传稳定请求 UUID。 */
    private String body(String id) {
        return "{\"requestId\":\"" + id + "\"}";
    }

    /** HTTP 最小配置共用真实业务，Redis 与账号通过测试专用 Bean 替换。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @Import({
        CoinClaimFixture.class,
        AccountSecurityConfig.class,
        AchievementRefreshErrors.class,
        CoinClaimController.class,
        CoinRequestController.class,
        CoinClaimEndpointService.class,
        CoinClaimRateLimiter.class,
    })
    static class Fixture {}
}
