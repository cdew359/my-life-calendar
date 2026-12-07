package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.Tokens;
import cn.imlaomi.cloud.growth.CoinPoolHttpTest.ReadTrace;
import cn.imlaomi.cloud.growth.client.UserClient;
import cn.imlaomi.cloud.growth.config.AccountSecurityConfig;
import cn.imlaomi.cloud.growth.controller.GrowthController;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.service.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

/** 三个接口的真实 HTTP、登录、Mapper 与只读事务；仅用户服务为合成提供方。 */
@SpringBootTest(
    classes = GrowthReadHttpTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-basic-reads;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql",
    }
)
class GrowthReadHttpTest {

    private static final List<String> PATHS = List.of(
        "/capabilities",
        "/overview",
        "/wallet/transactions"
    );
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
    PlatformTransactionManager transactions;

    @Autowired
    WalletService wallets;

    @Autowired
    AchievementDefinitionService definitions;

    @Autowired
    AchievementUnlockService unlocks;

    @Autowired
    GrowthQueryService queries;

    @Autowired
    ReadTrace trace;

    @MockitoBean
    UserClient users;

    /** 清理隔离数据；提供方验证身份时不占用本地查询事务。 */
    @BeforeEach
    void reset() {
        trace.monitor = false;
        trace.sql.clear();
        for (String table : List.of(
            "growth_coin_request",
            "growth_user_achievement",
            "growth_coin_transaction",
            "growth_wallet",
            "growth_coin_issue",
            "growth_coin_pool",
            "growth_achievement_definition"
        ))
            db.update("DELETE FROM " + table);
        definitions.initializeDefaults();
        when(users.exists(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new AccountExistsResponse(true);
        });
    }

    /** 三个入口都先拒绝匿名、非法及过期登录，不读取本地钱包。 */
    @Test
    void authenticatesAllThreeEndpointsBeforeSql() throws Exception {
        trace.monitor = true;
        for (String path : PATHS) {
            assertEquals(401, send(null, path).statusCode());
            assertEquals(401, send("Bearer invalid", path).statusCode());
            assertEquals(401, send("Bearer " + tokens.issue("alice", -1), path).statusCode());
        }
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
        verifyNoInteractions(users);
    }

