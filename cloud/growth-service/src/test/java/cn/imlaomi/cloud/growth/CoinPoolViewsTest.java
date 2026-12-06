package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.entity.CoinPoolEntity;
import cn.imlaomi.cloud.growth.util.CoinPoolViews;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 确定性验证北京时间发行边界，不依赖真实日期、系统时区或等待。 */
class CoinPoolViewsTest {

    private static final LocalDate START = LocalDate.of(2026, 12, 6);

    /** 首发前一分钟不算漏发，严格到 07:00 才变为待补发。 */
    @Test
    void distinguishesBeforeAtAndAfterFirstRelease() {
        var pool = pool(START, null, 0, 0);
        var before = CoinPoolViews.snapshot(pool, time("2026-12-06T06:59:59+08:00"));
        assertTrue(before.issuanceCaughtUp());
        assertNull(before.issuedThrough());
        assertEquals(time("2026-12-06T07:00:00+08:00").toEpochMilli(), before.nextReleaseAt());
        for (String timestamp : List.of("2026-12-06T07:00:00+08:00", "2026-12-06T07:00:01+08:00")) {
            var result = CoinPoolViews.snapshot(pool, time(timestamp));
            assertFalse(result.issuanceCaughtUp());
            assertEquals(time("2026-12-07T07:00:00+08:00").toEpochMilli(), result.nextReleaseAt());
            assertEquals(time(timestamp).toEpochMilli(), result.observedAt());
        }
    }

    /** 尚未到上线日时不追溯发行，下一次发行就是上线当天 07:00。 */
    @Test
    void waitsUntilStartDateWithoutInventingEarlierIssuance() {
        var result = CoinPoolViews.snapshot(
            pool(START, null, 0, 0),
            time("2026-12-01T09:00:00+08:00")
        );
        assertTrue(result.issuanceCaughtUp());
        assertEquals(time("2026-12-06T07:00:00+08:00").toEpochMilli(), result.nextReleaseAt());
    }

    /** 跨年时，07:00 前只要求补到前一天，边界后要求补齐当天。 */
    @Test
    void handlesYearBoundaryAndReturnsDecimalCounts() {
        var start = LocalDate.of(2026, 12, 31);
        var row = pool(start, start, 1, 1);
        var before = CoinPoolViews.snapshot(row, time("2027-01-01T06:59:59+08:00"));
        assertTrue(before.issuanceCaughtUp());
        assertEquals("0", before.available());
        assertEquals("1", before.totalIssued());
        assertEquals("1", before.totalClaimed());
        var after = CoinPoolViews.snapshot(row, time("2027-01-01T07:00:00+08:00"));
        assertFalse(after.issuanceCaughtUp());
        assertEquals(time("2027-01-02T07:00:00+08:00").toEpochMilli(), after.nextReleaseAt());
    }

    /** 闰年跨月仍按连续日期累计，零库存与是否补齐是两个独立状态。 */
    @Test
    void handlesLeapDayWithCaughtUpEmptyPool() {
        var start = LocalDate.of(2028, 2, 28);
        var result = CoinPoolViews.snapshot(
            pool(start, LocalDate.of(2028, 3, 1), 3, 3),
            time("2028-03-01T08:00:00+08:00")
        );
        assertTrue(result.issuanceCaughtUp());
        assertEquals("0", result.available());
        assertEquals("3", result.totalIssued());
        assertEquals(time("2028-03-02T07:00:00+08:00").toEpochMilli(), result.nextReleaseAt());
    }

    /** 多天未补齐但仍有历史库存时，保留真实库存并标记补发未完成。 */
    @Test
    void keepsAccumulatedInventoryWhileCatchupIsPending() {
        var result = CoinPoolViews.snapshot(
            pool(START, START.plusDays(1), 2, 0),
            time("2026-12-20T12:00:00+08:00")
        );
        assertEquals("2", result.available());
        assertFalse(result.issuanceCaughtUp());
        assertEquals(START.plusDays(1), result.issuedThrough());
    }

    /** UTC 表达的同一时刻仍使用北京时间判断，不把 UTC 日期当发行日期。 */
    @Test
    void usesBeijingTimeForUtcInstant() {
        var result = CoinPoolViews.snapshot(
            pool(START, null, 0, 0),
            Instant.parse("2026-12-05T23:00:00Z")
        );
        assertFalse(result.issuanceCaughtUp());
        assertEquals(Instant.parse("2026-12-06T23:00:00Z").toEpochMilli(), result.nextReleaseAt());
    }

    /** 缺池、缺时钟及损坏日期/计数明确失败，不自动修复成零库存。 */
    @Test
    void refusesMissingAndInconsistentSnapshots() {
        Instant now = time("2026-12-06T08:00:00+08:00");
        assertUnavailable(() -> CoinPoolViews.snapshot(null, now));
        assertUnavailable(() -> CoinPoolViews.snapshot(pool(START, null, 0, 0), null));
        for (var invalid : List.of(
            pool(START, null, 1, 0),
            pool(START, START.minusDays(1), 1, 0),
            pool(START, START.plusDays(1), 2, 0),
            pool(START, START, 2, 0),
            pool(START, START, 1, 2),
            pool(START, START, -1, 0),
            new CoinPoolEntity("other", START, null, 0, 0, 0, 0, 1, 1),
            new CoinPoolEntity("daily", null, null, 0, 0, 0, 0, 1, 1),
            new CoinPoolEntity("daily", START, START, 1, 0, 0, 0, 1, 1),
            new CoinPoolEntity("daily", START, null, 0, 0, 0, -1, 1, 1),
            new CoinPoolEntity("daily", START, null, 0, 0, 0, 0, 2, 1),
            new CoinPoolEntity("daily", START, null, 0, 0, 0, 0, 0, 1)
        ))
            assertUnavailable(() -> CoinPoolViews.snapshot(invalid, now));
        assertUnavailable(() -> CoinPoolViews.snapshot(pool(START, null, 0, 0), Instant.EPOCH));
    }

    /** 构造明确的池快照，不调用 DAO 或提前实现发行服务。 */
    private CoinPoolEntity pool(LocalDate start, LocalDate through, long issued, long claimed) {
        return new CoinPoolEntity(
            "daily",
            start,
            through,
            issued,
            claimed,
            issued - claimed,
            0,
            1,
            1
        );
    }

    /** 将带偏移量的固定时间转换成绝对时刻。 */
    private Instant time(String value) {
        return OffsetDateTime.parse(value).toInstant();
    }

    /** 确认损坏状态只返回明确 503，不泄露内部数据。 */
    private void assertUnavailable(org.junit.jupiter.api.function.Executable operation) {
        assertEquals(503, assertThrows(ApiException.class, operation).status);
    }
}
