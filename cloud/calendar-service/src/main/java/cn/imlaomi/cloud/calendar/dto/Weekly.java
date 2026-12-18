package cn.imlaomi.cloud.calendar.dto;

import java.time.*;
import java.time.temporal.TemporalAdjusters;

public final class Weekly {

    public enum Kind {
        LIFE,
        WORK,
        FINANCE,
    }

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public record Settings(
        String account,
        boolean enabled,
        LocalDate week,
        long due,
        long revision
    ) {}

    public record Key(String account, LocalDate week, Kind kind) {}

    public record Brief(LocalDate week, Kind kind, String phase, boolean unread) {}

    public record Job(
        String account,
        LocalDate week,
        Kind kind,
        String phase,
        String taskId,
        int attempts,
        String snapshot,
        Long cutoff,
        String contentHash,
        String aiText,
        Long generatedAt,
        String draft,
        String reflection,
        String goal,
        long version,
        boolean unread
    ) {
        /** 所有更新都带账号、周和模板。 */
        public Key key() {
            return new Key(account, week, kind);
        }
    }

    public record Edit(long version, String draft, String reflection, String goal) {}

    public record Summary(String text) {}

    /** 手动生成始终按北京时间所在周计算。 */
    public static LocalDate currentWeek(long now) {
        return Instant.ofEpochMilli(now)
            .atZone(ZONE)
            .toLocalDate()
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** 首次授权从下一次周日开始。 */
    public static LocalDate firstWeek(long now) {
        LocalDate w = currentWeek(now);
        return initial(w) < now ? w.plusWeeks(1) : w;
    }

    /** 每周日晚上九点。 */
    public static long initial(LocalDate w) {
        return w.plusDays(6).atTime(21, 0).atZone(ZONE).toInstant().toEpochMilli();
    }

    /** 周一复核刚结束的一周。 */
    public static long review(LocalDate w) {
        return w.plusWeeks(1).atTime(0, 10).atZone(ZONE).toInstant().toEpochMilli();
    }
}
