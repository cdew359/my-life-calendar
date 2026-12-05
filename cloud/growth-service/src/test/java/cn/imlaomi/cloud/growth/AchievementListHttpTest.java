package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import cn.imlaomi.cloud.common.util.Tokens;
import cn.imlaomi.cloud.growth.client.CalendarProgressClient;
import cn.imlaomi.cloud.growth.client.DiaryProgressClient;
import cn.imlaomi.cloud.growth.client.UserClient;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import cn.imlaomi.cloud.growth.service.AchievementQueryService;
import cn.imlaomi.cloud.growth.service.AchievementUnlockService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 完整 HTTP、登录过滤器、真实业务和 H2；仅替换远程提供方，SQL 与事务均实际执行。 */
@SpringBootTest(
    classes = GrowthApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-list-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql",
        "GROWTH_BRIDGE_SECRET=test-only-list-bridge-key-at-least-32-characters",
    }
)
@Import(AchievementListHttpTest.TraceConfiguration.class)
class AchievementListHttpTest {

    private static final String SECRET = "test-only-list-bridge-key-at-least-32-characters";
    private final GrowthBridgeTokens bridge = new GrowthBridgeTokens(SECRET);
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .build();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private volatile long plans;
    private volatile long diaries;
    private volatile boolean calendarFailure;
    private volatile boolean diaryFailure;

    @LocalServerPort
    int port;

    @Autowired
    Tokens tokens;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate db;

    @Autowired
    AchievementDefinitionService definitions;

    @Autowired
    AchievementUnlockService unlocks;

    @Autowired
    AchievementQueryService queries;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ReadTrace trace;

    @MockitoBean
    UserClient users;

    @MockitoBean
    CalendarProgressClient calendars;

    @MockitoBean
    DiaryProgressClient diaryClient;

    /** 重置合成数据库及远程响应，远程统计仍真实验签并检查账号与事务边界。 */
    @BeforeEach
    void resetData() {
        trace.monitor = false;
        trace.sql.clear();
        calls.clear();
        plans = 10;
        diaries = 1;
        calendarFailure = false;
        diaryFailure = false;
        db.update("DELETE FROM growth_user_achievement");
        db.update("DELETE FROM growth_achievement_definition");
        db.update("DELETE FROM growth_coin_transaction");
        db.update("DELETE FROM growth_wallet");
        definitions.initializeDefaults();
        when(users.exists(anyString())).thenAnswer(invocation -> new AccountExistsResponse(true));
        when(calendars.retrieve(anyString(), anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            String account = bridge.verify(
                invocation.getArgument(0),
                GrowthBridgeTokens.CALENDAR_PROGRESS,
                invocation.getArgument(1)
            );
            calls.add("calendar:" + account);
            if (calendarFailure) throw new IllegalStateException("private calendar failure");
            return new CalendarProgressResponse(plans, System.currentTimeMillis());
        });
        when(diaryClient.retrieve(anyString(), anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            String account = bridge.verify(
                invocation.getArgument(0),
                GrowthBridgeTokens.DIARY_PROGRESS,
                invocation.getArgument(1)
            );
            calls.add("diary:" + account);
            if (diaryFailure) throw new IllegalStateException("private diary failure");
            return new DiaryProgressResponse(diaries, System.currentTimeMillis());
        });
    }

    /** 公共入口先验证登录，不允许匿名或无效令牌触发统计和数据库查询。 */
    @Test
    void requiresLoginBeforeReadingProgress() throws Exception {
        assertError(send(null), 401, "未登录或登录已过期");
        assertError(send("Bearer invalid"), 401, "未登录或登录已过期");
        assertTrue(calls.isEmpty());
        verifyNoInteractions(users, calendars, diaryClient);
        assertEmptyAwards();
    }

