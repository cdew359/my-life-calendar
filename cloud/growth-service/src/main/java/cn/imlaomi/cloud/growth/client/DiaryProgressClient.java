package cn.imlaomi.cloud.growth.client;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** 通过服务发现调用固定日记统计接口，不允许问题内容覆盖服务名或路径。 */
@FeignClient(
    name = "diary-service",
    contextId = "growthDiaryProgress",
    configuration = GrowthFeignConfig.class
)
public interface DiaryProgressClient {
    /** 使用独立日记用途凭据查询有效云端日记篇数，不请求正文。 */
    @PostMapping(value = "/internal/growth/diary-progress", consumes = "application/json")
    DiaryProgressResponse retrieve(
        @RequestHeader(GrowthBridgeTokens.HEADER) String token,
        @RequestBody String body
    );
}
