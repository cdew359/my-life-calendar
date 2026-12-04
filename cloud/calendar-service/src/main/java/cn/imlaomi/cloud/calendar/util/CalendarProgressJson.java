package cn.imlaomi.cloud.calendar.util;

import cn.imlaomi.cloud.calendar.dto.CalendarPlanProgress;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 只解码权威快照中的统计字段，禁止同步清洗逻辑把损坏数据转换成可领奖进度。 */
public final class CalendarProgressJson {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    /** 工具类不创建实例。 */
    private CalendarProgressJson() {}

    /** 验证计划数组及统计字段后输出明确类型，不补随机 ID、不丢弃错误行。 */
    public static List<CalendarPlanProgress> read(String payload) {
        JsonNode root = JSON.readTree(payload);
        if (
            root == null || !root.isObject() || !root.path("plans").isArray()
        ) throw new IllegalArgumentException("Stored calendar progress is invalid");
        List<CalendarPlanProgress> result = new ArrayList<>();
        for (JsonNode row : root.get("plans")) {
            if (
                !row.isObject() ||
                !row.path("id").isTextual() ||
                row.path("id").asText().isBlank() ||
                !row.path("done").isBoolean()
            ) throw new IllegalArgumentException("Stored plan progress is invalid");
            JsonNode deletedAt = row.get("deletedAt"),
                sharedBy = row.get("sharedBy");
            if (
                (deletedAt != null &&
                    !deletedAt.isNull() &&
                    (!deletedAt.isNumber() || !Double.isFinite(deletedAt.asDouble()))) ||
                (sharedBy != null && !sharedBy.isNull() && !sharedBy.isTextual())
            ) throw new IllegalArgumentException("Stored plan ownership is invalid");
            result.add(
                new CalendarPlanProgress(
                    row.get("id").asText(),
                    row.get("done").asBoolean(),
                    deletedAt != null && !deletedAt.isNull(),
                    sharedBy != null && !sharedBy.isNull() && !sharedBy.asText().isBlank()
                )
            );
        }
        return List.copyOf(result);
    }
}