    /** 已达门槛也只展示进度，重复读取不建钱包、不发币、不写解锁。 */
    @Test
    void listsReachedRulesWithoutAwardingOrInitializingWallet() throws Exception {
        var before = awardRows();
        trace.monitor = true;
        var first = get("alice");
        trace.monitor = false;
        assertEquals(200, first.statusCode());
        assertEquals("no-store", first.headers().firstValue("Cache-Control").orElseThrow());
        JsonNode body = json.readTree(first.body());
        assertEquals(10, body.path("progress").path("completedPlanCount").asLong());
        assertEquals(1, body.path("progress").path("diaryEntryCount").asLong());
        assertTrue(body.path("progress").path("calendarObservedAt").asLong() > 0);
        assertEquals(
            List.of("first_diary", "first_plan", "ten_plans"),
            codes(body.path("definitions"))
        );
        assertTrue(body.path("unlocked").isEmpty());
        assertEquals(2, trace.sql.size());
        assertTrue(trace.sql.stream().noneMatch(sql -> sql.contains("FOR UPDATE")));
        assertEquals(200, get("alice").statusCode());
        assertEquals(before, awardRows());
        assertEquals(
            List.of("calendar:alice", "diary:alice", "calendar:alice", "diary:alice"),
            calls
        );
        assertFalse(first.body().contains("accountId"));
        assertFalse(first.body().contains("rewardReference"));
    }

    /** 停用和修改定义不隐藏本人历史，历史名称、等级和奖励仍取原快照。 */
    @Test
    void preservesHistoryWhenDefinitionsChangeOrBecomeDisabled() throws Exception {
        unlock("alice", "first_diary", 10, 1);
        unlock("alice", "first_plan", 10, 1);
        unlock("alice", "ten_plans", 10, 1);
        db.update(
            "UPDATE growth_achievement_definition SET name='新版行动',target_value=100,level='LARGE',version=2 WHERE code='first_plan'"
        );
        db.update(
            "UPDATE growth_achievement_definition SET enabled=FALSE,version=version+1 WHERE code IN ('first_diary','ten_plans')"
        );
        plans = 0;
        diaries = 0;
        var before = awardRows();
        var response = get("alice");
        assertEquals(200, response.statusCode());
        var body = json.readTree(response.body());
        assertEquals(List.of("first_plan"), codes(body.path("definitions")));
        var definition = body.path("definitions").get(0);
        assertEquals("新版行动", definition.path("name").asText());
        assertEquals(100, definition.path("targetValue").asLong());
        assertEquals(2, definition.path("rewardCoins").asLong());
        assertEquals(3, body.path("unlocked").size());
        var old = body.path("unlocked").get(1);
        assertEquals("first_plan", old.path("code").asText());
        assertEquals("初次行动", old.path("name").asText());
        assertEquals("SMALL", old.path("level").asText());
        assertEquals(1, old.path("definitionVersion").asLong());
        assertEquals(1, old.path("targetValue").asLong());
        assertEquals(10, old.path("metricValue").asLong());
        assertEquals(1, old.path("rewardCoins").asLong());
        assertFalse(response.body().contains("alice"));
        assertFalse(response.body().contains("achievement:"));
        assertEquals(before, awardRows());
        assertTrue(json.readTree(get("bob").body()).path("unlocked").isEmpty());
    }

    /** 同名大小写账号各取本人历史；伪造 query 和 Header 不能越权查询其他账号。 */
    @Test
    void isolatesAccountsAndCaseWithoutUsingUserSuppliedAccount() throws Exception {
        unlock("alice", "first_plan", 10, 1);
        unlock("Alice", "first_diary", 10, 1);
        unlock("bob", "ten_plans", 10, 1);
        var before = awardRows();
        assertEquals(
            List.of("first_plan"),
            codes(json.readTree(get("alice").body()).path("unlocked"))
        );
        assertEquals(
            List.of("first_diary"),
            codes(json.readTree(get("Alice").body()).path("unlocked"))
        );
        assertEquals(
            List.of("ten_plans"),
            codes(json.readTree(get("bob").body()).path("unlocked"))
        );
        assertEquals(
            List.of(
                "calendar:alice",
                "diary:alice",
                "calendar:Alice",
                "diary:Alice",
                "calendar:bob",
                "diary:bob"
            ),
            calls
        );
        verify(users).exists("alice");
        verify(users).exists("Alice");
        verify(users).exists("bob");
        assertEquals(before, awardRows());
    }

