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
import cn.imlaomi.cloud.growth.controller.CoinRequestController;
import cn.imlaomi.cloud.growth.dao.CoinRequestDao;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.entity.CoinRequestEntity;
import cn.imlaomi.cloud.growth.entity.CoinRequestOperation;
import cn.imlaomi.cloud.growth.entity.CoinRequestState;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import cn.imlaomi.cloud.growth.service.CoinRequestQueryService;
import cn.imlaomi.cloud.growth.service.CoinRequestReadService;
import cn.imlaomi.cloud.growth.util.CoinClaimIdentity;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

/** 真实 HTTP/Mapper/事务，只替换用户服务；直接构造查询样本，不模拟已实现领取写入口。 */
@SpringBootTest(
    classes = CoinRequestHttpTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-request-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql",
    }
)
class CoinRequestHttpTest {

    private static final String REQUEST = "6a872274-79c0-4d06-81ae-87db7bfb039e";
    private static final long NOW = 1700000000000L;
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
    CoinRequestDao requests;

    @Autowired
    CoinTransactionDao coins;

    @Autowired
    WalletDao wallets;

    @Autowired
    CoinRequestQueryService queries;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ReadTrace trace;

    @MockitoBean
    UserClient users;

    /** 清空合成样本，远程账号验证必须发生在本地数据库事务之外。 */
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
        when(users.exists(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new AccountExistsResponse(true);
        });
    }

    /** 匿名、非法和过期令牌不进入业务查询，也不调用用户依赖。 */
    @Test
    void authenticatesBeforeReadingAnyRequest() throws Exception {
        trace.monitor = true;
        for (String authorization : new String[] {
            null,
            "Bearer invalid",
            "Bearer " + tokens.issue("alice", -1),
        })
            assertError(send(authorization, REQUEST), 401, "未登录或登录已过期");
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
        verifyNoInteractions(users);
    }

    /** 账号删除与用户服务不可用区分 401/503，不窥探请求结果。 */
    @Test
    void requiresExistingAccountAndAvailableIdentityService() throws Exception {
        trace.monitor = true;
        when(users.exists("alice")).thenReturn(new AccountExistsResponse(false));
        assertError(get("alice", REQUEST), 401, "未登录或登录已过期");
        when(users.exists("alice")).thenThrow(
            new IllegalStateException("private user service failure")
        );
        assertError(get("alice", REQUEST), 503, "账号服务暂时不可用");
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 非标准 UUID 在任何请求表读取前拒绝，不进行 trim、截断或大小写转换。 */
    @Test
    void validatesRequestIdBeforeSql() throws Exception {
        trace.monitor = true;
        for (String id : List.of("not-a-uuid", "1-1-1-1-1", REQUEST.toUpperCase(), REQUEST + "0"))
            assertError(get("alice", id), 400, "领取请求编号必须为标准小写 UUID");
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 未知请求仅查本账号请求表一次，不建钱包，不触发 Redis、池或远程统计。 */
    @Test
    void unknownIsReadOnlyAndHasNoResult() throws Exception {
        var before = rows();
        trace.monitor = true;
        var response = get("alice", REQUEST);
        trace.monitor = false;
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var body = json.readTree(response.body());
        assertEquals(4, body.size());
        assertEquals(REQUEST, body.path("requestId").asText());
        assertEquals("COIN_CLAIM", body.path("operation").asText());
        assertEquals("UNKNOWN", body.path("status").asText());
        assertTrue(body.path("result").isNull());
        assertEquals(1, trace.sql.size());
        assertEquals(before, rows());
    }

    /** 他人的同名请求与不存在完全相同，同 ID 在不同账号下仍可有不同结果。 */
    @Test
    void isolatesAccountsAndIgnoresSpoofedIdentity() throws Exception {
        success("alice", REQUEST);
        String bobUnknown = get("bob", REQUEST).body();
        assertEquals("UNKNOWN", json.readTree(bobUnknown).path("status").asText());
        assertEquals(bobUnknown, get("carol", REQUEST).body());
        soldOut("bob", REQUEST);
        assertEquals("SOLD_OUT", json.readTree(get("bob", REQUEST).body()).path("status").asText());
        assertEquals(
            "SUCCEEDED",
            json.readTree(get("alice", REQUEST).body()).path("status").asText()
        );
        assertEquals(
            "UNKNOWN",
            json.readTree(get("Alice", REQUEST).body()).path("status").asText()
        );
    }

    /** 真实来源映射返回成功历史快照，后续成就入账不会改变原领取结果。 */
    @Test
    void returnsHistoricalSuccessAndHidesInternalFields() throws Exception {
        String transactionId = success("alice", REQUEST);
        var first = get("alice", REQUEST);
        assertEquals(200, first.statusCode());
        assertEquals("no-store", first.headers().firstValue("Cache-Control").orElseThrow());
        var body = json.readTree(first.body());
        assertEquals("SUCCEEDED", body.path("status").asText());
        var result = body.path("result");
        assertEquals(5, result.size());
        assertEquals("1", result.path("amount").asText());
        assertTrue(result.path("amount").isString());
        assertTrue(result.path("balanceAfter").isString());
        assertTrue(result.path("walletVersion").isString());
        assertEquals(transactionId, result.path("transactionId").asText());
        assertEquals("1", result.path("balanceAfter").asText());
        assertEquals("1", result.path("walletVersion").asText());
        assertEquals(NOW + 1, result.path("completedAt").asLong());
        assertFalse(first.body().contains("alice"));
        assertFalse(first.body().contains("fingerprint"));
        assertFalse(first.body().contains("sourceReference"));
        assertFalse(first.body().contains("replayed"));

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertEquals(1, wallets.updateBalance("alice", 1, 3, NOW + 2));
            assertEquals(
                1,
                coins.insert(
                    new CoinTransactionEntity(
                        UUID.randomUUID().toString(),
                        "alice",
                        2,
                        CoinSource.ACHIEVEMENT,
                        "achievement:first_plan",
                        2,
                        3,
                        NOW + 2
                    )
                )
            );
        });
        assertEquals(first.body(), get("alice", REQUEST).body());
        assertEquals(3, wallets.find("alice").balance());
    }

    /** 无库存请求终态反复读取不被改成成功，不生成零金额流水或钱包快照。 */
    @Test
    void returnsStableSoldOutWithoutSuccessFields() throws Exception {
        soldOut("alice", REQUEST);
        var before = rows();
        var first = get("alice", REQUEST);
        var result = json.readTree(first.body()).path("result");
        assertEquals("SOLD_OUT", json.readTree(first.body()).path("status").asText());
        assertEquals("0", result.path("amount").asText());
        assertTrue(result.path("transactionId").isNull());
        assertTrue(result.path("balanceAfter").isNull());
        assertTrue(result.path("walletVersion").isNull());
        assertEquals(first.body(), get("alice", REQUEST).body());
        assertEquals(before, rows());
    }

    /** 重复查询在真实只读 RR 事务中仅执行普通 SELECT，任何写入或行锁都会使测试失败。 */
    @Test
    void usesNonlockingConsistentReadsWithoutChangingAnyData() throws Exception {
        success("alice", REQUEST);
        var before = rows();
        trace.monitor = true;
        assertEquals(200, get("alice", REQUEST).statusCode());
        assertEquals(200, get("alice", REQUEST).statusCode());
        trace.monitor = false;
        assertEquals(6, trace.sql.size());
        assertTrue(trace.sql.stream().allMatch(sql -> sql.stripLeading().startsWith("SELECT")));
        assertTrue(trace.sql.stream().noneMatch(sql -> sql.contains("FOR UPDATE")));
        assertTrue(
            trace.sql
                .stream()
                .noneMatch(
                    sql -> sql.contains("GROWTH_COIN_POOL") || sql.contains("GROWTH_COIN_ISSUE")
                )
        );
        assertEquals(before, rows());
    }

    /** 约束允许但跨表关系错误的历史不能冒充成功，查询也不自动修账。 */
    @Test
    void refusesMismatchedRequestLedgerAndWallet() throws Exception {
        success("alice", REQUEST);
        var original = rows();
        for (String sql : List.of(
            "UPDATE growth_coin_request SET balance_after=2",
            "UPDATE growth_coin_request SET wallet_version=2",
            "UPDATE growth_coin_request SET completed_at=" + (NOW + 2),
            "UPDATE growth_coin_transaction SET balance_after=2",
            "UPDATE growth_wallet SET balance=2",
            "UPDATE growth_wallet SET version=0"
        )) {
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                db.update(sql);
                assertEquals(
                    503,
                    assertThrows(ApiException.class, () ->
                        new CoinRequestReadService(requests, coins, wallets).read("alice", REQUEST)
                    ).status
                );
                status.setRollbackOnly();
            });
            assertEquals(original, rows());
        }
        db.update("UPDATE growth_coin_request SET balance_after=2");
        var corrupt = rows();
        assertError(get("alice", REQUEST), 503, "白白币领取记录不一致，请稍后重试");
        assertEquals(corrupt, rows());
    }

    /** 无库存终态若已有关联来源流水则为损坏，不可忽略流水或再发一次。 */
    @Test
    void refusesOrphanLedgerForSoldOut() throws Exception {
        soldOut("alice", REQUEST);
        wallets.updateBalance("alice", 0, 1, NOW + 1);
        coins.insert(
            new CoinTransactionEntity(
                UUID.randomUUID().toString(),
                "alice",
                1,
                CoinSource.POOL_CLAIM,
                CoinClaimIdentity.reference(REQUEST),
                1,
                1,
                NOW + 1
            )
        );
        var before = rows();
        assertError(get("alice", REQUEST), 503, "白白币领取记录不一致，请稍后重试");
        assertEquals(before, rows());
    }

    /** 不同协议占用同一请求编号明确冲突，不读取其他来源或覆盖原结果。 */
    @Test
    void reportsProtocolConflictWithoutOverwritingOriginal() throws Exception {
        soldOut("alice", REQUEST);
        db.update("UPDATE growth_coin_request SET fingerprint=?", "a".repeat(64));
        var before = rows();
        assertError(get("alice", REQUEST), 409, "该请求编号已用于不同的领取协议");
        assertEquals(before, rows());
    }

    /** 已写但未提交的记录查询为 UNKNOWN，提交后原 ID 查到成功，UNKNOWN 不能证明失败。 */
    @Test
    void unknownMayBecomeSuccessAfterAnInFlightTransactionCommits() throws Exception {
        var saved = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var future = worker.submit(() ->
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    success("alice", REQUEST);
                    saved.countDown();
                    try {
                        if (!commit.await(5, TimeUnit.SECONDS)) throw new IllegalStateException(
                            "test commit wait expired"
                        );
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                })
            );
            assertTrue(saved.await(5, TimeUnit.SECONDS));
            assertEquals(
                "UNKNOWN",
                json.readTree(get("alice", REQUEST).body()).path("status").asText()
            );
            commit.countDown();
            future.get(5, TimeUnit.SECONDS);
            assertEquals(
                "SUCCEEDED",
                json.readTree(get("alice", REQUEST).body()).path("status").asText()
            );
        } finally {
            commit.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    /** 真正的 SQL 读取失败返回 503，不能降级为 UNKNOWN 或泄露表名/SQL。 */
    @Test
    void databaseFailureIsNotUnknown() throws Exception {
        db.execute("ALTER TABLE growth_coin_request RENAME TO unavailable_request");
        try {
            var response = get("alice", REQUEST);
            assertEquals(503, response.statusCode());
            assertFalse(response.body().contains("UNKNOWN"));
            assertFalse(response.body().contains("growth_coin_request"));
            assertFalse(response.body().contains("SELECT"));
        } finally {
            db.execute("ALTER TABLE unavailable_request RENAME TO growth_coin_request");
        }
    }

    /** 拒绝继承外层事务或非法内部账号，校验失败不执行请求表 SQL。 */
    @Test
    void rejectsOuterTransactionsAndInvalidInternalAccounts() {
        trace.monitor = true;
        assertThrows(IllegalTransactionStateException.class, () ->
            new TransactionTemplate(transactions).execute(status -> queries.get("alice", REQUEST))
        );
        assertEquals(
            403,
            assertThrows(ApiException.class, () -> queries.get(null, REQUEST)).status
        );
        assertEquals(
            403,
            assertThrows(ApiException.class, () -> queries.get("../bob", REQUEST)).status
        );
        assertEquals(
            400,
            assertThrows(ApiException.class, () -> queries.get("alice", null)).status
        );
        trace.monitor = false;
        assertTrue(trace.sql.isEmpty());
    }

    /** 直接构造一致查询样本，不代表领取业务或池扣减已经完成。 */
    private String success(String account, String requestId) {
        String id = UUID.randomUUID().toString();
        wallets.insertMissing(account, NOW);
        assertEquals(1, wallets.updateBalance(account, 0, 1, NOW + 1));
        assertEquals(
            1,
            coins.insert(
                new CoinTransactionEntity(
                    id,
                    account,
                    1,
                    CoinSource.POOL_CLAIM,
                    CoinClaimIdentity.reference(requestId),
                    1,
                    1,
                    NOW + 1
                )
            )
        );
        assertEquals(
            1,
            requests.insert(
                new CoinRequestEntity(
                    account,
                    requestId,
                    CoinRequestOperation.COIN_CLAIM,
                    CoinClaimIdentity.fingerprint(),
                    CoinRequestState.SUCCEEDED,
                    id,
                    1,
                    1L,
                    1L,
                    NOW + 1
                )
            )
        );
        return id;
    }

    /** 构造无库存历史，不插入零金额流水。 */
    private void soldOut(String account, String requestId) {
        wallets.insertMissing(account, NOW);
        assertEquals(
            1,
            requests.insert(
                new CoinRequestEntity(
                    account,
                    requestId,
                    CoinRequestOperation.COIN_CLAIM,
                    CoinClaimIdentity.fingerprint(),
                    CoinRequestState.SOLD_OUT,
                    null,
                    0,
                    null,
                    null,
                    NOW + 1
                )
            )
        );
    }

    /** 使用合成签名令牌查询完整 HTTP 路径。 */
    private HttpResponse<String> get(String account, String requestId) throws Exception {
        return send("Bearer " + tokens.issue(account, 1), requestId);
    }

    /** 伪造账号和操作 query/header 不能改变登录身份或固定业务类型。 */
    private HttpResponse<String> send(String authorization, String requestId) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create(
                "http://127.0.0.1:" +
                    port +
                    "/api/growth/requests/" +
                    requestId +
                    "?accountId=alice&operation=BADGE_PURCHASE"
            )
        )
            .timeout(Duration.ofSeconds(8))
            .header("X-Account-ID", "alice")
            .GET();
        if (authorization != null) request.header("Authorization", authorization);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 对比完整请求、流水、钱包、池及发行表，证明 GET 无副作用。 */
    private List<List<Map<String, Object>>> rows() {
        return List.of(
            "growth_coin_request",
            "growth_coin_transaction",
            "growth_wallet",
            "growth_coin_pool",
            "growth_coin_issue"
        )
            .stream()
            .map(table -> db.queryForList("SELECT * FROM " + table + " ORDER BY 1"))
            .toList();
    }

    /** 核对公开错误协议，不用异常详情替代业务结果。 */
    private void assertError(HttpResponse<String> response, int code, String message) {
        assertEquals(code, response.statusCode());
        assertEquals("{\"error\":\"" + message + "\"}", response.body());
    }

    /** 最小上下文只装配共享鉴权、请求只读入口与真实 Mapper，不启动发行/Redis 任务。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    @Import({
        AccountSecurityConfig.class,
        CoinRequestController.class,
        CoinRequestQueryService.class,
        CoinRequestReadService.class,
    })
    static class Fixture {

        /** 复用池查询测试中的 SQL/只读 RR 观察器，每个上下文使用独立实例。 */
        @Bean
        ReadTrace requestReadTrace() {
            return new ReadTrace();
        }
    }
}
