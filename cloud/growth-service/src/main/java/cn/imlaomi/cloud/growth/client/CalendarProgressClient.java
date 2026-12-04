package cn.imlaomi.cloud.growth.client;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** 通过服务发现调用固定日历统计接口，不接受客户端提供目标地址。 */
@FeignClient(
    name = "calendar-service",
    contextId = "growthCalendarProgress",
    configuration = GrowthFeignConfig.class
)
public interface CalendarProgressClient {
    /** 携带绑定账号和原始正文的日历用途凭据，取得本人有效完成计划数。 */
    @PostMapping(value = "/internal/growth/calendar-progress", consumes = "application/json")
    CalendarProgressResponse retrieve(
        @RequestHeader(GrowthBridgeTokens.HEADER) String token,
        @RequestBody String body
    );
}
