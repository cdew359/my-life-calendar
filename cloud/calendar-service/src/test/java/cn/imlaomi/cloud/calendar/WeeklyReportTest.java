package cn.imlaomi.cloud.calendar;

import static cn.imlaomi.cloud.calendar.dto.Weekly.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.calendar.client.*;
import cn.imlaomi.cloud.calendar.controller.WeeklyController;
import cn.imlaomi.cloud.calendar.dao.*;
import cn.imlaomi.cloud.calendar.entity.CalendarStateEntity;
import cn.imlaomi.cloud.calendar.service.*;
import cn.imlaomi.cloud.common.dto.WeeklySources.*;
import cn.imlaomi.cloud.common.exception.ApiException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/calendar-test.yml",
        "weekly.scheduler.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:weekly.sql",
    }
)
class WeeklyReportTest {

    @org.springframework.boot.test.web.server.LocalServerPort
    int port;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    UserClient users;

    @Autowired
    cn.imlaomi.cloud.common.util.Tokens tokens;

    @Autowired
    WeeklyDao dao;

    @Autowired
    WeeklyQueue queue;

    @Autowired
    WeeklyController api;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate db;

    private final LocalDate w = LocalDate.parse("2025-12-29");
    private final Key key = new Key("alice", w, Kind.WORK);
    private final WeeklyBookClient books = mock(WeeklyBookClient.class);
    private final WeeklyDiaryClient diaries = mock(WeeklyDiaryClient.class);
    private final CalendarStateDao states = mock(CalendarStateDao.class);
    private final AiRequestService ai = mock(AiRequestService.class);
    private final AiModelClient model = mock(AiModelClient.class);
    private WeeklyWorker worker;
    private final List<String> inputs = new ArrayList<>();

