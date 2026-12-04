package cn.imlaomi.cloud.calendar.controller;

import cn.imlaomi.cloud.calendar.service.CalendarProgressService;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.Request;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 仅供可信服务调用的日历进度入口，账号由成长内部凭据确定。 */
@RestController
public class InternalGrowthProgressController {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private final GrowthBridgeTokens tokens;
    private final CalendarProgressService progress;

    /** 注入专属验签 Bean 与只读统计业务，不使用客户端提交的账号。 */
    public InternalGrowthProgressController(
        GrowthBridgeTokens tokens,
        CalendarProgressService progress
    ) {
        this.tokens = tokens;
        this.progress = progress;
    }

    /** 查询签名账号的本人有效已完成计划数，供成长服务评估成就。 */
    @PostMapping(value = "/internal/growth/calendar-progress", consumes = "application/json")
    public CalendarProgressResponse retrieve(
        @RequestHeader(value = GrowthBridgeTokens.HEADER, required = false) String token,
        @RequestBody String body
    ) {
        String account = tokens.verify(token, GrowthBridgeTokens.CALENDAR_PROGRESS, body);
        if (JSON.readValue(body, Request.class) == null) throw new ApiException(
            400,
            "请求格式错误"
        );
        return progress.retrieve(account);
    }
}
