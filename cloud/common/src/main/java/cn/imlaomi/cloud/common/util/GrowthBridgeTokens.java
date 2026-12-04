package cn.imlaomi.cloud.common.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** 成长内部只读统计的短期身份凭据；不承担奖励防重或用户登录鉴权。 */
public final class GrowthBridgeTokens {

    public static final String HEADER = "X-Growth-Bridge-Token";
    public static final String CALENDAR_PROGRESS = "growth-calendar-progress";
    public static final String DIARY_PROGRESS = "growth-diary-progress";

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .build();
    private final String secret;
    private final Clock clock;

    /** 签名覆盖的最小声明；原始正文仅保存摘要，不放入凭据。 */
    private record Claims(String account, String audience, Long expires, String digest) {}

    /** 保存调用方从 GROWTH_BRIDGE_SECRET 取得的专属密钥，使用真实 UTC 时钟。 */
    public GrowthBridgeTokens(String secret) {
        this(secret, Clock.systemUTC());
    }

    /** 注入时钟以便确定性验证过期边界；不读取或替换任何环境变量。 */
    public GrowthBridgeTokens(String secret, Clock clock) {
        this.secret = secret;
        this.clock = Objects.requireNonNull(clock);
    }

    /** 为已鉴权账号签发 30 秒有效的凭据，绑定指定统计用途与原始正文。 */
    public String issue(String account, String audience, String body) {
        requireSecret();
        try {
            if (
                !validAccount(account) || !validAudience(audience) || body == null
            ) throw new IllegalArgumentException();
            String payload = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                    JSON.writeValueAsBytes(
                        new Claims(
                            account,
                            audience,
                            Math.addExact(clock.millis(), 30000),
                            digest(body)
                        )
                    )
                );
            return (
                payload +
                "." +
                Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payload))
            );
        } catch (Exception failure) {
            throw new ApiException(503, "成长内部凭据签发暂不可用");
        }
    }

    /** 验证签名、账号格式、用途、正文及有效期，只返回已验证的账号。 */
    public String verify(String token, String audience, String body) {
        requireSecret();
        try {
            if (
                token == null || token.length() > 2048 || !validAudience(audience) || body == null
            ) throw new IllegalArgumentException();
            String[] parts = token.split("\\.", -1);
            if (
                parts.length != 2 ||
                !parts[0].matches("[A-Za-z0-9_-]+") ||
                !parts[1].matches("[A-Za-z0-9_-]+") ||
                !MessageDigest.isEqual(sign(parts[0]), Base64.getUrlDecoder().decode(parts[1]))
            ) throw new IllegalArgumentException();
            Claims claims = JSON.readValue(Base64.getUrlDecoder().decode(parts[0]), Claims.class);
            if (
                claims == null ||
                !validAccount(claims.account()) ||
                !audience.equals(claims.audience()) ||
                claims.expires() == null ||
                claims.digest() == null ||
                !claims.digest().matches("[a-f0-9]{64}")
            ) throw new IllegalArgumentException();
            long remaining = Math.subtractExact(claims.expires(), clock.millis());
            if (
                remaining <= 0 ||
                remaining > 60000 ||
                !MessageDigest.isEqual(
                    digest(body).getBytes(StandardCharsets.US_ASCII),
                    claims.digest().getBytes(StandardCharsets.US_ASCII)
                )
            ) throw new IllegalArgumentException();
            return claims.account();
        } catch (Exception failure) {
            throw new ApiException(403, "成长内部鉴权失败");
        }
    }

    /** 缺失、过短或纯空白密钥时明确不可用，不降级到免鉴权。 */
    private void requireSecret() {
        if (secret == null || secret.length() < 32 || secret.isBlank()) throw new ApiException(
            503,
            "成长内部鉴权尚未配置"
        );
    }

    /** 只接受现有账号协议允许的稳定 ASCII 标识，不查询账号数据库。 */
    private static boolean validAccount(String account) {
        return account != null && account.matches("[A-Za-z0-9_-]{1,48}");
    }

    /** 限定两种成长统计用途，避免内部凭据被当作任意服务通行证。 */
    private static boolean validAudience(String audience) {
        return CALENDAR_PROGRESS.equals(audience) || DIARY_PROGRESS.equals(audience);
    }

    /** 对原始 UTF-8 正文取 SHA-256，空格或换行变化同样会改变摘要。 */
    private static String digest(String body) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8))
        );
    }

    /** 每次使用独立 Mac 实例对完整 ASCII 载荷签名，避免共享非线程安全实例。 */
    private byte[] sign(String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII));
    }
}
