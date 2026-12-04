package cn.imlaomi.cloud.calendar;

import static cn.imlaomi.cloud.common.util.GrowthBridgeTokens.*;
import static org.assertj.core.api.Assertions.*;

import cn.imlaomi.cloud.calendar.dao.CalendarStateDao;
import cn.imlaomi.cloud.calendar.entity.CalendarStateEntity;
import cn.imlaomi.cloud.calendar.util.CalendarJson;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 完整 HTTP、成长签名和真实 MyBatis/H2 验证，不使用真实用户或外部服务。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/calendar-test.yml",
        "spring.datasource.url=jdbc:h2:mem:calendar-growth;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "mybatis.configuration.local-cache-scope=STATEMENT",
        "GROWTH_BRIDGE_SECRET=test-only-growth-bridge-key-at-least-32-characters",
    }
)
class CalendarGrowthProgressTest {

    private static final String SECRET = "test-only-growth-bridge-key-at-least-32-characters";
    private final GrowthBridgeTokens tokens = new GrowthBridgeTokens(SECRET);
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired
    CalendarStateDao states;

    @Autowired
    JdbcTemplate db;

    /** 每项测试准备独立命名库中的虚构账号快照，数据库与 DAO 均为真实实现。 */
    @BeforeEach
    void prepareSnapshots() {
        db.execute(
            "CREATE TABLE IF NOT EXISTS cloud_calendar_states(account_id VARCHAR(48) PRIMARY KEY,version BIGINT,payload CLOB)"
        );
        db.update("DELETE FROM cloud_calendar_states");
    }

    /** 只计本人有效已完成计划；重复 ID、分享副本、删除项和其他记录不抬高数量。 */
    @Test
    void countsDistinctOwnedPlansAndIsolatesAccounts() throws Exception {
        store(
            "alice",
            """
            {"plans":[
              {"id":"p1","done":true},
              {"id":"p1","done":true},
              {"id":"p2","done":true,"shareWith":["bob"]},
              {"id":"pending","done":false},
              {"id":"deleted","done":true,"deletedAt":1},
              {"id":"shared@bob","done":true,"sharedBy":"bob"}
            ],"notes":[{"id":"note","done":true}],"habits":[{"id":"habit","done":true}],
            "timelines":[{"id":"timeline","items":[{"id":"step","done":true}]}]}
            """
        );
        store("bob", "{\"plans\":[{\"id\":\"bob-only\",\"done\":true}]}");
        long before = System.currentTimeMillis();
        var response = request(
            tokens.issue("alice", CALENDAR_PROGRESS, "{}"),
            "{}",
            "?accountId=bob"
        );
        assertThat(response.statusCode()).isEqualTo(200);
        var result = json.readValue(response.body(), CalendarProgressResponse.class);
        assertThat(result.completedPlanCount()).isEqualTo(2);
        assertThat(result.observedAt()).isBetween(before, System.currentTimeMillis());
        assertThat(json.readTree(response.body()).size()).isEqualTo(2);
        assertThat(readCount("bob")).isEqualTo(1);
    }

    /** 没有快照与有空计划数组都是成功零进度，不创建占位日历记录。 */
    @Test
    void absentAndEmptySnapshotsReturnZeroWithoutWrites() throws Exception {
        assertThat(readCount("alice")).isZero();
        assertThat(states.find("alice")).isNull();
        store("bob", "{\"plans\":[]}");
        assertThat(readCount("bob")).isZero();
    }

    /** 原有同步编码器保存的完整快照可直接统计，不修改已有持久化格式。 */
    @Test
    void readsSnapshotProducedByExistingCalendarCodec() throws Exception {
        var data = CalendarJson.read(
            json.readTree(
                "{\"plans\":[{\"id\":\"normal-plan\",\"date\":\"2026-12-02\",\"text\":\"学习成长模块\",\"done\":true}]}"
            )
        );
        store("alice", CalendarJson.write(data));
        assertThat(readCount("alice")).isEqualTo(1);
    }

