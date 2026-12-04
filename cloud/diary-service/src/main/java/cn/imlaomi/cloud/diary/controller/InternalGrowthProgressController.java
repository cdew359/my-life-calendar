package cn.imlaomi.cloud.diary.controller;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.Request;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import cn.imlaomi.cloud.diary.service.DiaryProgressService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 提供成长服务专用的日记篇数统计，不接受客户端指定账号或进度。 */
@RestController
public class InternalGrowthProgressController {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private final GrowthBridgeTokens tokens;
    private final DiaryProgressService progress;

    /** 注入独立成长验签 Bean 与只读统计业务。 */
    public InternalGrowthProgressController(
        GrowthBridgeTokens tokens,
        DiaryProgressService progress
    ) {
        this.tokens = tokens;
        this.progress = progress;
    }

    /** 查询签名账号的有效云端日记篇数，供成长服务评估成就。 */
    @PostMapping(value = "/internal/growth/diary-progress", consumes = "application/json")
    public DiaryProgressResponse retrieve(
        @RequestHeader(value = GrowthBridgeTokens.HEADER, required = false) String token,
        @RequestBody String body
    ) {
        String account = tokens.verify(token, GrowthBridgeTokens.DIARY_PROGRESS, body);
        if (JSON.readValue(body, Request.class) == null) throw new ApiException(
            400,
            "请求格式错误"
        );
        return progress.retrieve(account);
    }
}
