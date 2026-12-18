package cn.imlaomi.cloud.calendar.controller;

import static cn.imlaomi.cloud.calendar.dto.Weekly.*;

import cn.imlaomi.cloud.calendar.dao.WeeklyDao;
import cn.imlaomi.cloud.calendar.service.WeeklyQueue;
import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.common.exception.ApiException;
import java.time.*;
import java.util.List;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/weekly")
public class WeeklyController {

    private final WeeklyDao dao;
    private final WeeklyQueue queue;
    private final ObjectMapper json;

    public record Index(
        boolean enabled,
        long revision,
        Long nextDue,
        LocalDate currentWeek,
        List<Brief> items
    ) {}

    public record View(
        LocalDate week,
        Kind kind,
        String phase,
        JsonNode stats,
        Long cutoff,
        String aiText,
        Long generatedAt,
        String draft,
        String reflection,
        String goal,
        long version,
        boolean unread
    ) {}

    /** 账号仅来自公共登录过滤器。 */
    public WeeklyController(WeeklyDao dao, WeeklyQueue queue, ObjectMapper json) {
        this.dao = dao;
        this.queue = queue;
        this.json = json;
    }

    /** 所有周报响应禁止缓存。 */
    private static <T> ResponseEntity<T> ok(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    /** 摘要不包含私人正文。 */
    @GetMapping("/reports")
    public ResponseEntity<Index> index(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam(required = false) LocalDate before
    ) {
        var settings = dao.settings(account);
        boolean enabled = settings != null && settings.enabled();
        return ok(
            new Index(
                enabled,
                settings == null ? 0 : settings.revision(),
                enabled ? settings.due() : null,
                currentWeek(System.currentTimeMillis()),
                dao.list(account, before == null ? LocalDate.of(9999, 12, 31) : before)
            )
        );
    }

    /** 由服务器决定账号与周次，生成后返回最新列表供前端轮询。 */
    @PostMapping("/reports/current")
    public ResponseEntity<Index> generateCurrent(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody JsonNode body
    ) {
        if (!body.isObject() || body.size() != 1) throw invalid();
        queue.generateCurrent(account, version(body), System.currentTimeMillis());
        return index(account, null);
    }

    /** 只接受明确的布尔授权和用户看到的设置版本。 */
    @PutMapping("/settings")
    public ResponseEntity<Index> change(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody JsonNode body
    ) {
        if (body.size() != 2 || !body.path("enabled").isBoolean()) throw invalid();
        queue.change(
            account,
            body.get("enabled").asBoolean(),
            version(body),
            System.currentTimeMillis()
        );
        return index(account, null);
    }

    /** 不允许传入替代账号，也不暴露任务令牌。 */
    @GetMapping("/reports/{week}/{kind}")
    public ResponseEntity<View> get(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable LocalDate week,
        @PathVariable Kind kind
    ) {
        var row = dao.get(new Key(account, week, kind));
        if (row == null) throw new ApiException(404, "本周暂无报告");
        return ok(
            new View(
                week,
                kind,
                row.phase(),
                row.snapshot() == null ? null : json.readTree(row.snapshot()),
                row.cutoff(),
                row.aiText(),
                row.generatedAt(),
                row.draft(),
                row.reflection(),
                row.goal(),
                row.version(),
                row.unread()
            )
        );
    }

    /** 正文、复盘和目标不回流至模型。 */
    @PutMapping("/reports/{week}/{kind}")
    public ResponseEntity<View> save(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable LocalDate week,
        @PathVariable Kind kind,
        @RequestBody JsonNode body
    ) {
        if (body.size() != 4) throw invalid();
        var edit = new Edit(
            version(body),
            field(body, "draft", 6000),
            field(body, "reflection", 2000),
            field(body, "goal", 2000)
        );
        if (dao.edit(new Key(account, week, kind), edit) != 1) throw new ApiException(
            409,
            "报告已更新，请保留草稿并对比新版本"
        );
        return get(account, week, kind);
    }

    /** 打开对应版本才标记为已读。 */
    @PostMapping("/reports/{week}/{kind}/seen")
    public ResponseEntity<Boolean> seen(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable LocalDate week,
        @PathVariable Kind kind,
        @RequestBody JsonNode body
    ) {
        if (body.size() != 1) throw invalid();
        return ok(dao.seen(new Key(account, week, kind), version(body)) == 1);
    }

    /** 手动刷新走同一后台队列。 */
    @PostMapping("/reports/{week}/{kind}/refresh")
    public ResponseEntity<Boolean> refresh(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable LocalDate week,
        @PathVariable Kind kind,
        @RequestBody JsonNode body
    ) {
        if (!body.isObject() || body.size() != 0) throw invalid();
        if (
            dao.refresh(new Key(account, week, kind), System.currentTimeMillis()) != 1
        ) throw new ApiException(409, "请确认周报已开启且没有正在执行的任务");
        return ok(true);
    }

    /** 版本号不可缺失或从小数截断。 */
    private static long version(JsonNode body) {
        var v = body.path("version");
        if (!v.isIntegralNumber() || !v.canConvertToLong() || v.asLong() < 0) throw invalid();
        return v.asLong();
    }

    /** 不把对象或数字自动转成正文。 */
    private static String field(JsonNode body, String key, int limit) {
        var value = body.path(key);
        if (!value.isTextual() || value.asText().length() > limit) throw invalid();
        return value.asText();
    }

    /** 统一参数错误，避免日志包含个人输入。 */
    private static ApiException invalid() {
        return new ApiException(400, "周报格式或字数不符合要求");
    }
}
