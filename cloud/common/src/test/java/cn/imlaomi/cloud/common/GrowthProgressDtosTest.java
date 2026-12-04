package cn.imlaomi.cloud.common;

import static org.assertj.core.api.Assertions.*;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 校验共享 JSON 字段与失败语义，不表示内部 HTTP 接口已经实现。 */
class GrowthProgressDtosTest {

    private final JsonMapper json = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .build();

    /** 请求仅表示查询本人进度，严格解析边界拒绝账号、数量和额外 JSON。 */
    @Test
    void requestHasNoAccountOrCountFields() {
        assertThat(json.writeValueAsString(new Request())).isEqualTo("{}");
        assertThat(json.readValue("{}", Request.class)).isEqualTo(new Request());
        for (String body : List.of("{\"accountId\":\"bob\"}", "{\"count\":999}", "{} {}")) {
            assertThatThrownBy(() -> json.readValue(body, Request.class)).isInstanceOf(
                tools.jackson.core.JacksonException.class
            );
        }
    }

    /** 日历统计保留明确的数量、时间字段，并允许成功查询结果为零。 */
    @Test
    void calendarResponseRoundTripsIncludingZero() {
        var response = new CalendarProgressResponse(0L, 1796083200000L);
        String body = json.writeValueAsString(response);
        assertThat(json.readValue(body, CalendarProgressResponse.class)).isEqualTo(response);
        var tree = json.readTree(body);
        assertThat(tree.size()).isEqualTo(2);
        assertThat(tree.get("completedPlanCount").asLong()).isZero();
        assertThat(tree.get("observedAt").asLong()).isEqualTo(1796083200000L);
    }

    /** 日记统计使用独立字段名，避免与日历响应误用后被当作零进度。 */
    @Test
    void diaryResponseRoundTripsAndCannotBeUsedAsCalendarResponse() {
        var response = new DiaryProgressResponse(12L, 1796083200000L);
        String body = json.writeValueAsString(response);
        assertThat(json.readValue(body, DiaryProgressResponse.class)).isEqualTo(response);
        assertThat(json.readTree(body).size()).isEqualTo(2);
        assertThatThrownBy(() -> json.readValue(body, CalendarProgressResponse.class)).isInstanceOf(
            tools.jackson.core.JacksonException.class
        );
    }

    /** 缺失、显式空值与负数量均为非法协议，不能被默认成零。 */
    @Test
    void rejectsMissingOrInvalidCalendarFields() {
        for (String body : List.of(
            "{}",
            "{\"observedAt\":1}",
            "{\"completedPlanCount\":0}",
            "{\"completedPlanCount\":null,\"observedAt\":1}",
            "{\"completedPlanCount\":-1,\"observedAt\":1}",
            "{\"completedPlanCount\":0,\"observedAt\":0}"
        )) {
            assertThatThrownBy(() ->
                json.readValue(body, CalendarProgressResponse.class)
            ).isInstanceOf(tools.jackson.core.JacksonException.class);
        }
    }

    /** 日记协议同样拒绝缺失字段；直接构造 DTO 也不能绕过数值约束。 */
    @Test
    void rejectsIncompleteDiaryAndInvalidDirectConstruction() {
        assertThatThrownBy(() ->
            json.readValue("{\"diaryEntryCount\":0}", DiaryProgressResponse.class)
        ).isInstanceOf(tools.jackson.core.JacksonException.class);
        assertThatThrownBy(() -> new CalendarProgressResponse(-1L, 1L)).isInstanceOf(
            IllegalArgumentException.class
        );
        assertThatThrownBy(() -> new DiaryProgressResponse(null, 1L)).isInstanceOf(
            IllegalArgumentException.class
        );
        assertThatThrownBy(() -> new DiaryProgressResponse(0L, null)).isInstanceOf(
            IllegalArgumentException.class
        );
        assertThatThrownBy(() -> new DiaryProgressResponse(0L, -1L)).isInstanceOf(
            IllegalArgumentException.class
        );
        assertThat(new DiaryProgressResponse(0L, 1L).diaryEntryCount()).isZero();
    }
}