    /** 新增同类门槛和下次统计值立即可见，不使用上一请求的响应缓存。 */
    @Test
    void readsNewRulesAndFreshProgressOnNextRequest() throws Exception {
        assertEquals(3, json.readTree(get("alice").body()).path("definitions").size());
        db.update(
            "INSERT INTO growth_achievement_definition VALUES ('hundred_plans','百次行动','完成百个计划','PLAN_COMPLETED_COUNT',100,'LARGE',TRUE,1,1000,1000)"
        );
        plans = 100;
        var body = json.readTree(get("alice").body());
        assertEquals(4, body.path("definitions").size());
        assertEquals(100, body.path("progress").path("completedPlanCount").asLong());
        assertEquals("hundred_plans", body.path("definitions").get(2).path("code").asText());
        assertEmptyAwards();
    }

    /** 合法零统计是明确的零值；全部规则停用时返回空定义但仍保留历史。 */
    @Test
    void distinguishesRealZeroAndEmptyCatalogFromFailure() throws Exception {
        unlock("alice", "first_plan", 1, 0);
        db.update("UPDATE growth_achievement_definition SET enabled=FALSE,version=version+1");
        plans = 0;
        diaries = 0;
        var before = awardRows();
        var response = get("alice");
        assertEquals(200, response.statusCode());
        var body = json.readTree(response.body());
        assertEquals(0, body.path("progress").path("completedPlanCount").asLong());
        assertEquals(0, body.path("progress").path("diaryEntryCount").asLong());
        assertTrue(body.path("definitions").isEmpty());
        assertEquals(List.of("first_plan"), codes(body.path("unlocked")));
        assertEquals(before, awardRows());
    }

    /** 任一远程统计失败都不返回半份列表、默认零或旧响应，也不产生奖励。 */
    @Test
    void failsClearlyWhenEitherProgressProviderFails() throws Exception {
        calendarFailure = true;
        assertError(get("alice"), 503, "成长进度暂不可用，请稍后重试");
        assertEquals(List.of("calendar:alice"), calls);
        calendarFailure = false;
        diaryFailure = true;
        assertError(get("alice"), 503, "成长进度暂不可用，请稍后重试");
        assertEquals(List.of("calendar:alice", "calendar:alice", "diary:alice"), calls);
        assertEmptyAwards();
    }

    /** 配置或历史快照损坏时整次失败，不静默忽略记录或覆盖历史。 */
    @Test
    void refusesInvalidConfigurationAndHistoryWithoutRepairing() throws Exception {
        db.update("UPDATE growth_achievement_definition SET name='' WHERE code='first_plan'");
        assertError(get("alice"), 503, "服务暂时不可用，请保留本地数据后重试");
        assertEmptyAwards();
        db.update(
            "UPDATE growth_achievement_definition SET name='初次行动' WHERE code='first_plan'"
        );
        unlock("alice", "first_plan", 1, 0);
        db.update(
            "UPDATE growth_user_achievement SET reward_reference='invalid' WHERE account_id='alice'"
        );
        var before = awardRows();
        assertError(get("alice"), 503, "服务暂时不可用，请保留本地数据后重试");
        assertEquals(before, awardRows());
    }

    /** 真实成就表不可查询时返回稳定 503，不泄露 SQL；恢复表后可再次正常读取。 */
    @Test
    void reportsRealDatabaseFailureAndRecoversWithoutWrites() throws Exception {
        var before = awardRows();
        db.execute(
            "ALTER TABLE growth_user_achievement RENAME TO list_test_achievement_unavailable"
        );
        try {
            assertError(get("alice"), 503, "服务暂时不可用，请保留本地数据后重试");
        } finally {
            db.execute(
                "ALTER TABLE list_test_achievement_unavailable RENAME TO growth_user_achievement"
            );
        }
        assertEquals(200, get("alice").statusCode());
        assertEquals(before, awardRows());
    }

