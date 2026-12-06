package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 查询和未来领取写入口共用的固定请求身份，不接受客户端自报来源或指纹。 */
public final class CoinClaimIdentity {

    private static final String FINGERPRINT = createFingerprint();

    /** 工具类不创建实例。 */
    private CoinClaimIdentity() {}

    /** 路径请求 ID 必须是标准小写 UUID，不做截断、去空格或大小写改写。 */
    public static void validateRequestId(String requestId) {
        if (!isUuid(requestId)) throw new ApiException(400, "领取请求编号必须为标准小写 UUID");
    }

    /** 校验持久化的 UUID 形态，不把短写法或大写值视为同一请求。 */
    public static boolean isUuid(String value) {
        return (
            value != null &&
            value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        );
    }

    /** 返回固定版本、业务类型和一枚数量对应的服务端摘要。 */
    public static String fingerprint() {
        return FINGERPRINT;
    }

    /** 将原请求 ID 绑定到稳定流水来源键，重试不能重新生成。 */
    public static String reference(String requestId) {
        validateRequestId(requestId);
        return "coin-claim:" + requestId;
    }

    /** 只对公开固定协议文本计算一次 SHA-256，不读取账号、密钥或原始用户输入。 */
    private static String createFingerprint() {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    "v1:COIN_CLAIM:1".getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }
}
