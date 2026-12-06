package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.CoinPoolResponse;
import cn.imlaomi.cloud.growth.entity.CoinPoolEntity;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** 仅转换已读取的池与数据库时间，不访问存储或依赖机器默认时区。 */
public final class CoinPoolViews {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final LocalTime RELEASE_TIME = LocalTime.of(7, 0);

    /** 工具类不需要实例。 */
    private CoinPoolViews() {}

    /** 校验池的基本守恒和日期关系，再计算补发状态及未来发行时刻。 */
    public static CoinPoolResponse snapshot(CoinPoolEntity pool, Instant observed) {
        if (
            pool == null ||
            observed == null ||
            observed.toEpochMilli() <= 0 ||
            !"daily".equals(pool.poolId()) ||
            pool.issuanceStartDate() == null ||
            pool.totalIssued() < 0 ||
            pool.totalClaimed() < 0 ||
            pool.totalClaimed() > pool.totalIssued() ||
            pool.available() != pool.totalIssued() - pool.totalClaimed() ||
            pool.version() < 0 ||
            pool.createdAt() <= 0 ||
            pool.updatedAt() < pool.createdAt()
        ) throw unavailable();

        var local = observed.atZone(BEIJING);
        var due = local.toLocalTime().isBefore(RELEASE_TIME)
            ? local.toLocalDate().minusDays(1)
            : local.toLocalDate();
        var through = pool.issuedThrough();
        if (through == null) {
            if (pool.totalIssued() != 0) throw unavailable();
        } else if (
            through.isBefore(pool.issuanceStartDate()) ||
            through.isAfter(due) ||
            pool.totalIssued() != ChronoUnit.DAYS.between(pool.issuanceStartDate(), through) + 1
        ) throw unavailable();

        boolean caughtUp = due.isBefore(pool.issuanceStartDate()) || due.equals(through);
        var nextDate = due.plusDays(1);
        if (nextDate.isBefore(pool.issuanceStartDate())) nextDate = pool.issuanceStartDate();
        long next = nextDate.atTime(RELEASE_TIME).atZone(BEIJING).toInstant().toEpochMilli();
        return new CoinPoolResponse(
            Long.toString(pool.available()),
            Long.toString(pool.totalIssued()),
            Long.toString(pool.totalClaimed()),
            through,
            next,
            caughtUp,
            observed.toEpochMilli()
        );
    }

    /** 缺池或损坏快照明确不可用，不自动初始化、补发或清洗计数。 */
    private static ApiException unavailable() {
        return new ApiException(503, "白白币发行池暂不可用，请稍后重试");
    }
}
