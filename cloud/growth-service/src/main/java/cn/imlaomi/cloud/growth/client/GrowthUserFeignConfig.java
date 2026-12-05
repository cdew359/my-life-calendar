package cn.imlaomi.cloud.growth.client;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import feign.Logger;
import feign.Request;
import feign.RequestInterceptor;
import feign.Retryer;
import feign.codec.DecodeException;
import feign.codec.Decoder;
import feign.codec.ErrorDecoder;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** 仅在用户 Feign 子上下文加载，内部密钥不会附加到其他服务请求。 */
public class GrowthUserFeignConfig {

    /** 使用服务间密钥认证用户查询，缺失配置时拒绝创建客户端。 */
    @Bean
    RequestInterceptor accountHeader(@Value("${cloud.internal-key}") String key) {
        if (key.isBlank()) throw new IllegalStateException("Internal key required");
        return request -> request.header("X-Internal-Key", key);
    }

    /** 限制连接和读取等待，禁止重定向带走内部认证头。 */
    @Bean
    Request.Options accountOptions() {
        return new Request.Options(2, TimeUnit.SECONDS, 3, TimeUnit.SECONDS, false);
    }

    /** 不自动重试用户查询，避免依赖故障时放大流量。 */
    @Bean
    Retryer accountRetryer() {
        return Retryer.NEVER_RETRY;
    }

    /** 禁止 Feign 记录认证请求和响应。 */
    @Bean
    Logger.Level accountLogLevel() {
        return Logger.Level.NONE;
    }

    /** 不传播提供方的错误正文，统一交给登录过滤器返回服务不可用。 */
    @Bean
    ErrorDecoder accountErrors() {
        return (method, response) -> new IllegalStateException("Account provider unavailable");
    }

    /** 仅接收 1KB 内的明确布尔响应，缺字段和格式损坏不能被当成账号不存在。 */
    @Bean
    Decoder accountDecoder() {
        JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
        return (response, type) -> {
            if (
                response.body() == null || type != AccountExistsResponse.class
            ) throw new DecodeException(
                response.status(),
                "Invalid account response",
                response.request()
            );
            try (var input = response.body().asInputStream()) {
                byte[] body = input.readNBytes(1025);
                if (body.length > 1024) throw new DecodeException(
                    response.status(),
                    "Account response too large",
                    response.request()
                );
                return json.readValue(body, AccountExistsResponse.class);
            }
        };
    }
}
