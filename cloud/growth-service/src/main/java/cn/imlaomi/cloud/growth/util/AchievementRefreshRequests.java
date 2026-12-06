package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 刷新请求只允许空 JSON 对象，客户端不能自报账号、数量或奖励。 */
public final class AchievementRefreshRequests {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    /** 工具类不创建实例。 */
    private AchievementRefreshRequests() {}

    /** 在调用限流或任何奖励业务之前严格验证请求格式和大小。 */
    public static void validate(byte[] body) {
        if (body == null || body.length == 0) throw new ApiException(
            400,
            "刷新请求必须为空 JSON 对象"
        );
        if (body.length > 1024) throw new ApiException(413, "刷新请求数据过大");
        try {
            var value = JSON.readTree(body);
            if (value != null && value.isObject() && value.isEmpty()) return;
        } catch (RuntimeException failure) {
            // 不记录原始正文或解析错误中的输入片段。
        }
        throw new ApiException(400, "刷新请求必须为空 JSON 对象");
    }
}