    /** 内部查询代理拒绝已有事务与非法账号，保证远程调用之前已经失败。 */
    @Test
    void refusesOuterTransactionAndInvalidAccountBeforeNetwork() {
        var transaction = new TransactionTemplate(transactions);
        assertThrows(IllegalTransactionStateException.class, () ->
            transaction.execute(status -> queries.list("alice"))
        );
        assertThrows(cn.imlaomi.cloud.common.exception.ApiException.class, () ->
            queries.list("../bob")
        );
        assertTrue(calls.isEmpty());
        assertEmptyAwards();
    }

    /** 使用真实同库事务准备历史奖励，GET 读取不模拟 DAO 或钱包。 */
    private void unlock(String account, String code, long planCount, long diaryCount) {
        long now = System.currentTimeMillis();
        unlocks.unlock(account, code, 1, new AchievementProgress(planCount, diaryCount, now, now));
    }

    /** 将合成账号签成登录令牌并访问公共查询接口。 */
    private HttpResponse<String> get(String account) throws Exception {
        return send("Bearer " + tokens.issue(account, 1));
    }

    /** 真实 HTTP 请求同时伪造账号字段，验证入口只使用登录请求属性。 */
    private HttpResponse<String> send(String authorization) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create(
                "http://127.0.0.1:" +
                    port +
                    "/api/growth/achievements?accountId=bob&completedPlanCount=999&rewardCoins=100"
            )
        )
            .timeout(Duration.ofSeconds(8))
            .header("X-Account-ID", "bob")
            .GET();
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 读取完整三张奖励表用于前后比较，包含余额、版本和原始流水。 */
    private List<List<Map<String, Object>>> awardRows() {
        return List.of(
            db.queryForList("SELECT * FROM growth_wallet ORDER BY account_id"),
            db.queryForList(
                "SELECT * FROM growth_coin_transaction ORDER BY account_id,wallet_version"
            ),
            db.queryForList(
                "SELECT * FROM growth_user_achievement ORDER BY account_id,achievement_code"
            )
        );
    }

    /** 证明读取没有初始化钱包或生成任何奖励记录。 */
    private void assertEmptyAwards() {
        assertTrue(awardRows().stream().allMatch(List::isEmpty));
    }

    /** 从展示数组提取成就编码，核对稳定排序及账号隔离。 */
    private List<String> codes(JsonNode array) {
        return array
            .valueStream()
            .map(item -> item.path("code").asText())
            .toList();
    }

    /** 核对稳定错误内容，拒绝把内部异常和 SQL 写入公共响应。 */
    private void assertError(HttpResponse<String> response, int status, String error) {
        assertEquals(status, response.statusCode());
        assertEquals("{\"error\":\"" + error + "\"}", response.body());
    }

    /** 仅本测试装配真实 SQL 观察器，不更改 Mapper 和数据库返回结果。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class TraceConfiguration {

        /** 注册 MyBatis 插件，核对实际执行时的 SQL 与只读事务。 */
        @Bean
        ReadTrace readTrace() {
            return new ReadTrace();
        }
    }

    /** 观察一次 HTTP 查询中真实 SQL 的读写、隔离和事务属性。 */
    @Intercepts({
        @Signature(
            type = Executor.class,
            method = "query",
            args = { MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class }
        ),
        @Signature(
            type = Executor.class,
            method = "update",
            args = { MappedStatement.class, Object.class }
        ),
    })
    static class ReadTrace implements Interceptor {

        volatile boolean monitor;
        final List<String> sql = new CopyOnWriteArrayList<>();

        /** 观察不替换结果，禁止查询入口执行写 SQL 或脱离只读 RR 事务。 */
        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            if (monitor) {
                assertEquals("query", invocation.getMethod().getName());
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                assertEquals(
                    Connection.TRANSACTION_REPEATABLE_READ,
                    ((Executor) invocation.getTarget())
                        .getTransaction()
                        .getConnection()
                        .getTransactionIsolation()
                );
                var statement = (MappedStatement) invocation.getArgs()[0];
                sql.add(
                    statement
                        .getBoundSql(invocation.getArgs()[1])
                        .getSql()
                        .toUpperCase(java.util.Locale.ROOT)
                );
            }
            return invocation.proceed();
        }
    }
}