    /** 读取当前数据库状态，撤销完成或删除计划后下一次统计立即减少。 */
    @Test
    void readsLatestCompletionAndDeletionState() throws Exception {
        store("alice", "{\"plans\":[{\"id\":\"p1\",\"done\":true}]}");
        assertThat(readCount("alice")).isEqualTo(1);
        store("alice", "{\"plans\":[{\"id\":\"p1\",\"done\":false}]}");
        assertThat(readCount("alice")).isZero();
        store("alice", "{\"plans\":[{\"id\":\"p1\",\"done\":true,\"deletedAt\":1}]}");
        assertThat(readCount("alice")).isZero();
    }

    /** 在数据库不可读时，非法凭据仍先返回 403；有效凭据才进入查询并返回 503。 */
    @Test
    void verifiesBeforeDatabaseAccessAndDoesNotHideReadFailure() throws Exception {
        db.execute("DROP TABLE cloud_calendar_states");
        assertThat(request(null, "{}", "").statusCode()).isEqualTo(403);
        assertThat(request("invalid", "{}", "").statusCode()).isEqualTo(403);
        assertThat(
            request(tokens.issue("alice", DIARY_PROGRESS, "{}"), "{}", "").statusCode()
        ).isEqualTo(403);
        assertThat(
            request(tokens.issue("alice", CALENDAR_PROGRESS, "{}"), "{}", "").statusCode()
        ).isEqualTo(503);
    }

    /** 签名后更换正文被拒绝，空请求中不能伪造账号或直接提交完成数量。 */
    @Test
    void rejectsBodyReplacementAndUnexpectedRequestFields() throws Exception {
        String token = tokens.issue("alice", CALENDAR_PROGRESS, "{}");
        assertThat(request(token, "{ }", "").statusCode()).isEqualTo(403);
        for (String body : List.of(
            "{\"accountId\":\"bob\"}",
            "{\"completedPlanCount\":999}",
            "null",
            "[]",
            "{} {}",
            "not-json"
        )) {
            assertThat(
                request(tokens.issue("alice", CALENDAR_PROGRESS, body), body, "").statusCode()
            ).isEqualTo(400);
        }
    }

    /** 损坏的存储不能被清洗成零数量或通过补随机 ID 产生额外进度。 */
    @Test
    void rejectsCorruptSnapshotsInsteadOfInventingProgress() throws Exception {
        for (String payload : List.of(
            "not-json",
            "null",
            "[]",
            "{}",
            "{\"plans\":null}",
            "{\"plans\":{}}",
            "{\"plans\":[{\"done\":true}]}",
            "{\"plans\":[{\"id\":\"p\",\"done\":\"true\"}]}",
            "{\"plans\":[{\"id\":\"p\",\"done\":true,\"deletedAt\":\"invalid\"}]}",
            "{\"plans\":[{\"id\":\"p\",\"done\":true,\"sharedBy\":123}]}"
        )) {
            store("alice", payload);
            assertThat(
                request(tokens.issue("alice", CALENDAR_PROGRESS, "{}"), "{}", "").statusCode()
            ).isEqualTo(503);
        }
    }

    /** 将合成快照写入隔离数据库，避免通过同步清洗掩盖畸形输入测试。 */
    private void store(String account, String payload) {
        states.upsert(new CalendarStateEntity(account, System.currentTimeMillis(), payload));
    }

    /** 发送签名查询并提取成功响应中的数量。 */
    private long readCount(String account) throws Exception {
        var response = request(tokens.issue(account, CALENDAR_PROGRESS, "{}"), "{}", "");
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readValue(response.body(), CalendarProgressResponse.class).completedPlanCount();
    }

    /** 调用真实本机 HTTP 入口，附加伪造账号 Header 以验证服务不会据此覆盖身份。 */
    private HttpResponse<String> request(String token, String body, String suffix)
        throws Exception {
        var builder = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/internal/growth/calendar-progress" + suffix)
        )
            .header("Content-Type", "application/json")
            .header("X-Account-Id", "bob")
            .timeout(java.time.Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header(HEADER, token);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
