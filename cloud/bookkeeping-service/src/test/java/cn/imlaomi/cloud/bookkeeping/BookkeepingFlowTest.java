package cn.imlaomi.cloud.bookkeeping;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.bookkeeping.client.UserClient;
import cn.imlaomi.cloud.bookkeeping.dto.BookkeepingDtos.*;
import cn.imlaomi.cloud.bookkeeping.service.*;
import cn.imlaomi.cloud.bookkeeping.util.*;
import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.Tokens;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spring.config.location=classpath:/bookkeeping-test.yml"
)
class BookkeepingFlowTest {

    @Autowired
    BookkeepingService service;

    @Autowired
    BookkeepingStatisticsService statistics;

    @Autowired
    JdbcTemplate db;

    @Autowired
    Tokens tokens;

    @MockitoBean
    UserClient accounts;

    @LocalServerPort
    int port;

    @Autowired
    tools.jackson.databind.ObjectMapper json;

    /** 以虚构账号令牌调用真实 Controller，不记录令牌或正文。 */
    private HttpResponse<String> http(String path, String method, String body) throws Exception {
        var request = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/api/bookkeeping" + path)
        )
            .header("Authorization", "Bearer " + tokens.issue("alice", 1))
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body)
            )
            .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 真实 HTTP 链路拒绝客户端归属、数字金额和小数版本，成功入账后可列表、统计及删除。 */
    @Test
    void httpContractRejectsCoercionAndOwnership() throws Exception {
        var request = request("alice", "EXPENSE", "0.20", "2026-11-29");
        String body = json.writeValueAsString(request);
        assertThat(
            http(
                "/transactions",
                "POST",
                body.substring(0, body.length() - 1) + ",\"ownerId\":\"bob\"}"
            ).statusCode()
        ).isEqualTo(400);
        assertThat(
            http("/transactions", "POST", body.replace("\"0.20\"", "1e2")).statusCode()
        ).isEqualTo(400);
        var saved = http("/transactions", "POST", body);
        assertThat(saved.statusCode()).isEqualTo(200);
        String id = json.readTree(saved.body()).get("id").asText();
        String update = json.writeValueAsString(
            new UpdateRequest("EXPENSE", "0.30", request.categoryId(), "2026-11-29", "", 1L)
        );
        assertThat(
            http(
                "/transactions/" + id,
                "PUT",
                update.replace("\"expectedVersion\":1", "\"expectedVersion\":1.5")
            ).statusCode()
        ).isEqualTo(400);
        assertThat(
            json
                .readTree(http("/transactions?month=2026-11", "GET", null).body())
                .get("total")
                .asLong()
        ).isEqualTo(1);
        assertThat(
            json
                .readTree(http("/statistics/monthly?month=2026-11", "GET", null).body())
                .get("expense")
                .asText()
        ).isEqualTo("0.20");
        assertThat(
            http("/transactions/" + id, "DELETE", "{\"expectedVersion\":1}").statusCode()
        ).isEqualTo(200);
        assertThat(
            json
                .readTree(http("/statistics/monthly?month=2026-11", "GET", null).body())
                .get("expense")
                .asText()
        ).isEqualTo("0.00");
    }

    /** 日汇总不创建账本，并按归属、日期和删除状态精确计算。 */
    @Test
    void dailyTotalsRespectDateOwnerDeletionAndNoInitialization() throws Exception {
        assertThat(statistics.daily("new-account", "2026-11-29").expense()).isEqualTo("0.00");
        assertThat(http("/statistics/daily?date=2026-11-29", "GET", null).statusCode()).isEqualTo(
            200
        );
        assertThat(db.queryForObject("SELECT COUNT(*) FROM book_ledger", Integer.class)).isZero();
        service.create("alice", request("alice", "EXPENSE", "0.10", "2026-11-29"));
        var second = service.create("alice", request("alice", "EXPENSE", "0.20", "2026-11-29"));
        service.create("alice", request("alice", "INCOME", "100.00", "2026-11-29"));
        service.create("alice", request("alice", "EXPENSE", "5.00", "2026-11-30"));
        service.create("bob", request("bob", "EXPENSE", "999.00", "2026-11-29"));
        var daily = statistics.daily("alice", "2026-11-29");
        assertThat(daily.income()).isEqualTo("100.00");
        assertThat(daily.expense()).isEqualTo("0.30");
        assertThat(daily.expenseCount()).isEqualTo(2);
        assertThat(
            json
                .readTree(http("/statistics/daily?date=2026-11-29", "GET", null).body())
                .get("expense")
                .asText()
        ).isEqualTo("0.30");
        service.delete("alice", second.id(), new DeleteRequest(1L));
        assertThat(statistics.daily("alice", "2026-11-29").expense()).isEqualTo("0.10");
        assertThat(statistics.daily("alice", "9999-12-31").expense()).isEqualTo("0.00");
        assertThat(http("/statistics/daily?date=2026-02-30", "GET", null).statusCode()).isEqualTo(
            400
        );
    }

    /** 清除虚构账本并恢复账号服务桩，不接触个人资料或外部数据库。 */
    @BeforeEach
    void reset() {
        db.update("DELETE FROM book_transaction");
        db.update("DELETE FROM book_category");
        db.update("DELETE FROM book_ledger");
        when(accounts.exists("alice")).thenReturn(new AccountExistsResponse(true));
    }

    /** 从当前虚构账本选择指定类型分类。 */
    private String category(String account, String type) {
        return service
            .initialize(account)
            .categories()
            .stream()
            .filter(c -> c.type().equals(type))
            .findFirst()
            .orElseThrow()
            .id();
    }

    /** 为同一笔录入固定请求身份。 */
    private CreateRequest request(String account, String type, String amount, String date) {
        return new CreateRequest(
            UUID.randomUUID().toString(),
            type,
            amount,
            category(account, type),
            date,
            " 测试 "
        );
    }

    /** 金额严格精确，不接受零、负数、科学计数、隐式舍入。 */
    @Test
    void exactAmountsAndValidation() {
        assertThat(BookkeepingAmounts.cents("0.10") + BookkeepingAmounts.cents("0.20")).isEqualTo(
            30
        );
        assertThat(BookkeepingAmounts.yuan(30)).isEqualTo("0.30");
        assertThat(BookkeepingAmounts.cents("99999999.99")).isEqualTo(9999999999L);
        for (String amount : List.of("0", "-1", "1e2", "1.001", "100000000", "NaN", " 1", "01.2"))
            assertThatThrownBy(() -> BookkeepingAmounts.cents(amount)).isInstanceOf(
                ApiException.class
            );
        assertThatThrownBy(() -> BookkeepingRules.date("2025-02-29")).isInstanceOf(
            ApiException.class
        );
        assertThat(BookkeepingRules.date("2028-02-29")).hasToString("2028-02-29");
    }

    /** 原始请求重放返回编辑后状态，改变输入或重放删除记录均冲突。 */
    @Test
    void retriesEditsAndDeletionKeepIdentity() {
        var request = request("alice", "EXPENSE", "20.10", "2026-11-28");
        var row = service.create("alice", request);
        assertThat(service.create("alice", request).id()).isEqualTo(row.id());
        var changed = service.update(
            "alice",
            row.id(),
            new UpdateRequest("EXPENSE", "21.20", request.categoryId(), "2026-12-01", "changed", 1L)
        );
        assertThat(changed.version()).isEqualTo(2);
        assertThat(service.create("alice", request).amount()).isEqualTo("21.20");
        assertThatThrownBy(() ->
            service.create(
                "alice",
                new CreateRequest(
                    request.clientRequestId(),
                    "EXPENSE",
                    "22.00",
                    request.categoryId(),
                    "2026-11-28",
                    "测试"
                )
            )
        ).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(409));
        assertThatThrownBy(() ->
            service.update(
                "alice",
                row.id(),
                new UpdateRequest("EXPENSE", "10", request.categoryId(), "2026-11-28", "old", 1L)
            )
        ).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(409));
        assertThat(service.delete("alice", row.id(), new DeleteRequest(2L)).version()).isEqualTo(3);
        assertThat(service.delete("alice", row.id(), new DeleteRequest(2L)).version()).isEqualTo(3);
        assertThatThrownBy(() -> service.create("alice", request)).isInstanceOf(ApiException.class);
        assertThat(statistics.monthly("alice", "2026-12").expense()).isEqualTo("0.00");
    }

    /** 对其他用户的记录和分类统一隐藏，不能跨类型或跨账本入账。 */
    @Test
    void isolatesAccountsAndCategories() {
        var req = request("alice", "EXPENSE", "5", "2026-11-29");
        var row = service.create("alice", req);
        String bob = category("bob", "EXPENSE");
        assertThat(service.list("bob", "2026-11", null, null, 1, 20).total()).isZero();
        assertThatThrownBy(() ->
            service.delete("bob", row.id(), new DeleteRequest(1L))
        ).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(404));
        assertThatThrownBy(() ->
            service.update(
                "bob",
                row.id(),
                new UpdateRequest("EXPENSE", "2", bob, "2026-11-29", "", 1L)
            )
        ).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.create("bob", req)).isInstanceOfSatisfying(
            ApiException.class,
            e -> assertThat(e.status).isEqualTo(404)
        );
        assertThatThrownBy(() ->
            service.create(
                "alice",
                new CreateRequest(
                    UUID.randomUUID().toString(),
                    "INCOME",
                    "1",
                    req.categoryId(),
                    "2026-11-29",
                    ""
                )
            )
        ).isInstanceOf(ApiException.class);
    }

    /** 汇总使用全量流水，跨月修改、删除、闰日与跨年均按业务日期计算。 */
    @Test
    void aggregatesAllPagesAndRecalculatesMonths() {
        service.create("alice", request("alice", "INCOME", "100", "2026-11-01"));
        var req = request("alice", "EXPENSE", "20.10", "2026-11-28");
        var first = service.create("alice", req);
        service.create("alice", request("alice", "EXPENSE", "0.20", "2026-11-29"));
        service.create("bob", request("bob", "EXPENSE", "999", "2026-11-01"));
        var month = statistics.monthly("alice", "2026-11");
        assertThat(List.of(month.income(), month.expense(), month.net())).containsExactly(
            "100.00",
            "20.30",
            "79.70"
        );
        assertThat(service.list("alice", "2026-11", "EXPENSE", null, 1, 1).total()).isEqualTo(2);
        assertThat(month.expenseByCategory().get(0).amount()).isEqualTo("20.30");
        service.update(
            "alice",
            first.id(),
            new UpdateRequest("EXPENSE", "20.10", req.categoryId(), "2026-12-31", "", 1L)
        );
        assertThat(statistics.monthly("alice", "2026-11").expense()).isEqualTo("0.20");
        assertThat(statistics.monthly("alice", "2026-12").net()).isEqualTo("-20.10");
        service.create("alice", request("alice", "INCOME", "1", "2027-01-01"));
        assertThat(statistics.monthly("alice", "2027-01").income()).isEqualTo("1.00");
        service.create("alice", request("alice", "EXPENSE", "1", "2028-02-29"));
        assertThat(statistics.monthly("alice", "2028-02").expense()).isEqualTo("1.00");
        assertThat(statistics.monthly("alice", "2026-10").expenseByCategory()).isEmpty();
    }

    /** 并发首次初始化只生成一个账本和一套分类。 */
    @Test
    void concurrentInitialization() throws Exception {
        var pool = Executors.newFixedThreadPool(6);
        try {
            var jobs = new ArrayList<Future<String>>();
            for (int i = 0; i < 6; i++) jobs.add(
                pool.submit(() -> service.initialize("new-user").ledger().id())
            );
            var ids = new HashSet<String>();
            for (var job : jobs) ids.add(job.get(15, TimeUnit.SECONDS));
            assertThat(ids).hasSize(1);
            assertThat(
                db.queryForObject("SELECT COUNT(*) FROM book_category", Integer.class)
            ).isEqualTo(11);
        } finally {
            pool.shutdownNow();
        }
    }

    /** 并发重试同一请求只保留一笔；并发旧版本修改只允许一方成功。 */
    @Test
    void concurrentCreateAndUpdate() throws Exception {
        var req = request("alice", "EXPENSE", "1", "2026-11-29");
        var pool = Executors.newFixedThreadPool(6);
        try {
            var jobs = new ArrayList<Future<TransactionResponse>>();
            for (int i = 0; i < 6; i++) jobs.add(pool.submit(() -> service.create("alice", req)));
            var ids = new HashSet<String>();
            for (var job : jobs) ids.add(job.get(15, TimeUnit.SECONDS).id());
            assertThat(ids).hasSize(1);
            assertThat(
                db.queryForObject("SELECT COUNT(*) FROM book_transaction", Integer.class)
            ).isEqualTo(1);
            String id = ids.iterator().next();
            var edits = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 2; i++) edits.add(
                pool.submit(() -> {
                    try {
                        service.update(
                            "alice",
                            id,
                            new UpdateRequest(
                                "EXPENSE",
                                "2",
                                req.categoryId(),
                                "2026-11-29",
                                "",
                                1L
                            )
                        );
                        return 200;
                    } catch (ApiException conflict) {
                        return conflict.status;
                    }
                })
            );
            var statuses = new ArrayList<Integer>();
            for (var job : edits) statuses.add(job.get(15, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
    }

    /** 分类初始化失败时账本与已写分类必须一起回滚。 */
    @Test
    void initializationRollsBackOnSeedFailure() {
        db.execute(
            "ALTER TABLE book_category ADD CONSTRAINT test_seed_failure CHECK (code <> 'INCOME_1')"
        );
        try {
            assertThatThrownBy(() -> service.initialize("rollback-user")).isInstanceOf(
                RuntimeException.class
            );
            assertThat(
                db.queryForObject("SELECT COUNT(*) FROM book_ledger", Integer.class)
            ).isZero();
            assertThat(
                db.queryForObject("SELECT COUNT(*) FROM book_category", Integer.class)
            ).isZero();
        } finally {
            db.execute("ALTER TABLE book_category DROP CONSTRAINT test_seed_failure");
        }
    }

    /** 鉴权在 Controller 前执行，能力查询不写账本；依赖失败为503而非401。 */
    @Test
    void capabilitiesAuthenticationAndDependencyFailure() throws Exception {
        String base = "http://127.0.0.1:" + port + "/api/bookkeeping/capabilities";
        var http = HttpClient.newHttpClient();
        assertThat(
            http
                .send(
                    HttpRequest.newBuilder(URI.create(base)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
                )
                .statusCode()
        ).isEqualTo(401);
        var good = HttpRequest.newBuilder(URI.create(base))
            .header("Authorization", "Bearer " + tokens.issue("alice", 1))
            .GET()
            .build();
        assertThat(http.send(good, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(
            200
        );
        assertThat(db.queryForObject("SELECT COUNT(*) FROM book_ledger", Integer.class)).isZero();
        when(accounts.exists("alice")).thenThrow(
            new IllegalStateException("test dependency unavailable")
        );
        assertThat(http.send(good, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(
            503
        );
    }
}
