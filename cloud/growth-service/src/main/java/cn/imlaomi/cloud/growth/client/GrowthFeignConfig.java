package cn.imlaomi.cloud.growth.client;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import feign.Logger;
import feign.Request;
import feign.Retryer;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import feign.codec.ErrorDecoder;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** 仅由两个 Feign 子上下文加载，不作为全局配置扫描，避免影响其他客户端。 */
public class GrowthFeignConfig {

    /** 配置连接与读取超时，并禁止 HTTP 重定向携带内部凭据访问其他地址。 */
    @Bean
    Request.Options progressOptions() {
        return new Request.Options(2, TimeUnit.SECONDS, 3, TimeUnit.SECONDS, false);
    }

    /** 不自动重发请求，故障由上层明确返回，下一次业务调用重新签发凭据。 */
    @Bean
    Retryer progressRetryer() {
        return Retryer.NEVER_RETRY;
    }

    /** 关闭 Feign 请求响应日志，防止签名 Header 被写入日志。 */
    @Bean
    Logger.Level progressLogLevel() {
        return Logger.Level.NONE;
    }

    /** 不读取或传播错误响应正文，避免错误消息泄露内部信息或无界缓冲正文。 */
    @Bean
    ErrorDecoder progressErrors() {
        return (method, response) -> new IllegalStateException("Progress provider unavailable");
    }

    /** 仅解码两种进度 DTO，限制为 8KB，拒绝未知字段、隐式数字转换和多段 JSON。 */
    @Bean
    Decoder progressDecoder() {
        JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
        return (response, type) -> {
            if (
                response.body() == null ||
                (type != CalendarProgressResponse.class && type != DiaryProgressResponse.class)
            ) throw new DecodeException(
                response.status(),
                "Invalid progress response",
                response.request()
            );
            try (var input = response.body().asInputStream()) {
                byte[] body = input.readNBytes(8193);
                if (body.length > 8192) throw new DecodeException(
                    response.status(),
                    "Progress response too large",
                    response.request()
                );
                return json.readValue(body, (Class<?>) type);
            }
        };
    }
}
