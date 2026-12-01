package cn.imlaomi.cloud.bookkeeping.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** 分与元之间的精确转换；业务金额从不使用浮点数。 */
public final class BookkeepingAmounts {

    /** 校验普通十进制正数，禁止科学计数、舍入和超限。 */
    public static long cents(String amount) {
        if (
            amount == null || !amount.matches("(?:0|[1-9][0-9]{0,7})(?:\\.[0-9]{1,2})?")
        ) throw new ApiException(400, "金额须为0.01～99,999,999.99元，最多两位小数");
        long cents = new BigDecimal(amount).movePointRight(2).longValueExact();
        if (cents < 1 || cents > 9999999999L) throw new ApiException(400, "金额超出允许范围");
        return cents;
    }

    /** 以固定两位小数返回单笔金额。 */
    public static String yuan(long cents) {
        return yuan(BigDecimal.valueOf(cents));
    }

    /** 以任意精度处理汇总，保留负结余。 */
    public static String yuan(BigDecimal cents) {
        return cents.movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }
}
