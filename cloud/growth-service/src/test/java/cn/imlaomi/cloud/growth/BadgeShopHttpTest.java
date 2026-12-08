package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import cn.imlaomi.cloud.common.util.Tokens;
import cn.imlaomi.cloud.growth.CoinPoolHttpTest.ReadTrace;
import cn.imlaomi.cloud.growth.client.UserClient;
import cn.imlaomi.cloud.growth.config.AccountSecurityConfig;
import cn.imlaomi.cloud.growth.controller.*;
import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.service.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

/** HTTP→共享鉴权→真实业务/SQL/事务，只替换远程账号和 Redis 网络边界。 */
@SpringBootTest(
    classes = BadgeShopHttpTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:badge-shop-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql,classpath:/badge-shop-test-schema.sql",
    }
)
class BadgeShopHttpTest {

    @LocalServerPort
    int port;

    @Autowired
    Tokens tokens;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate db;

    @Autowired
    BadgeDefinitionDao definitions;

    @Autowired
    WalletService wallets;

    @Autowired
    PlatformTransactionManager manager;

    @Autowired
    ReadTrace trace;

    @MockitoBean
    UserClient users;

    @MockitoBean
    CoinClaimLimitDao limits;

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .build();

    /** 合成网络响应明确检查远程调用发生在数据库事务之外。 */
    @BeforeEach
    void resetData() {
        trace.monitor = false;
        trace.sql.clear();
        for (String table : List.of(
            "growth_badge_display",
            "growth_user_badge",
            "growth_badge_order",
            "growth_badge_definition",
            "growth_user_achievement",
            "growth_coin_request",
            "growth_coin_issue",
            "growth_coin_pool",
            "growth_coin_transaction",
            "growth_wallet"
        ))
            db.update("DELETE FROM " + table);
        for (String code : List.of("cat_paw", "little_star", "four_leaf_clover"))
            definitions.insertMissing(BadgeShopDaoContract.definition(code));
        when(users.exists(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new AccountExistsResponse(true);
        });
        when(limits.acquireShop(anyString(), eq(5), eq(20))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return 0L;
        });
    }

    /** 五个新路由均要求有效登录，伪造账号 header 不能代替签名。 */
    @Test
    void authenticatesAllFiveRoutesBeforeBusiness() throws Exception {
        for (String path : List.of(
            "/shop/badges",
            "/shop/purchases/" + BadgeShopContract.id(),
            "/badges/mine"
        ))
            assertEquals(401, send(null, "GET", path, "", "application/json").statusCode());
        assertEquals(
            401,
            send(
                null,
                "POST",
                "/shop/purchases",
                body(BadgeShopContract.command("cat_paw")),
                "application/json"
            ).statusCode()
        );
        assertEquals(
            401,
            send(
                "Bearer bad",
                "PUT",
                "/badges/display",
                display(null, "0"),
                "application/json"
            ).statusCode()
        );
        assertEquals(
            401,
            send(
                "Bearer " + tokens.issue("alice", -1),
                "GET",
                "/shop/badges",
                "",
                "application/json"
            ).statusCode()
        );
        verifyNoInteractions(users, limits);
        assertEquals(0, count("growth_wallet"));
    }

    /** 删除账号和依赖故障有明确失败，不能继续购买或展示。 */
    @Test
    void refusesDeletedAccountsAndUserProviderFailures() throws Exception {
        when(users.exists("alice")).thenReturn(new AccountExistsResponse(false));
        assertEquals(
            401,
            call(
                "alice",
                "POST",
                "/shop/purchases",
                body(BadgeShopContract.command("cat_paw"))
            ).statusCode()
        );
        when(users.exists("alice")).thenThrow(
            new IllegalStateException("test provider unavailable")
        );
        assertEquals(503, call("alice", "GET", "/badges/mine", "").statusCode());
        verifyNoInteractions(limits);
        assertEquals(0, count("growth_wallet"));
    }

    /** 完整购买、核对、本人列表、佩戴及取消，并验证公开负流水和零余额。 */
    @Test
    void supportsCompleteHttpFlowAndWalletDebitViews() throws Exception {
        fund("alice", 1);
        var command = BadgeShopContract.command("cat_paw");
        var response = call(
            "alice",
            "POST",
            "/shop/purchases?accountId=bob&price=0",
            body(command)
        );
        assertEquals(200, response.statusCode());
        noStore(response);
        var purchase = json.readTree(response.body());
        assertEquals("SUCCEEDED", purchase.path("status").asText());
        assertTrue(purchase.path("result").path("chargedCoins").isString());
        assertEquals("0", purchase.path("result").path("balanceAfter").asText());
        var query = call("alice", "GET", "/shop/purchases/" + command.requestId(), "");
        assertEquals(purchase.path("result"), json.readTree(query.body()).path("result"));
        noStore(query);
        var mine = call("alice", "GET", "/badges/mine", "");
        assertEquals(1, json.readTree(mine.body()).path("items").size());
        noStore(mine);
        var set = call("alice", "PUT", "/badges/display", display("cat_paw", "0"));
        assertEquals(200, set.statusCode());
        assertEquals("1", json.readTree(set.body()).path("version").asText());
        noStore(set);
        assertEquals(200, call("alice", "PUT", "/badges/display", display(null, "1")).statusCode());
        var balance = call("alice", "GET", "/overview", "");
        assertEquals(200, balance.statusCode());
        assertEquals("0", json.readTree(balance.body()).path("balance").asText());
        var ledger = call("alice", "GET", "/wallet/transactions?sourceType=SHOP_PURCHASE", "");
        assertEquals(200, ledger.statusCode());
        assertEquals(
            "-1",
            json.readTree(ledger.body()).path("items").get(0).path("delta").asText()
        );
        assertFalse(response.body().contains("fingerprint"));
        assertFalse(response.body().contains("sourceReference"));
        assertFalse(response.body().contains("accountId"));
    }

    /** 重复请求先核对历史，Redis 故障不阻断重放；更换内容返回冲突。 */
    @Test
    void replaysWithoutRedisAndConflictsBeforeAdmission() throws Exception {
        fund("alice", 1);
        var command = BadgeShopContract.command("cat_paw");
        assertEquals(200, call("alice", "POST", "/shop/purchases", body(command)).statusCode());
        clearInvocations(limits);
        when(limits.acquireShop(anyString(), anyInt(), anyInt())).thenThrow(
            new IllegalStateException("test redis down")
        );
        var retry = call("alice", "POST", "/shop/purchases", body(command));
        assertEquals(200, retry.statusCode());
        assertTrue(json.readTree(retry.body()).path("replayed").asBoolean());
        assertEquals(
            409,
            call(
                "alice",
                "POST",
                "/shop/purchases",
                body(new PurchaseCommand(command.requestId(), "little_star", 1))
            ).statusCode()
        );
        verifyNoInteractions(limits);
        assertEquals(1, count("growth_badge_order"));
    }

    /** 同 ID 不同账号严格隔离，金额和账号只能由签名上下文决定。 */
    @Test
    void isolatesRequestAndOwnershipBySignedAccount() throws Exception {
        fund("alice", 1);
        fund("bob", 1);
        var command = BadgeShopContract.command("cat_paw");
        call("alice", "POST", "/shop/purchases", body(command));
        var hidden = call(
            "bob",
            "GET",
            "/shop/purchases/" + command.requestId() + "?accountId=alice",
            ""
        );
        assertEquals("UNKNOWN", json.readTree(hidden.body()).path("status").asText());
        assertTrue(json.readTree(hidden.body()).path("result").isNull());
        assertEquals(
            403,
            call("bob", "PUT", "/badges/display", display("cat_paw", "0")).statusCode()
        );
        assertEquals(
            0,
            json
                .readTree(call("bob", "GET", "/badges/mine?accountId=alice", "").body())
                .path("items")
                .size()
        );
        assertEquals(
            "SOLD_OUT",
            json
                .readTree(call("bob", "POST", "/shop/purchases", body(command)).body())
                .path("status")
                .asText()
        );
    }

    /** 严格三字段 JSON，拒绝重复键、尾随、多余字段、无效类型和非规范版本。 */
    @Test
    void strictlyParsesPurchaseBeforeRedisOrWalletWrites() throws Exception {
        String valid = body(BadgeShopContract.command("cat_paw"));
        var bad = new ArrayList<>(
            List.of(
                "",
                "{}",
                "[]",
                "null",
                "{",
                valid + "{}",
                valid.replace(
                    "\"expectedDefinitionVersion\":\"1\"",
                    "\"expectedDefinitionVersion\":1"
                ),
                valid.replace(
                    "\"expectedDefinitionVersion\":\"1\"",
                    "\"expectedDefinitionVersion\":\"01\""
                ),
                valid.replace(
                    "\"expectedDefinitionVersion\":\"1\"",
                    "\"expectedDefinitionVersion\":\"0\""
                ),
                valid.replace(
                    "\"expectedDefinitionVersion\":\"1\"",
                    "\"expectedDefinitionVersion\":\"9223372036854775808\""
                ),
                valid.replace("cat_paw", "../cat_paw"),
                valid.replace("cat_paw", "CAT_PAW"),
                valid.substring(0, valid.length() - 1) + ",\"price\":0}",
                valid.substring(0, valid.length() - 1) + ",\"accountId\":\"bob\"}",
                valid.substring(0, valid.length() - 1) + ",\"badgeCode\":\"little_star\"}"
            )
        );
        for (String value : bad)
            assertEquals(400, call("alice", "POST", "/shop/purchases", value).statusCode(), value);
        verifyNoInteractions(limits);
        assertEquals(0, count("growth_wallet"));
        assertEquals(0, count("growth_badge_order"));
    }

    /** 展示取消需要显式 null 和版本，错误正文不初始化展示或钱包。 */
    @Test
    void strictlyParsesDisplayAndProtectsStaleVersions() throws Exception {
        for (String body : List.of(
            "{}",
            "{\"badgeCode\":null}",
            "{\"expectedVersion\":\"0\"}",
            "{\"badgeCode\":null,\"expectedVersion\":0}",
            "{\"badgeCode\":12,\"expectedVersion\":\"0\"}",
            "{\"badgeCode\":null,\"expectedVersion\":\"-1\"}",
            display(null, "0") + "{}"
        ))
            assertEquals(400, call("alice", "PUT", "/badges/display", body).statusCode());
        assertEquals(0, count("growth_wallet"));
        assertEquals(0, count("growth_badge_display"));
        assertEquals(200, call("alice", "PUT", "/badges/display", display(null, "0")).statusCode());
        assertEquals(409, call("alice", "PUT", "/badges/display", display(null, "0")).statusCode());
        assertEquals(
            "1",
            json
                .readTree(call("alice", "GET", "/badges/mine", "").body())
                .path("display")
                .path("version")
                .asText()
        );
    }

    /** 两个写路由都限制正文大小与媒体类型，先于 Redis 和写库失败。 */
    @Test
    void limitsBodiesAndRequiresJsonMediaType() throws Exception {
        for (String method : List.of("POST", "PUT")) {
            String path = method.equals("POST") ? "/shop/purchases" : "/badges/display";
            assertEquals(413, call("alice", method, path, " ".repeat(1025)).statusCode());
            assertEquals(
                415,
                send(
                    "Bearer " + tokens.issue("alice", 1),
                    method,
                    path,
                    "{}",
                    "text/plain"
                ).statusCode()
            );
        }
        verifyNoInteractions(limits);
        assertEquals(0, count("growth_wallet"));
    }

    /** 限流有等待头且无业务写入；异常、坏键、无返回均不能绕过准入。 */
    @Test
    void returnsRateLimitAndFailsClosedOnRedisFaults() throws Exception {
        when(limits.acquireShop("alice", 5, 20)).thenReturn(250L);
        var command = BadgeShopContract.command("cat_paw");
        var limited = call("alice", "POST", "/shop/purchases", body(command));
        assertEquals(429, limited.statusCode());
        assertEquals("1", limited.headers().firstValue("Retry-After").orElseThrow());
        noStore(limited);
        for (Long value : Arrays.asList(null, -1L, 1001L)) {
            when(limits.acquireShop("alice", 5, 20)).thenReturn(value);
            assertEquals(503, call("alice", "POST", "/shop/purchases", body(command)).statusCode());
        }
        when(limits.acquireShop("alice", 5, 20)).thenThrow(
            new IllegalStateException("test redis fault")
        );
        assertEquals(503, call("alice", "POST", "/shop/purchases", body(command)).statusCode());
        assertEquals(0, count("growth_wallet"));
        assertEquals(0, count("growth_badge_order"));
    }

    /** 查询不写数据、不取行锁，真实 MyBatis 观察器检查只读 RR 属性。 */
    @Test
    void getRoutesArePlainReadOnlySnapshotsWithStablePaging() throws Exception {
        trace.monitor = true;
        for (String path : List.of(
            "/shop/badges?pageSize=2",
            "/badges/mine",
            "/shop/purchases/" + BadgeShopContract.id()
        )) {
            var response = call("alice", "GET", path, "");
            assertEquals(200, response.statusCode());
            noStore(response);
        }
        trace.monitor = false;
        assertFalse(trace.sql.isEmpty());
        assertTrue(trace.sql.stream().allMatch(sql -> sql.stripLeading().startsWith("SELECT")));
        assertTrue(trace.sql.stream().noneMatch(sql -> sql.contains("FOR UPDATE")));
        assertEquals(0, count("growth_wallet"));
        assertEquals(0, count("growth_badge_display"));
        verifyNoInteractions(limits);
        var first = json.readTree(call("alice", "GET", "/shop/badges?pageSize=2", "").body());
        assertTrue(first.path("hasMore").asBoolean());
        assertEquals(
            1,
            json
                .readTree(
                    call(
                        "alice",
                        "GET",
                        "/shop/badges?pageSize=2&afterCode=" + first.path("nextAfterCode").asText(),
                        ""
                    ).body()
                )
                .path("items")
                .size()
        );
    }

    /** 非法游标、页长或请求编号不进入无界 SQL。 */
    @Test
    void validatesQueryParametersAndRequestId() throws Exception {
        for (String path : List.of(
            "/shop/badges?pageSize=0",
            "/shop/badges?pageSize=101",
            "/shop/badges?pageSize=oops",
            "/shop/badges?afterCode=BAD",
            "/badges/mine?pageSize=-1",
            "/badges/mine?afterCode=BAD",
            "/shop/purchases/not-uuid"
        ))
            assertEquals(400, call("alice", "GET", path, "").statusCode());
        assertEquals(0, count("growth_wallet"));
        verifyNoInteractions(limits);
    }

    /** 确定业务失败是正常结果，商品不存在和数据库故障不能伪装成购买成功。 */
    @Test
    void distinguishesBusinessFailureMissingProductAndDatabaseFault() throws Exception {
        var insufficient = call(
            "alice",
            "POST",
            "/shop/purchases",
            body(BadgeShopContract.command("cat_paw"))
        );
        assertEquals(200, insufficient.statusCode());
        assertEquals(
            "INSUFFICIENT_BALANCE",
            json.readTree(insufficient.body()).path("status").asText()
        );
        assertEquals(
            404,
            call(
                "alice",
                "POST",
                "/shop/purchases",
                body(BadgeShopContract.command("missing"))
            ).statusCode()
        );
        db.execute("ALTER TABLE growth_badge_definition RENAME TO unavailable_badges");
        try {
            assertEquals(503, call("alice", "GET", "/shop/badges", "").statusCode());
        } finally {
            db.execute("ALTER TABLE unavailable_badges RENAME TO growth_badge_definition");
        }
    }

    /** 合法资金样本由实际奖励 Service 和事务写入。 */
    private void fund(String account, long amount) {
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(s ->
            wallets.post(
                new WalletPostingCommand(
                    account,
                    CoinSource.ACHIEVEMENT,
                    "achievement:" + BadgeShopContract.id(),
                    amount
                )
            )
        );
    }

    /** 仅对固定测试表计数。 */
    private int count(String table) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    /** 使用合成签名令牌请求，不能通过附加账号 header 选择身份。 */
    private HttpResponse<String> call(String account, String method, String path, String body)
        throws Exception {
        return send("Bearer " + tokens.issue(account, 1), method, path, body, "application/json");
    }

    /** 发送原始正文，允许测试严格解析与错误媒体类型，不输出凭据。 */
    private HttpResponse<String> send(
        String authorization,
        String method,
        String path,
        String body,
        String media
    ) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/growth" + path)
        )
            .timeout(Duration.ofSeconds(8))
            .header("Content-Type", media)
            .header("X-Account-ID", "bob")
            .method(
                method,
                method.equals("GET")
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body)
            );
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 转换严格购买正文，不通过手工字符串传递账号或价格。 */
    private String body(PurchaseCommand command) {
        return new String(BadgeShopContract.body(command), StandardCharsets.UTF_8);
    }

    /** 选择与取消统一使用显式版本字符串。 */
    private String display(String code, String version) {
        return (
            "{\"badgeCode\":" +
            (code == null ? "null" : "\"" + code + "\"") +
            ",\"expectedVersion\":\"" +
            version +
            "\"}"
        );
    }

    /** 个人数据和业务结果均不应被浏览器缓存。 */
    private void noStore(HttpResponse<String> response) {
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
    }

    /** 最小 HTTP 上下文复用真实业务，不初始化默认成就或连接服务发现。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @Import({
        BadgeShopFixture.class,
        AccountSecurityConfig.class,
        AchievementRefreshErrors.class,
        BadgeShopController.class,
        GrowthController.class,
        GrowthQueryService.class,
        GrowthReadService.class,
    })
    static class Fixture {

        /** 每个上下文使用自己的 SQL 观察器。 */
        @Bean
        ReadTrace shopReadTrace() {
            return new ReadTrace();
        }
    }
}
