package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.Tokens;
import cn.imlaomi.cloud.growth.client.UserClient;
import cn.imlaomi.cloud.growth.config.AccountSecurityConfig;
import cn.imlaomi.cloud.growth.controller.CoinPoolController;
import cn.imlaomi.cloud.growth.dao.CoinIssueDao;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.entity.CoinIssueEntity;
import cn.imlaomi.cloud.growth.service.CoinPoolQueryService;
import cn.imlaomi.cloud.growth.service.CoinPoolReadService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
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
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** 真实 HTTP、登录过滤器、Mapper 和事务；只替换远程账号存在性查询。 */
@SpringBootTest(
    classes = CoinPoolHttpTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-pool-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql",
    }
)
class CoinPoolHttpTest {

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
    CoinIssueDao issues;

    @Autowired
    CoinPoolQueryService queries;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ReadTrace trace;

    @MockitoBean
    UserClient users;

    /** 清理虚构数据，使用真实数据库时间构造明确尚未补齐的历史库存。 */
    @BeforeEach
    void reset() {
        trace.monitor = false;
        trace.sql.clear();
        for (String table : List.of(
            "growth_coin_request",
            "growth_coin_issue",
            "growth_coin_pool",
            "growth_coin_transaction",
            "growth_wallet"
        ))
            db.update("DELETE FROM " + table);
        var observed = pools.currentTime();
        long now = observed.toEpochMilli();
        var start = observed.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().minusDays(3);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertEquals(1, pools.insertInitial(start, now - 1000));
            assertEquals(1, issues.insert(new CoinIssueEntity("daily", start, 1, now - 500)));
            assertEquals(
                1,
                issues.insert(new CoinIssueEntity("daily", start.plusDays(1), 1, now - 500))
            );
            assertEquals(1, pools.recordIssues(0, start.plusDays(1), 2, now - 500));
        });
        when(users.exists(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new AccountExistsResponse(true);
        });
    }

    /** 匿名、无效或过期登录先拒绝，不触发池查询和用户依赖。 */
    @Test
    void requiresLoginBeforeReadingPool() throws Exception {
        trace.monitor = true;
        assertError(send(null), 401, "未登录或登录已过期");
        assertError(send("Bearer invalid"), 401, "未登录或登录已过期");
        assertError(send("Bearer " + tokens.issue("alice", -1)), 401, "未登录或登录已过期");
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
        verifyNoInteractions(users);
    }

    /** 账号已删除与用户服务故障明确区分，均不进入本地池查询。 */
    @Test
    void distinguishesMissingAccountFromUserServiceFailure() throws Exception {
        trace.monitor = true;
        when(users.exists("alice")).thenReturn(new AccountExistsResponse(false));
        assertError(get("alice"), 401, "未登录或登录已过期");
        when(users.exists("alice")).thenThrow(new IllegalStateException("private user failure"));
        assertError(get("alice"), 503, "账号服务暂时不可用");
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 输出固定公开字段、字符串计数和数据库时间，伪造 query 不改变全服池或登录身份。 */
    @Test
    void exposesSharedPoolWithPrecisePublicProtocol() throws Exception {
        var response = get("alice");
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var body = json.readTree(response.body());
        assertEquals(7, body.size());
        assertTrue(body.path("available").isString());
        assertEquals("2", body.path("available").asText());
        assertEquals("2", body.path("totalIssued").asText());
        assertEquals("0", body.path("totalClaimed").asText());
        assertEquals(pools.find().issuedThrough().toString(), body.path("issuedThrough").asText());
        assertFalse(body.path("issuanceCaughtUp").asBoolean());
        long observed = body.path("observedAt").asLong();
        assertTrue(Math.abs(pools.currentTime().toEpochMilli() - observed) < 5000);
        var next = Instant.ofEpochMilli(body.path("nextReleaseAt").asLong()).atZone(
            ZoneId.of("Asia/Shanghai")
        );
        assertEquals(LocalTime.of(7, 0), next.toLocalTime());
        assertTrue(next.toInstant().toEpochMilli() > observed);
        assertFalse(body.has("accountId"));
        assertFalse(body.has("version"));
        var other = json.readTree(get("bob").body());
        assertEquals(body.path("available"), other.path("available"));
        assertEquals(body.path("issuedThrough"), other.path("issuedThrough"));
        verify(users).exists("alice");
        verify(users).exists("bob");
        verifyNoMoreInteractions(users);
    }

    /** 尚未首发时保留 null 日期，GET 不偷偷执行首次发行。 */
    @Test
    void showsUnissuedPoolWithoutInitializingOrIssuing() throws Exception {
        db.update("DELETE FROM growth_coin_issue");
        db.update("DELETE FROM growth_coin_pool");
        LocalDate today = pools.currentTime().atZone(ZoneId.of("Asia/Shanghai")).toLocalDate();
        pools.insertInitial(today.plusDays(1), pools.currentTime().toEpochMilli());
        var before = rows();
        var body = json.readTree(get("alice").body());
        assertTrue(body.path("issuedThrough").isNull());
        assertTrue(body.path("issuanceCaughtUp").asBoolean());
        assertEquals("0", body.path("available").asText());
        assertEquals(before, rows());
    }

    /** 重复读取只执行无行锁 SELECT，真实只读 RR 事务内没有任何业务写入。 */
    @Test
    void neverWritesOrLocksInventoryDuringRepeatedGets() throws Exception {
        var before = rows();
        trace.monitor = true;
        assertEquals(200, get("alice").statusCode());
        assertEquals(200, get("alice").statusCode());
        trace.monitor = false;
        assertEquals(4, trace.sql.size());
        assertTrue(trace.sql.stream().allMatch(sql -> sql.stripLeading().startsWith("SELECT")));
        assertTrue(trace.sql.stream().noneMatch(sql -> sql.contains("FOR UPDATE")));
        assertEquals(before, rows());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_wallet", Integer.class));
    }

    /** 池缺失明确不可用，不自动重建一个可能重复发行的新池。 */
    @Test
    void failsClosedWhenPoolIsMissing() throws Exception {
        db.update("DELETE FROM growth_coin_issue");
        db.update("DELETE FROM growth_coin_pool");
        var before = rows();
        assertError(get("alice"), 503, "白白币发行池暂不可用，请稍后重试");
        assertEquals(before, rows());
    }

    /** 真实表不可用时返回 503，响应不泄露表名或 SQL，不伪造零库存。 */
    @Test
    void reportsDatabaseFailureWithoutLeakingSql() throws Exception {
        db.execute("ALTER TABLE growth_coin_pool RENAME TO unavailable_pool");
        try {
            var response = get("alice");
            assertEquals(503, response.statusCode());
            assertFalse(response.body().contains("SELECT"));
            assertFalse(response.body().contains("growth_coin_pool"));
            assertFalse(response.body().contains("available"));
        } finally {
            db.execute("ALTER TABLE unavailable_pool RENAME TO growth_coin_pool");
        }
    }

    /** 已有事务或非法内部账号不能进入查询，防止继承可写事务与绕过身份上下文。 */
    @Test
    void rejectsOuterTransactionsAndInvalidAccountsBeforeSql() {
        trace.monitor = true;
        assertThrows(IllegalTransactionStateException.class, () ->
            new TransactionTemplate(transactions).execute(status -> queries.get("alice"))
        );
        assertEquals(403, assertThrows(ApiException.class, () -> queries.get("../bob")).status);
        assertEquals(403, assertThrows(ApiException.class, () -> queries.get(null)).status);
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 使用合成签名登录令牌调用真实 HTTP 入口。 */
    private HttpResponse<String> get(String account) throws Exception {
        return send("Bearer " + tokens.issue(account, 1));
    }

    /** 附加伪造参数，验证服务器仍只使用登录身份和固定的 daily 池。 */
    private HttpResponse<String> send(String authorization) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create(
                "http://127.0.0.1:" + port + "/api/growth/coin-pool?accountId=mallory&poolId=other"
            )
        )
            .timeout(Duration.ofSeconds(8))
            .header("X-Account-ID", "mallory")
            .GET();
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 对比所有池、发行、请求、钱包和流水，验证查询前后数据原样保留。 */
    private List<List<Map<String, Object>>> rows() {
        return List.of(
            "growth_coin_pool",
            "growth_coin_issue",
            "growth_coin_request",
            "growth_wallet",
            "growth_coin_transaction"
        )
            .stream()
            .map(table -> db.queryForList("SELECT * FROM " + table))
            .toList();
    }

    /** 核对固定业务错误协议。 */
    private void assertError(HttpResponse<String> response, int status, String message) {
        assertEquals(status, response.statusCode());
        assertEquals("{\"error\":\"" + message + "\"}", response.body());
    }

    /** 最小应用仅装配本接口、共享鉴权、真实 Mapper 和 SQL 观察器，不连接 Redis 或统计服务。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    @Import({
        AccountSecurityConfig.class,
        CoinPoolController.class,
        CoinPoolQueryService.class,
        CoinPoolReadService.class,
    })
    static class Fixture {

        /** 注册实际 SQL 及事务属性观察器，不替换查询结果。 */
        @Bean
        ReadTrace poolReadTrace() {
            return new ReadTrace();
        }
    }

    /** 在真实 Mapper 执行时拦截任何写 SQL，并检查只读事务及实际隔离级别。 */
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

        /** 只观察不改结果，GET 期间只接受处于短只读 RR 事务的查询。 */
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
                    statement.getBoundSql(invocation.getArgs()[1]).getSql().toUpperCase(Locale.ROOT)
                );
            }
            return invocation.proceed();
        }
    }
}