    /** 用户删除和依赖故障区分 401/503，能力接口也不能绕过账号存在性校验。 */
    @Test
    void distinguishesDeletedAccountAndIdentityDependencyFailure() throws Exception {
        trace.monitor = true;
        when(users.exists("alice")).thenReturn(new AccountExistsResponse(false));
        for (String path : PATHS) assertEquals(401, get("alice", path).statusCode());
        when(users.exists("alice")).thenThrow(new IllegalStateException("private user failure"));
        for (String path : PATHS) assertEquals(503, get("alice", path).statusCode());
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 能力说明无本地 SQL，不虚构商城支持，也不因为业务表暂不可用而伪称依赖健康。 */
    @Test
    void capabilitiesDeclareOnlyImplementedProtocolWithoutBusinessQueries() throws Exception {
        var before = rows();
        trace.monitor = true;
        var response = get("alice", "/capabilities");
        trace.monitor = false;
        assertEquals(200, response.statusCode());
        assertNoStore(response);
        var body = json.readTree(response.body());
        assertEquals(3, body.size());
        assertEquals("growth-v1", body.path("protocol").asText());
        assertEquals("BAIBAI_COIN", body.path("currency").asText());
        assertEquals(7, body.path("features").size());
        assertTrue(
            body
                .path("features")
                .valueStream()
                .map(JsonNode::asText)
                .toList()
                .containsAll(List.of("wallet-overview", "wallet-transactions", "coin-claims"))
        );
        assertFalse(response.body().contains("badge"));
        assertTrue(trace.sql.isEmpty());
        assertEquals(before, rows());
        db.execute("ALTER TABLE growth_wallet RENAME TO unavailable_wallet");
        try {
            assertEquals(200, get("alice", "/capabilities").statusCode());
        } finally {
            db.execute("ALTER TABLE unavailable_wallet RENAME TO growth_wallet");
        }
    }

    /** 新账号返回真实零余额和空列表，两个查询均不偷偷创建钱包或奖励。 */
    @Test
    void missingWalletIsZeroAndEmptyWithoutAnyWrites() throws Exception {
        var before = rows();
        trace.monitor = true;
        var overview = get("alice", "/overview");
        var page = get("alice", "/wallet/transactions");
        trace.monitor = false;
        assertEquals(200, overview.statusCode());
        assertEquals(200, page.statusCode());
        assertNoStore(overview);
        assertNoStore(page);
        var body = json.readTree(overview.body());
        assertEquals(5, body.size());
        assertEquals("0", body.path("balance").asText());
        assertEquals("0", body.path("walletVersion").asText());
        assertEquals("0", body.path("unlockedAchievementCount").asText());
        assertFalse(body.path("walletInitialized").asBoolean());
        assertTrue(body.path("walletUpdatedAt").isNull());
        assertTrue(json.readTree(page.body()).path("items").isEmpty());
        assertFalse(json.readTree(page.body()).path("hasMore").asBoolean());
        assertTrue(json.readTree(page.body()).path("nextBeforeVersion").isNull());
        assertEquals(before, rows());
        assertPlainReads();
    }

    /** 已有零钱包与未创建钱包有区别，读取不改变其版本或更新时间。 */
    @Test
    void distinguishesInitializedZeroWalletWithoutMutatingIt() throws Exception {
        transaction().executeWithoutResult(status -> wallets.lock("alice"));
        var before = rows();
        var result = json.readTree(get("alice", "/overview").body());
        assertTrue(result.path("walletInitialized").asBoolean());
        assertTrue(result.path("walletUpdatedAt").asLong() > 0);
        assertEquals("0", result.path("walletVersion").asText());
        assertEquals(before, rows());
    }

    /** 总览只计本人实际解锁，停用规则不删除历史，也不自动刷新其他达标成就。 */
    @Test
    void overviewKeepsPermanentUnlocksAndSignedAccountIsolation() throws Exception {
        var progress = new AchievementProgress(
            10,
            1,
            System.currentTimeMillis(),
            System.currentTimeMillis()
        );
        unlocks.unlock("alice", "first_plan", 1, progress);
        unlocks.unlock("bob", "ten_plans", 1, progress);
        unlocks.unlock("bob", "first_diary", 1, progress);
        db.update("UPDATE growth_achievement_definition SET enabled=false WHERE code='first_plan'");
        var before = rows();
        trace.monitor = true;
        var alice = get("alice", "/overview?accountId=bob");
        var bob = get("bob", "/overview?accountId=alice");
        trace.monitor = false;
        assertEquals(200, alice.statusCode());
        assertEquals(200, bob.statusCode());
        var a = json.readTree(alice.body());
        var b = json.readTree(bob.body());
        assertEquals("1", a.path("balance").asText());
        assertEquals("1", a.path("walletVersion").asText());
        assertEquals("1", a.path("unlockedAchievementCount").asText());
        assertEquals("3", b.path("balance").asText());
        assertEquals("2", b.path("unlockedAchievementCount").asText());
        assertTrue(a.path("balance").isString());
        assertTrue(a.path("walletVersion").isString());
        assertTrue(a.path("unlockedAchievementCount").isString());
        assertEquals(before, rows());
        assertPlainReads();
    }

    /** 游标页按版本倒序，新增头部流水不会令后续旧页出现重复或漏掉原记录。 */
    @Test
    void paginatesWithoutDuplicatesWhenNewTransactionsArrive() throws Exception {
        for (int i = 0; i < 5; i++) post(
            "alice",
            i % 2 == 0 ? CoinSource.ACHIEVEMENT : CoinSource.POOL_CLAIM
        );
        var first = get("alice", "/wallet/transactions?pageSize=2");
        assertNoStore(first);
        var one = json.readTree(first.body());
        assertEquals(List.of("5", "4"), versions(one));
        assertTrue(one.path("hasMore").asBoolean());
        assertEquals("4", one.path("nextBeforeVersion").asText());
        post("alice", CoinSource.POOL_CLAIM);
        var two = json.readTree(
            get("alice", "/wallet/transactions?pageSize=2&beforeVersion=4").body()
        );
        assertEquals(List.of("3", "2"), versions(two));
        assertEquals("2", two.path("nextBeforeVersion").asText());
        var three = json.readTree(
            get("alice", "/wallet/transactions?pageSize=2&beforeVersion=2").body()
        );
        assertEquals(List.of("1"), versions(three));
        assertFalse(three.path("hasMore").asBoolean());
        assertTrue(three.path("nextBeforeVersion").isNull());
        assertEquals(
            List.of("6", "5"),
            versions(json.readTree(get("alice", "/wallet/transactions?pageSize=2").body()))
        );
    }

    /** 两种来源过滤沿用相同版本游标，返回历史余额并去掉账号及内部来源键。 */
    @Test
    void filtersSourcesAndPreservesPublicHistoricalSnapshot() throws Exception {
        for (int i = 0; i < 5; i++) post(
            "alice",
            i % 2 == 0 ? CoinSource.ACHIEVEMENT : CoinSource.POOL_CLAIM
        );
        var before = rows();
        trace.monitor = true;
        var first = get("alice", "/wallet/transactions?sourceType=ACHIEVEMENT&pageSize=2");
        var next = get(
            "alice",
            "/wallet/transactions?sourceType=ACHIEVEMENT&pageSize=2&beforeVersion=3"
        );
        var pool = get("alice", "/wallet/transactions?sourceType=POOL_CLAIM");
        trace.monitor = false;
        assertEquals(List.of("5", "3"), versions(json.readTree(first.body())));
        assertEquals(List.of("1"), versions(json.readTree(next.body())));
        assertEquals(List.of("4", "2"), versions(json.readTree(pool.body())));
        var old = json.readTree(next.body()).path("items").get(0);
        assertEquals(6, old.size());
        assertEquals("1", old.path("balanceAfter").asText());
        assertTrue(old.path("delta").isString());
        assertTrue(old.path("walletVersion").isString());
        assertFalse(first.body().contains("sourceReference"));
        assertFalse(first.body().contains("accountId"));
        assertFalse(first.body().contains("alice"));
        assertEquals(before, rows());
        assertPlainReads();
    }

    /** 默认 20、最大 100，并且严格使用第 101 条判断后续页。 */
    @Test
    void boundsPageSizesAndUsesOneRowLookahead() throws Exception {
        for (int i = 0; i < 105; i++) post("alice", CoinSource.POOL_CLAIM);
        var normal = json.readTree(get("alice", "/wallet/transactions").body());
        assertEquals(20, normal.path("items").size());
        assertTrue(normal.path("hasMore").asBoolean());
        assertEquals("86", normal.path("nextBeforeVersion").asText());
        var max = json.readTree(get("alice", "/wallet/transactions?pageSize=100").body());
        assertEquals(100, max.path("items").size());
        assertTrue(max.path("hasMore").asBoolean());
        assertEquals("6", max.path("nextBeforeVersion").asText());
        var last = json.readTree(
            get("alice", "/wallet/transactions?pageSize=100&beforeVersion=6").body()
        );
        assertEquals(5, last.path("items").size());
        assertFalse(last.path("hasMore").asBoolean());
    }

    /** 请求参数不接受负数、溢出、非整数或任意业务来源，失败不读本地表。 */
    @Test
    void rejectsInvalidQueryParametersBeforeSql() throws Exception {
        trace.monitor = true;
        for (String value : List.of("0", "-1", "101", "abc", "999999999999"))
            assertEquals(400, get("alice", "/wallet/transactions?pageSize=" + value).statusCode());
        for (String value : List.of(
            "0",
            "-1",
            "01",
            "+1",
            "1.5",
            "1e3",
            "9223372036854775808",
            "bad"
        ))
            assertEquals(
                400,
                get(
                    "alice",
                    "/wallet/transactions?beforeVersion=" +
                        URLEncoder.encode(value, StandardCharsets.UTF_8)
                ).statusCode()
            );
        for (String value : List.of("SHOP_PURCHASE", "BADGE_PURCHASE", "achievement", "bad", ""))
            assertEquals(
                400,
                get("alice", "/wallet/transactions?sourceType=" + value).statusCode()
            );
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 同版本游标不能越过签名账号，客户端 header/query 不能查询其他人的流水。 */
    @Test
    void filtersEveryPageBySignedAccount() throws Exception {
        post("alice", CoinSource.ACHIEVEMENT);
        post("alice", CoinSource.POOL_CLAIM);
        post("bob", CoinSource.POOL_CLAIM);
        var bob = get("bob", "/wallet/transactions?accountId=alice&beforeVersion=2");
        var result = json.readTree(bob.body());
        assertEquals(List.of("1"), versions(result));
        assertEquals("POOL_CLAIM", result.path("items").get(0).path("sourceType").asText());
        assertTrue(
            json
                .readTree(get("Bob", "/wallet/transactions?accountId=bob").body())
                .path("items")
                .isEmpty()
        );
        assertTrue(
            json
                .readTree(get("alice", "/wallet/transactions?beforeVersion=1").body())
                .path("items")
                .isEmpty()
        );
        assertEquals(
            List.of("2", "1"),
            versions(
                json.readTree(
                    get("alice", "/wallet/transactions?beforeVersion=9223372036854775807").body()
                )
            )
        );
    }

    /** 钱包或流水表真实不可用返回 503，不伪造零余额/空列表；能力声明仍无需业务表。 */
    @Test
    void failsExplicitlyWhenBusinessTablesAreUnavailable() throws Exception {
        for (String table : List.of(
            "growth_wallet",
            "growth_coin_transaction",
            "growth_user_achievement"
        )) {
            db.execute("ALTER TABLE " + table + " RENAME TO unavailable_read_table");
            try {
                var overview = get("alice", "/overview");
                assertEquals(503, overview.statusCode());
                assertFalse(overview.body().contains(table));
                assertFalse(overview.body().contains("SELECT"));
                if (!table.equals("growth_user_achievement")) assertEquals(
                    503,
                    get("alice", "/wallet/transactions").statusCode()
                );
                assertEquals(200, get("alice", "/capabilities").statusCode());
            } finally {
                db.execute("ALTER TABLE unavailable_read_table RENAME TO " + table);
            }
        }
    }

    /** 钱包与最新流水不符明确失败，GET 保留损坏现场而非自动清洗修账。 */
    @Test
    void refusesCorruptWalletAndLedgerWithoutRepair() throws Exception {
        post("alice", CoinSource.POOL_CLAIM);
        db.update("UPDATE growth_wallet SET balance=2 WHERE account_id='alice'");
        var corrupt = rows();
        assertEquals(503, get("alice", "/overview").statusCode());
        assertEquals(503, get("alice", "/wallet/transactions").statusCode());
        assertEquals(corrupt, rows());
        db.update("UPDATE growth_wallet SET balance=1 WHERE account_id='alice'");
        db.update(
            "UPDATE growth_coin_transaction SET source_reference='bad' WHERE account_id='alice'"
        );
        corrupt = rows();
        assertEquals(503, get("alice", "/overview").statusCode());
        assertEquals(503, get("alice", "/wallet/transactions").statusCode());
        assertEquals(corrupt, rows());
    }

    /** 三个入口拒绝已有事务，非法内部账号也不能越过查询边界。 */
    @Test
    void rejectsOuterTransactionsAndInvalidAccounts() {
        trace.monitor = true;
        assertThrows(IllegalTransactionStateException.class, () ->
            transaction().execute(status -> queries.capabilities("alice"))
        );
        assertThrows(IllegalTransactionStateException.class, () ->
            transaction().execute(status -> queries.overview("alice"))
        );
        assertThrows(IllegalTransactionStateException.class, () ->
            transaction().execute(status -> queries.transactions("alice", null, 20, null))
        );
        assertEquals(
            403,
            assertThrows(ApiException.class, () -> queries.overview("../bob")).status
        );
        assertEquals(
            403,
            assertThrows(ApiException.class, () -> queries.capabilities(null)).status
        );
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 使用实际钱包入账构造查询样本，不代表已触发发行、领取或解锁业务。 */
    private void post(String account, CoinSource source) {
        String reference =
            source == CoinSource.ACHIEVEMENT
                ? "achievement:test_" + UUID.randomUUID().toString().replace("-", "")
                : "coin-claim:" + UUID.randomUUID();
        transaction().executeWithoutResult(status ->
            wallets.post(new WalletPostingCommand(account, source, reference, 1))
        );
    }

    /** 样本写入使用明确 RC，公开查询仍由自己的只读 RR 代理执行。 */
    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    /** 使用合成签名账号发起完整 HTTP 请求。 */
    private HttpResponse<String> get(String account, String path) throws Exception {
        return send("Bearer " + tokens.issue(account, 1), path);
    }

    /** 伪造身份 header 无效，账号必须取签名令牌。 */
    private HttpResponse<String> send(String authorization, String path) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/growth" + path)
        )
            .timeout(Duration.ofSeconds(8))
            .header("X-Account-ID", "alice")
            .GET();
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 提取字符串版本，核对稳定排序和游标分页。 */
    private List<String> versions(JsonNode page) {
        return page
            .path("items")
            .valueStream()
            .map(item -> item.path("walletVersion").asText())
            .toList();
    }

    /** 完整行快照验证只读 GET 不产生隐式初始化、奖励或其他写入。 */
    private List<List<Map<String, Object>>> rows() {
        return List.of(
            "growth_wallet",
            "growth_coin_transaction",
            "growth_user_achievement",
            "growth_achievement_definition",
            "growth_coin_pool",
            "growth_coin_issue",
            "growth_coin_request"
        )
            .stream()
            .map(table -> db.queryForList("SELECT * FROM " + table + " ORDER BY 1,2"))
            .toList();
    }

    /** 实际 SQL 观察器同时核对只读 RR 事务与无写入，此处再确认没有行锁。 */
    private void assertPlainReads() {
        assertFalse(trace.sql.isEmpty());
        assertTrue(trace.sql.stream().allMatch(sql -> sql.stripLeading().startsWith("SELECT")));
        assertTrue(trace.sql.stream().noneMatch(sql -> sql.contains("FOR UPDATE")));
    }

    /** 个人响应禁止缓存，包括空钱包和分页尾页。 */
    private void assertNoStore(HttpResponse<String> response) {
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
    }

    /** 测试只装配已实现业务与共享鉴权，没有 Redis 或远程进度入口。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    @Import({
        AccountSecurityConfig.class,
        GrowthController.class,
        GrowthQueryService.class,
        GrowthReadService.class,
        WalletService.class,
        AchievementDefinitionService.class,
        AchievementUnlockService.class,
    })
    static class Fixture {

        /** 复用真实 SQL 观察器，为当前上下文创建独立实例。 */
        @Bean
        ReadTrace growthReadTrace() {
            return new ReadTrace();
        }
    }
}
