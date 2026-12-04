package cn.imlaomi.cloud.common;

import static cn.imlaomi.cloud.common.util.GrowthBridgeTokens.*;
import static org.assertj.core.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** 使用虚构密钥和固定时钟验证成长凭据，不连接服务器或读取环境密钥。 */
class GrowthBridgeTokensTest {

    private static final String SECRET = "test-only-growth-bridge-key-at-least-32-characters";
    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-01T00:00:00Z"),
        ZoneOffset.UTC
    );
    private final GrowthBridgeTokens tokens = new GrowthBridgeTokens(SECRET, CLOCK);

    /** 两种已支持用途均能验证，返回账号仅来自已签名的声明。 */
    @Test
    void issuesAndVerifiesBothAudiences() {
        for (String audience : List.of(CALENDAR_PROGRESS, DIARY_PROGRESS)) {
            String token = tokens.issue("alice_01-2", audience, "{}");
            assertThat(tokens.verify(token, audience, "{}")).isEqualTo("alice_01-2");
        }
    }

    /** 载荷被替换或签名首字节被改动后均不能冒充原账号。 */
    @Test
    void rejectsTamperedAccountAndSignature() {
        String[] parts = tokens.issue("alice", CALENDAR_PROGRESS, "{}").split("\\.");
        String alteredPayload = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8)
                    .replace("alice", "bob")
                    .getBytes(StandardCharsets.UTF_8)
            );
        assertDenied(alteredPayload + "." + parts[1], CALENDAR_PROGRESS, "{}");
        String alteredSignature = (parts[1].startsWith("A") ? "B" : "A") + parts[1].substring(1);
        assertDenied(parts[0] + "." + alteredSignature, CALENDAR_PROGRESS, "{}");
    }

    /** 凭据不能换用途、替换正文、重新排版正文或使用另一份密钥。 */
    @Test
    void bindsAudienceBodyAndSecret() {
        String token = tokens.issue("alice", CALENDAR_PROGRESS, "{}");
        assertDenied(token, DIARY_PROGRESS, "{}");
        assertDenied(token, CALENDAR_PROGRESS, "{ }");
        assertDenied(token, CALENDAR_PROGRESS, "{\"accountId\":\"bob\"}");
        assertThatThrownBy(() ->
            new GrowthBridgeTokens(SECRET + "x", CLOCK).verify(token, CALENDAR_PROGRESS, "{}")
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(403)
        );
    }

    /** 不等待真实时间，验证签发恰好 30 秒，并在到期瞬间拒绝。 */
    @Test
    void expiresExactlyThirtySecondsAfterIssuance() {
        String token = tokens.issue("alice", CALENDAR_PROGRESS, "{}");
        var before = new GrowthBridgeTokens(SECRET, Clock.offset(CLOCK, Duration.ofMillis(29999)));
        assertThat(before.verify(token, CALENDAR_PROGRESS, "{}")).isEqualTo("alice");
        var atDeadline = new GrowthBridgeTokens(
            SECRET,
            Clock.offset(CLOCK, Duration.ofSeconds(30))
        );
        assertThatThrownBy(() ->
            atDeadline.verify(token, CALENDAR_PROGRESS, "{}")
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(403)
        );
    }

    /** 独立构造 HMAC 样本，验证最大剩余有效期边界与极端时间值安全拒绝。 */
    @Test
    void verifiesIndependentSamplesAndBoundsRemainingLifetime() throws Exception {
        String valid = signedClaims(claims("alice", CLOCK.millis() + 60000));
        assertThat(tokens.verify(valid, CALENDAR_PROGRESS, "{}")).isEqualTo("alice");
        for (long expires : new long[] {
            CLOCK.millis(),
            CLOCK.millis() - 1,
            CLOCK.millis() + 60001,
            Long.MIN_VALUE,
            Long.MAX_VALUE,
        }) {
            assertDenied(signedClaims(claims("alice", expires)), CALENDAR_PROGRESS, "{}");
        }
    }

    /** 正确签名也不能绕过账号格式、声明完整性及 JSON 严格解析。 */
    @Test
    void rejectsInvalidSignedClaims() throws Exception {
        String valid = claims("alice", CLOCK.millis() + 30000);
        for (String account : List.of("", "a/b", "中文", "a".repeat(49))) {
            assertDenied(
                signedClaims(claims(account, CLOCK.millis() + 30000)),
                CALENDAR_PROGRESS,
                "{}"
            );
        }
        for (String body : List.of(
            "null",
            "{}",
            "not-json",
            valid + " {}",
            valid.replace("\"alice\"", "null"),
            valid.replace(CALENDAR_PROGRESS, "ai-events"),
            valid.replace("\"expires\":" + (CLOCK.millis() + 30000), "\"expires\":null"),
            valid.replace(
                "\"expires\":" + (CLOCK.millis() + 30000),
                "\"expires\":\"" + (CLOCK.millis() + 30000) + "\""
            ),
            valid.replace("\"digest\":\"", "\"digest\":\"x"),
            valid.substring(0, valid.length() - 1) + ",\"extra\":1}"
        )) {
            assertDenied(signedClaims(body), CALENDAR_PROGRESS, "{}");
        }
    }

    /** 缺失、多段、非法编码、非 ASCII 及过长凭据均返回稳定的鉴权失败。 */
    @Test
    void rejectsMalformedTokensAndInvalidVerificationArguments() {
        assertDenied(null, CALENDAR_PROGRESS, "{}");
        for (String token : List.of(
            "",
            "a",
            ".",
            "a.",
            ".b",
            "a.b.c",
            "AA.A",
            "%%.AA",
            "中文.AA",
            "x".repeat(2049)
        )) {
            assertDenied(token, CALENDAR_PROGRESS, "{}");
        }
        String valid = tokens.issue("alice", CALENDAR_PROGRESS, "{}");
        assertDenied(valid, "other-service", "{}");
        assertDenied(valid, null, "{}");
        assertDenied(valid, CALENDAR_PROGRESS, null);
    }

    /** 配置缺失、过短或纯空白时，签发和验证都明确返回 503。 */
    @Test
    void enforcesSecretConfigurationBoundary() {
        assertMissingSecret(null);
        for (String secret : List.of("", "x".repeat(31), " ".repeat(32)))
            assertMissingSecret(secret);
        var minimum = new GrowthBridgeTokens("x".repeat(32), CLOCK);
        assertThat(
            minimum.verify(minimum.issue("alice", CALENDAR_PROGRESS, "{}"), CALENDAR_PROGRESS, "{}")
        ).isEqualTo("alice");
    }

    /** 可信调用方传入非法账号、未知用途或空正文时不签发凭据。 */
    @Test
    void refusesInvalidIssuanceArguments() {
        assertThatThrownBy(() ->
            tokens.issue(null, CALENDAR_PROGRESS, "{}")
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(503)
        );
        assertThatThrownBy(() ->
            tokens.issue("alice", "other-service", "{}")
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(503)
        );
        assertThatThrownBy(() ->
            tokens.issue("alice", CALENDAR_PROGRESS, null)
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(503)
        );
    }

    /** 断言外部非法凭据统一返回 403，不暴露异常细节或原始输入。 */
    private void assertDenied(String token, String audience, String body) {
        assertThatThrownBy(() -> tokens.verify(token, audience, body)).isInstanceOfSatisfying(
            ApiException.class,
            failure -> {
                assertThat(failure.status).isEqualTo(403);
                assertThat(failure.getMessage()).isEqualTo("成长内部鉴权失败");
            }
        );
    }

    /** 验证缺失密钥没有自动回退到其他业务的密钥或免鉴权模式。 */
    private void assertMissingSecret(String secret) {
        var unavailable = new GrowthBridgeTokens(secret, CLOCK);
        assertThatThrownBy(() ->
            unavailable.issue("alice", CALENDAR_PROGRESS, "{}")
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(503)
        );
        assertThatThrownBy(() ->
            unavailable.verify("invalid", CALENDAR_PROGRESS, "{}")
        ).isInstanceOfSatisfying(ApiException.class, failure ->
            assertThat(failure.status).isEqualTo(503)
        );
    }

    /** 直接拼装协议样本，不使用生产工具的 Claims 或签发方法。 */
    private String claims(String account, long expires) throws Exception {
        String digest = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest("{}".getBytes(StandardCharsets.UTF_8))
        );
        return (
            "{\"account\":\"" +
            account +
            "\",\"audience\":\"" +
            CALENDAR_PROGRESS +
            "\",\"expires\":" +
            expires +
            ",\"digest\":\"" +
            digest +
            "\"}"
        );
    }

    /** 用 JDK HMAC 对独立 JSON 样本签名，验证协议互通及恶意声明边界。 */
    private String signedClaims(String claims) throws Exception {
        String payload = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(claims.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return (
            payload +
            "." +
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII)))
        );
    }
}
