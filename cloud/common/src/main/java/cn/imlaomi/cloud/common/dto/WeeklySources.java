package cn.imlaomi.cloud.common.dto;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.AiBridgeTokens;
import java.time.*;
import java.util.List;

/** 只接收周一日期。签名绑定用途、账号和整个日期字符串。 */
public final class WeeklySources {

    public static final String BOOK = "weekly-book",
        DIARY = "weekly-diary";

    public record Group(
        String day,
        String direction,
        String scope,
        String category,
        long cents,
        long entries
    ) {}

    public record Large(String day, String category, long cents, String remark) {}

    public record Money(List<Group> groups, List<Large> largest) {}

    public record Diaries(int current, int previous) {}

    public record Period(String account, LocalDate start) {}

    /** 日期格式与用途在数据提供方独立验证。 */
    public static Period verify(String secret, String purpose, String token, String body) {
        String account = new AiBridgeTokens(secret).verify(token, purpose, body);
        try {
            LocalDate start = LocalDate.parse(body);
            if (
                body.length() != 10 || start.getDayOfWeek() != DayOfWeek.MONDAY
            ) throw new IllegalArgumentException();
            return new Period(account, start);
        } catch (RuntimeException e) {
            throw new ApiException(400, "需要周一日期");
        }
    }
}
