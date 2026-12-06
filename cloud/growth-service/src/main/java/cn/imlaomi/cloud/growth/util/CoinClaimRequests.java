package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** POST 只接受一个稳定请求 UUID，不接受数量、账号、来源或客户端指纹。 */
public final class CoinClaimRequests {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .build();

    /** 工具类不创建实例。 */
    private CoinClaimRequests() {}

    /** 在限流、补发和数据库写入之前严格校验最多 1KB 的单对象请求。 */
    public static String parse(byte[] body) {
        if (body != null && body.length > 1024) throw new ApiException(413, "领取请求数据过大");
        String id = null;
        try {
            var value = body == null || body.length == 0 ? null : JSON.readTree(body);
            if (
                value != null &&
                value.isObject() &&
                value.size() == 1 &&
                value.has("requestId") &&
                value.path("requestId").isString()
            ) id = value.path("requestId").asText();
        } catch (RuntimeException failure) {
            // 不记录原始正文或解析器携带的输入片段。
        }
        CoinClaimIdentity.validateRequestId(id);
        return id;
    }
}