    /** 日常测试在隔离 H2 运行，显式传入测试凭据时仅连接本机专用测试库。 */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry props) {
        String pass = System.getenv("WEEKLY_TEST_MYSQL_PASSWORD");
        props.add("spring.datasource.url", () ->
            pass == null
                ? "jdbc:h2:mem:weekly;MODE=MySQL;DB_CLOSE_DELAY=-1"
                : "jdbc:mysql://127.0.0.1:25319/weekly_test?useSSL=false&allowPublicKeyRetrieval=true"
        );
        if (pass != null) {
            props.add("spring.datasource.username", () -> "weekly_check");
            props.add("spring.datasource.password", () -> pass);
        }
    }

    /** 隔离测试库中用模拟服务代替网络、Redis 与付费模型。 */
    @BeforeEach
    void setup() {
        db.update("DELETE FROM cloud_weekly_report");
        db.update("DELETE FROM cloud_weekly_settings");
        var materials = new WeeklyMaterials(
            states,
            books,
            diaries,
            json,
            "test-only-weekly-bridge-key-1234567890"
        );
        worker = new WeeklyWorker(dao, materials, ai, model, a -> true);
        when(ai.enabled()).thenReturn(true);
        when(
            ai.execute(anyString(), anyString(), anyString(), anyString(), eq(Summary.class), any())
        ).thenAnswer(call -> {
            Supplier<AiModelClient.Result<Summary>> fn = call.getArgument(5);
            return fn.get().value();
        });
        when(model.extract(anyString(), anyString(), eq(Summary.class))).thenAnswer(call -> {
            inputs.add(call.getArgument(1));
            return new AiModelClient.Result<>(new Summary("本周报告"), 10, 10);
        });
        when(states.find("alice")).thenReturn(
            new CalendarStateEntity(
                "alice",
                1,
                """
                {"plans":[{"date":"2025-12-29","id":"a","domain":"work","text":"工作素材","done":true},{"date":"2025-12-30","id":"b","domain":"life","text":"生活素材"},{"date":"2025-12-30","id":"c","domain":"work","text":"他人副本","sharedBy":"else"}],"notes":[],"habits":[]}
                """
            )
        );
        when(books.read(anyString(), anyString())).thenReturn(money(300));
        when(diaries.read(anyString(), anyString())).thenReturn(new Diaries(3, 1));
    }

    /** 通过真实登录过滤器访问周报，不允许用请求体指定他人账号。 */
    private java.net.http.HttpResponse<String> call(
        String account,
        String path,
        String method,
        String body
    ) throws Exception {
        var req = java.net.http.HttpRequest.newBuilder(
            java.net.URI.create("http://127.0.0.1:" + port + "/api/weekly/" + path)
        )
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + tokens.issue(account, 1))
            .method(method, java.net.http.HttpRequest.BodyPublishers.ofString(body))
            .build();
        return java.net.http.HttpClient.newHttpClient().send(
            req,
            java.net.http.HttpResponse.BodyHandlers.ofString()
        );
    }

    /** 手动生成不依赖已有报告，禁止跨账号、伪造周次及撤销后发起。 */
    @Test
    void generateCurrentHttp() throws Exception {
        when(users.exists("alice")).thenReturn(
            new cn.imlaomi.cloud.common.dto.AccountExistsResponse(true)
        );
        String path = "reports/current";
        String body = "{\"version\":1}";
        assertThat(call("alice", path, "POST", body).statusCode()).isEqualTo(409);
        queue.change("alice", true, 0, System.currentTimeMillis());
        assertThat(
            call("alice", path, "POST", "{\"version\":1,\"week\":\"2025-12-29\"}").statusCode()
        ).isEqualTo(400);
        var response = call("alice", path, "POST", body);
        assertThat(response.statusCode()).isEqualTo(200);
        var index = json.readTree(response.body());
        assertThat(index.path("items").size()).isEqualTo(3);
        assertThat(index.path("currentWeek").asText()).isEqualTo(
            currentWeek(System.currentTimeMillis()).toString()
        );
        queue.change("alice", false, 1, System.currentTimeMillis());
        assertThat(call("alice", path, "POST", body).statusCode()).isEqualTo(409);
    }

    /** 周日九点后可立即补本周，重复请求保留任务 ID，周一复核后恢复下周派发。 */
    @Test
    void manualReview() {
        long now = initial(w) + 1000;
        queue.change("alice", true, 0, now);
        queue.generateCurrent("alice", 1, now);
        var k = new Key("alice", w, Kind.LIFE);
        var id = dao.get(k).taskId();
        queue.generateCurrent("alice", 1, now + 1);
        assertThat(dao.get(k).taskId()).isEqualTo(id);
        assertThat(dao.settings("alice").due()).isEqualTo(review(w));
        queue.dispatch(dao.settings("alice"), review(w));
        assertThat(dao.settings("alice").due()).isEqualTo(initial(w.plusWeeks(1)));
        assertThat(dao.list("alice", w.plusWeeks(1))).hasSize(3);
        queue.change("bob", true, 0, initial(w) - 1000);
        queue.generateCurrent("bob", 1, initial(w) - 500);
        assertThat(dao.settings("bob").due()).isEqualTo(initial(w));
    }

    /** 真实 HTTP 验证日期格式、账号隔离、已读和冲突。 */
    @Test
    void http() throws Exception {
        var valid = new cn.imlaomi.cloud.common.dto.AccountExistsResponse(true);
        when(users.exists("alice")).thenReturn(valid);
        when(users.exists("bob")).thenReturn(valid);
        when(users.exists("gone")).thenReturn(
            new cn.imlaomi.cloud.common.dto.AccountExistsResponse(false)
        );
        assertThat(call("gone", "reports", "GET", "").statusCode()).isEqualTo(401);
        assertThat(
            call(
                "bob",
                "settings",
                "PUT",
                "{\"enabled\":true,\"version\":0,\"account\":\"alice\"}"
            ).statusCode()
        ).isEqualTo(400);
        assertThat(
            call("bob", "settings", "PUT", "{\"enabled\":true,\"version\":0}").statusCode()
        ).isEqualTo(200);
        dispatch("alice");
        String path = "reports/" + w + "/WORK";
        assertThat(call("bob", path, "GET", "").statusCode()).isEqualTo(404);
        var response = call("alice", path, "GET", "");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        assertThat(json.readTree(response.body()).path("week").asText()).isEqualTo(w.toString());
        assertThat(call("alice", path + "/seen", "POST", "{\"version\":0}").body()).isEqualTo(
            "true"
        );
        assertThat(dao.get(key).unread()).isFalse();
        String body = "{\"version\":0,\"draft\":\"test\",\"reflection\":\"\",\"goal\":\"\"}";
        assertThat(call("alice", path, "PUT", body).statusCode()).isEqualTo(200);
        assertThat(call("alice", path, "PUT", body).statusCode()).isEqualTo(409);
    }

    /** 可模拟周日补账。 */
    private Money money(long n) {
        return new Money(
            List.of(new Group("2026-01-02", "EXPENSE", "FAMILY", "餐饮", n, 1)),
            List.of(new Large("2026-01-02", "餐饮", n, "私人备注"))
        );
    }

    /** 验证初稿前不会提前发放，重复调度只得到三份。 */
    private void dispatch(String account) {
        queue.change(account, true, 0, initial(w) - 1000);
        var s = dao.settings(account);
        queue.dispatch(s, initial(w) - 1);
        assertThat(dao.list(account, w.plusWeeks(1))).isEmpty();
        queue.dispatch(s, initial(w));
        queue.dispatch(s, initial(w));
        assertThat(dao.list(account, w.plusWeeks(1))).hasSize(3);
    }

    /** 模板输入隔离、初稿与跨年复核、补账、保留编辑及账号隔离。 */
    @Test
    void templates() {
        dispatch("alice");
        for (int i = 0; i < 3; i++) assertThat(worker.runOne()).isTrue();
        assertThat(inputs)
            .hasSize(3)
            .allSatisfy(s -> assertThat(s).doesNotContain("他人副本", "私人备注", "alice"));
        assertThat(inputs).anySatisfy(s ->
            assertThat(s).contains("工作素材").doesNotContain("生活素材", "收入", "日记")
        );
        assertThat(inputs).anySatisfy(s ->
            assertThat(s).contains("生活素材", "日记篇数").doesNotContain("工作素材", "餐饮")
        );
        assertThat(inputs).anySatisfy(s ->
            assertThat(s).contains("餐饮", "家庭").doesNotContain("生活素材", "工作素材")
        );
        var first = dao.get(key);
        assertThat(first.phase()).isEqualTo("READY");
        var edit = new Edit(first.version(), "我的修改", "复盘", "目标");
        assertThat(dao.edit(key, edit)).isOne();
        assertThat(dao.edit(key, edit)).isZero();
        when(books.read(anyString(), anyString())).thenReturn(money(700));
        queue.dispatch(dao.settings("alice"), review(w));
        for (int i = 0; i < 3; i++) worker.runOne();
        assertThat(inputs).hasSize(5);
        assertThat(dao.get(key).draft()).isEqualTo("我的修改");
        assertThat(dao.settings("alice").week()).isEqualTo(w.plusWeeks(1));
        assertThat(dao.get(new Key("alice", w, Kind.FINANCE)).snapshot()).contains(
            "700",
            "私人备注"
        );
        assertThatThrownBy(() -> api.get("bob", w, Kind.WORK)).isInstanceOf(ApiException.class);
        assertThat(dao.edit(new Key("bob", w, Kind.WORK), edit)).isZero();
        dispatch("bob");
        assertThat(dao.get(new Key("bob", w, Kind.WORK)).draft()).isNull();
    }

    /** 两个真实连接争抢同一任务，租约接管后旧执行者和撤销后的新执行者均不可写。 */
    @Test
    void lease() throws Exception {
        dispatch("alice");
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        long now = System.currentTimeMillis();
        try {
            var results = pool.invokeAll(
                List.<Callable<Integer>>of(
                    () -> {
                        barrier.await();
                        return dao.claim(key, "left", now, now + 1000);
                    },
                    () -> {
                        barrier.await();
                        return dao.claim(key, "right", now, now + 1000);
                    }
                )
            );
            assertThat(results.get(0).get() + results.get(1).get()).isOne();
            assertThat(dao.claim(key, "new", now + 1001, now + 5000)).isOne();
            assertThat(dao.complete(key, "left", now + 1002, "READY", "旧", "old")).isZero();
            queue.change("alice", false, 1, now);
            assertThat(dao.authorized(key, "new", now + 1003)).isZero();
            assertThat(dao.complete(key, "new", now + 1003, "READY", "旧", "new")).isZero();
            assertThat(worker.runOne()).isFalse();
            assertThat(dao.refresh(key, now)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    /** 模型暂不可用时统计照常保存，恢复后只发送原快照中允许的字段。 */
    @Test
    void modelRecovery() {
        dispatch("alice");
        when(ai.enabled()).thenReturn(false);
        for (int i = 0; i < 3; i++) worker.runOne();
        var finance = new Key("alice", w, Kind.FINANCE);
        var initial = dao.get(finance);
        assertThat(initial.phase()).isEqualTo("AI_DISABLED");
        assertThat(initial.snapshot()).contains("300");
        when(ai.enabled()).thenReturn(true);
        when(books.read(anyString(), anyString())).thenThrow(new IllegalStateException());
        db.update("UPDATE cloud_weekly_report SET next_run=0 WHERE kind='FINANCE'");
        worker.runOne();
        assertThat(dao.get(finance).cutoff()).isEqualTo(initial.cutoff());
        assertThat(inputs).singleElement().asString().contains("餐饮").doesNotContain("私人备注");
    }

    /** 服务失败不能以零元替代，空工作周不消耗 AI。 */
    @Test
    void unavailable() {
        queue.change("alice", true, 0, initial(w) - 1000);
        queue.dispatch(dao.settings("alice"), review(w) + 100);
        when(states.find("alice")).thenReturn(null);
        when(books.read(anyString(), anyString())).thenThrow(new IllegalStateException());
        for (int i = 0; i < 3; i++) worker.runOne();
        assertThat(dao.get(key).phase()).isEqualTo("EMPTY");
        assertThat(dao.get(new Key("alice", w, Kind.FINANCE)).phase()).isEqualTo("MISSING");
        assertThat(inputs).isEmpty();
    }
}
