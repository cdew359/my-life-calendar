package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 严格解析请求并计算稳定身份，在任何限流或写库之前拒绝客户端越权字段。 */
public final class BadgeShopRequests {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .build();

    /** 工具类无实例。 */
    private BadgeShopRequests() {}

    /** 公共业务账号只能取鉴权上下文；此校验不代替登录。 */
    public static void account(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
    }

    /** 请求 ID 必须是标准小写 UUID。 */
    public static void requestId(String id) {
        if (!CoinClaimIdentity.isUuid(id)) throw invalid();
    }

    /** 稳定商品编码不接受空白、路径、脚本或 SQL 片段。 */
    public static boolean isCode(String code) {
        return code != null && code.matches("[a-z][a-z0-9_-]{0,47}");
    }

    /** 分页上限和游标在 DAO 调用之前校验。 */
    public static void page(String after, int size) {
        if ((after != null && !isCode(after)) || size < 1 || size > 100) throw invalid();
    }

    /** 解析三个且仅三个字段，版本禁止浮点、科学计数和隐式数字转换。 */
    public static PurchaseCommand purchase(byte[] body) {
        var value = object(body);
        if (
            value.size() != 3 ||
            !value.has("requestId") ||
            !value.has("badgeCode") ||
            !value.has("expectedDefinitionVersion") ||
            !value.path("requestId").isString() ||
            !value.path("badgeCode").isString()
        ) throw invalid();
        var command = new PurchaseCommand(
            value.path("requestId").asText(),
            value.path("badgeCode").asText(),
            version(value.path("expectedDefinitionVersion"), false)
        );
        validate(command);
        return command;
    }

    /** 校验内部调用，不能绕开 HTTP 解析传入非法业务命令。 */
    public static void validate(PurchaseCommand command) {
        if (
            command == null ||
            !isCode(command.badgeCode()) ||
            command.expectedDefinitionVersion() < 1
        ) throw invalid();
        requestId(command.requestId());
    }

    /** 展示取消必须显式传 null，缺字段不解释为取消。 */
    public static DisplayCommand display(byte[] body) {
        var value = object(body);
        if (
            value.size() != 2 ||
            !value.has("badgeCode") ||
            !value.has("expectedVersion") ||
            (!value.path("badgeCode").isNull() && !value.path("badgeCode").isString())
        ) throw invalid();
        String code = value.path("badgeCode").isNull() ? null : value.path("badgeCode").asText();
        var command = new DisplayCommand(code, version(value.path("expectedVersion"), true));
        validate(command);
        return command;
    }

    /** 业务内部也必须遵守非负版本和合法商品编码。 */
    public static void validate(DisplayCommand command) {
        if (
            command == null ||
            command.expectedVersion() < 0 ||
            (command.badgeCode() != null && !isCode(command.badgeCode()))
        ) throw invalid();
    }

    /** 规范文本包含协议、商品、预期配置和固定数量，不由客户端提供摘要。 */
    public static String fingerprint(PurchaseCommand command) {
        validate(command);
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    (
                        "v1:SHOP_PURCHASE:" +
                        command.badgeCode() +
                        ":" +
                        command.expectedDefinitionVersion() +
                        ":1"
                    ).getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    /** 原 UUID 绑定固定商城流水来源，重试不生成新的来源。 */
    public static String reference(String id) {
        requestId(id);
        return "shop-purchase:" + id;
    }

    /** 只接受 1KB 内单对象，拒绝重复键、尾随正文和无效 JSON，不记录原文。 */
    private static JsonNode object(byte[] body) {
        if (body != null && body.length > 1024) throw new ApiException(413, "商城请求数据过大");
        try {
            var value = body == null || body.length == 0 ? null : JSON.readTree(body);
            if (value != null && value.isObject()) return value;
        } catch (RuntimeException failure) {
            // 解析器异常可能包含输入片段，不输出到日志。
        }
        throw invalid();
    }

    /** 仅接受范围内的规范十进制字符串。 */
    private static long version(JsonNode value, boolean allowZero) {
        if (
            !value.isString() ||
            !value.asText().matches(allowZero ? "0|[1-9][0-9]{0,18}" : "[1-9][0-9]{0,18}")
        ) throw invalid();
        try {
            return Long.parseLong(value.asText());
        } catch (NumberFormatException failure) {
            throw invalid();
        }
    }

    /** 错误不回显输入。 */
    public static ApiException invalid() {
        return new ApiException(400, "商城请求参数无效");
    }
}
