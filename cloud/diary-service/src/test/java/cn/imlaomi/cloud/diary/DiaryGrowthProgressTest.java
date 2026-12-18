package cn.imlaomi.cloud.diary;

import static cn.imlaomi.cloud.common.util.GrowthBridgeTokens.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import cn.imlaomi.cloud.diary.dao.DiaryEntryDao;
import cn.imlaomi.cloud.diary.dao.DiarySearchDao;
import cn.imlaomi.cloud.diary.entity.DiaryEntryEntity;
import cn.imlaomi.cloud.diary.service.IndexWorker;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

/** 完整 HTTP 与真实 MyBatis/H2 验证；仅替换 ES 和后台索引，统计 DAO 不模拟。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/diary-growth-test.yml",
        "GROWTH_BRIDGE_SECRET=test-only-growth-bridge-key-at-least-32-characters",
    }
)
class DiaryGrowthProgressTest {

    private final GrowthBridgeTokens tokens = new GrowthBridgeTokens(
        "test-only-growth-bridge-key-at-least-32-characters"
    );
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate db;

    @Autowired
    DiaryEntryDao entries;

    @Autowired
    cn.imlaomi.cloud.diary.dao.WeeklyDiaryDao weekly;

    /** 日记周报仅返回已保存的有效日记篇数，签名不能跨账号、日期或用途重放。 */
    @Test
    void weeklyCounts() {
        store("alice", "2026-11-29", "上周", 1, false);
        store("alice", "2026-12-01", "本周", 1, false);
        store("alice", "2026-12-02", "删除", 1, true);
        store("alice", "2026-12-03", "占位", 0, false);
        store("alice", "2026-12-04", "  ", 1, false);
        store("bob", "2026-12-01", "其他人", 1, false);
        String secret = "test-only-weekly-1234567890-1234567890";
        var verifier = new cn.imlaomi.cloud.common.util.AiBridgeTokens(secret);
        var api = new cn.imlaomi.cloud.diary.controller.WeeklyDiaryController(weekly, secret);
        String body = "2026-11-30";
        var token = verifier.issue("alice", "weekly-diary", body);
        var counts = api.read(token, body);
        assertThat(counts.current()).isOne();
        assertThat(counts.previous()).isOne();
        assertThatThrownBy(() -> api.read(token, "2026-12-07")).isInstanceOf(
            cn.imlaomi.cloud.common.exception.ApiException.class
        );
        assertThatThrownBy(() ->
            api.read(verifier.issue("alice", "weekly-book", body), body)
        ).isInstanceOf(cn.imlaomi.cloud.common.exception.ApiException.class);
    }

    @MockitoBean
    DiarySearchDao search;

    @MockitoBean
    IndexWorker indexing;

    /** 创建隔离日记表，每项测试仅使用虚构账号和合成正文。 */
    @BeforeEach
    void prepareEntries() {
        db.execute(
            "CREATE TABLE IF NOT EXISTS cloud_diary_entries(account_id VARCHAR(48),diary_date CHAR(10),title VARCHAR(400) NOT NULL,content CLOB NOT NULL,revision INT NOT NULL,created_at BIGINT,updated_at BIGINT,deleted BOOLEAN NOT NULL,PRIMARY KEY(account_id,diary_date))"
        );
        db.update("DELETE FROM cloud_diary_entries");
    }

    /** 同日不同用户各计一篇，只计当前账号未删除、已保存且正文有效的记录。 */
    @Test
    void countsValidEntriesAndScopesAccount() throws Exception {
        store("alice", "2026-12-01", "有效正文", 1, false);
        store("alice", "2026-12-02", "另一篇正文", 3, false);
        store("alice", "2026-12-03", "已删除但保留正文", 2, true);
        store("alice", "2026-12-04", "", 1, false);
        store("alice", "2026-12-05", " \t\r\n ", 1, false);
        store("alice", "2026-12-06", "未保存的占位数据", 0, false);
        store("bob", "2026-12-01", "另一个账号的正文", 1, false);
        long before = System.currentTimeMillis();
        var response = request(tokens.issue("alice", DIARY_PROGRESS, "{}"), "{}", "?accountId=bob");
        assertThat(response.statusCode()).isEqualTo(200);
        var progress = json.readValue(response.body(), DiaryProgressResponse.class);
        assertThat(progress.diaryEntryCount()).isEqualTo(2);
        assertThat(progress.observedAt()).isBetween(before, System.currentTimeMillis());
        assertThat(json.readTree(response.body()).size()).isEqualTo(2);
        assertThat(readCount("bob")).isEqualTo(1);
        verifyNoInteractions(search);
    }

    /** 数据库正文判断与现有 Java trim() 一致，覆盖所有 ASCII 控制字符及 Unicode 边界。 */
    @Test
    void matchesExistingSaveWhitespaceRules() throws Exception {
        List<String> samples = new ArrayList<>(
            List.of(
                "",
                "  ",
                "\t\r\n",
                "正文",
                " \t正文\n ",
                "\u007f",
                "\u00a0",
                "\u2003",
                "\u3000",
                "🐾"
            )
        );
        for (int value = 0; value <= 32; value++) samples.add(Character.toString((char) value));
        for (int index = 0; index < samples.size(); index++) {
            String content = samples.get(index);
            String account = "sample_" + index;
            store(account, LocalDate.of(2026, 1, 1).plusDays(index).toString(), content, 1, false);
            assertThat(readCount(account))
                .as("sample %s", index)
                .isEqualTo(content.trim().isEmpty() ? 0 : 1);
        }
        verifyNoInteractions(search);
    }

    /** 同日期反复修改不增加篇数，软删除和恢复在下一次查询立即生效。 */
    @Test
    void editsDoNotAddEntriesAndDeletionIsVisible() throws Exception {
        store("alice", "2026-12-01", "初稿", 1, false);
        assertThat(readCount("alice")).isEqualTo(1);
        entries.update(
            "alice",
            new DiaryEntryEntity("2026-12-01", "新标题", "修改正文", 2, 1, 2, false)
        );
        assertThat(readCount("alice")).isEqualTo(1);
        entries.update(
            "alice",
            new DiaryEntryEntity("2026-12-01", "新标题", "修改正文", 3, 1, 3, true)
        );
        assertThat(readCount("alice")).isZero();
        entries.update(
            "alice",
            new DiaryEntryEntity("2026-12-01", "新标题", "恢复正文", 4, 1, 4, false)
        );
        assertThat(readCount("alice")).isEqualTo(1);
    }

    /** 没有日记时合法返回零，不自动创建占位行或调用搜索。 */
    @Test
    void noEntriesReturnsZeroWithoutWrites() throws Exception {
        assertThat(readCount("alice")).isZero();
        assertThat(
            db.queryForObject("SELECT COUNT(*) FROM cloud_diary_entries", Integer.class)
        ).isZero();
        verifyNoInteractions(search);
    }

    /** 先验签再查询；数据库不可用时非法凭据为 403，有效凭据为 503。 */
    @Test
    void failsClosedBeforeDatabaseAccess() throws Exception {
        db.execute("DROP TABLE cloud_diary_entries");
        assertThat(request(null, "{}", "").statusCode()).isEqualTo(403);
        assertThat(request("invalid", "{}", "").statusCode()).isEqualTo(403);
        assertThat(
            request(tokens.issue("alice", CALENDAR_PROGRESS, "{}"), "{}", "").statusCode()
        ).isEqualTo(403);
        assertThat(
            request(tokens.issue("alice", DIARY_PROGRESS, "{}"), "{}", "").statusCode()
        ).isEqualTo(503);
        verifyNoInteractions(search);
    }

    /** 正文不可在签名后替换，空请求不接收账号、数量、筛选条件或非法 JSON。 */
    @Test
    void rejectsTamperingAndUnexpectedRequestFields() throws Exception {
        assertThat(
            request(tokens.issue("alice", DIARY_PROGRESS, "{}"), "{ }", "").statusCode()
        ).isEqualTo(403);
        for (String body : List.of(
            "{\"accountId\":\"bob\"}",
            "{\"diaryEntryCount\":999}",
            "{\"from\":\"2026-01-01\"}",
            "null",
            "[]",
            "{} {}",
            "not-json"
        )) {
            assertThat(
                request(tokens.issue("alice", DIARY_PROGRESS, body), body, "").statusCode()
            ).isEqualTo(400);
        }
    }

    /** 为测试准备已保存版本或占位行，内容通过 JDBC 参数绑定而非 SQL 拼接。 */
    private void store(String account, String date, String content, int revision, boolean deleted) {
        db.update(
            "INSERT INTO cloud_diary_entries VALUES(?,?,'合成标题',?,?,1,1,?)",
            account,
            date,
            content,
            revision,
            deleted
        );
    }

    /** 发送真实签名查询，并验证成功响应的明确篇数。 */
    private long readCount(String account) throws Exception {
        var response = request(tokens.issue(account, DIARY_PROGRESS, "{}"), "{}", "");
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readValue(response.body(), DiaryProgressResponse.class).diaryEntryCount();
    }

    /** 调用本机 HTTP，并附上不能覆盖签名身份的伪造账号 Header。 */
    private HttpResponse<String> request(String token, String body, String suffix)
        throws Exception {
        var builder = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/internal/growth/diary-progress" + suffix)
        )
            .header("Content-Type", "application/json")
            .header("X-Account-Id", "bob")
            .timeout(java.time.Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header(HEADER, token);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
