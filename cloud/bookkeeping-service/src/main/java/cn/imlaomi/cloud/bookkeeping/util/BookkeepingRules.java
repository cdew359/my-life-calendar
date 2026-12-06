package cn.imlaomi.cloud.bookkeeping.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.HexFormat;

/** 统一规范输入，用同一份规范值执行入账、校验与幂等比对。 */
public final class BookkeepingRules {

    public record Input(
        String type,
        long cents,
        String categoryId,
        LocalDate date,
        String remark,
        /** 家庭或个人收支归属，参与新增指纹。 */
        String scope
    ) {}

    /** 拒绝非固定收支类型。 */
    public static String type(String type) {
        if (!"INCOME".equals(type) && !"EXPENSE".equals(type)) throw new ApiException(
            400,
            "收支类型无效"
        );
        return type;
    }

    /** 新写入必须明确选择归属，旧客户端不能默认为个人。 */
    public static String scope(String value) {
        if (!"FAMILY".equals(value) && !"PERSONAL".equals(value)) throw new ApiException(
            400,
            "请选择家庭或个人收支归属；旧客户端请更新后再保存"
        );
        return value;
    }

    /** 查询允许待分类历史记录，不允许把该状态写入新流水。 */
    public static String scopeFilter(String value) {
        return value == null || "UNCLASSIFIED".equals(value) ? value : scope(value);
    }

    /** 只接受规范 UUID，不允许任意文本作请求或流水身份。 */
    public static String uuid(String value) {
        if (
            value == null ||
            !value.matches(
                "[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}"
            )
        ) throw new ApiException(400, "记录标识无效");
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    /** 严格验证显式业务日期，包括闰年和 MySQL DATE 范围。 */
    public static LocalDate date(String value) {
        try {
            if (
                value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
            ) throw new IllegalArgumentException();
            LocalDate date = LocalDate.parse(value);
            if (
                date.getYear() < 1000 || date.getYear() > 9999
            ) throw new IllegalArgumentException();
            return date;
        } catch (RuntimeException e) {
            throw new ApiException(400, "请选择有效日期");
        }
    }

    /** 验证月份并返回月初，允许年末边界运算。 */
    public static YearMonth month(String value) {
        try {
            if (
                value == null || !value.matches("[0-9]{4}-[0-9]{2}")
            ) throw new IllegalArgumentException();
            YearMonth month = YearMonth.parse(value);
            if (
                month.getYear() < 1000 || month.getYear() > 9999
            ) throw new IllegalArgumentException();
            return month;
        } catch (RuntimeException e) {
            throw new ApiException(400, "请选择有效月份");
        }
    }

    /** MySQL 最后一个合法月份没有可表示的下月日期，由 SQL 省略不再需要的上界。 */
    public static LocalDate nextMonth(YearMonth month) {
        return month.getYear() == 9999 && month.getMonthValue() == 12
            ? null
            : month.plusMonths(1).atDay(1);
    }

    /** 校验乐观锁版本，避免溢出和缺失版本写入。 */
    public static long version(Long value) {
        if (value == null || value < 1 || value == Long.MAX_VALUE) throw new ApiException(
            400,
            "请携带有效记录版本"
        );
        return value;
    }

    /** 使用去除首尾空白后的内容建立规范新增或编辑输入。 */
    public static Input input(
        String type,
        String amount,
        String category,
        String date,
        String remark,
        String scope
    ) {
        String text = remark == null ? "" : remark.strip();
        if (text.length() > 200) throw new ApiException(400, "备注最多200字");
        return new Input(
            type(type),
            BookkeepingAmounts.cents(amount),
            uuid(category),
            date(date),
            text,
            scope(scope)
        );
    }

    /** 计算原始新增输入摘要；前面各字段均不含换行，备注是最后一个字段。 */
    public static String fingerprint(Input input) {
        String canonical =
            "v2\n" +
            input.scope() +
            "\n" +
            input.type() +
            "\n" +
            input.cents() +
            "\n" +
            input.categoryId() +
            "\n" +
            input.date() +
            "\n" +
            input.remark();
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    canonical.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
