package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinIssueDao;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.entity.CoinIssueEntity;
import cn.imlaomi.cloud.growth.util.CoinPoolViews;
import cn.imlaomi.cloud.growth.util.GrowthTransactions;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 发行只锁全服池，日期凭据与库存增加同事务，不申请用户钱包锁。 */
@Service
public class CoinIssuanceService {

    private final CoinPoolDao pools;
    private final CoinIssueDao issues;
    private final CoinDatabaseClock clock;
    private final DataSource source;

    /** 注入同库 DAO、数据库时钟及连接事务核对依赖。 */
    public CoinIssuanceService(
        CoinPoolDao pools,
        CoinIssueDao issues,
        CoinDatabaseClock clock,
        DataSource source
    ) {
        this.pools = pools;
        this.issues = issues;
        this.clock = clock;
        this.source = source;
    }

    /** 最多连续补发 31 天；返回是否已补齐本次观测的到期日期，缺池不重建。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean issueBatch() {
        GrowthTransactions.requireWritableReadCommitted(source);
        var pool = pools.findForUpdate();
        var now = clock.now();
        var view = CoinPoolViews.snapshot(pool, now);
        if (view.issuanceCaughtUp()) return true;
        if (now.toEpochMilli() < pool.updatedAt()) throw new ApiException(
            503,
            "发行池时间异常，请稍后重试"
        );
        var local = now.atZone(ZoneId.of("Asia/Shanghai"));
        var due = local.toLocalTime().isBefore(LocalTime.of(7, 0))
            ? local.toLocalDate().minusDays(1)
            : local.toLocalDate();
        var first =
            pool.issuedThrough() == null
                ? pool.issuanceStartDate()
                : pool.issuedThrough().plusDays(1);
        var through = first.plusDays(30).isBefore(due) ? first.plusDays(30) : due;
        long amount = ChronoUnit.DAYS.between(first, through) + 1;
        for (var day = first; !day.isAfter(through); day = day.plusDays(1)) {
            if (
                issues.insert(new CoinIssueEntity("daily", day, 1, now.toEpochMilli())) != 1
            ) throw new ApiException(503, "白白币发行凭据写入失败");
        }
        if (
            pools.recordIssues(pool.version(), through, amount, now.toEpochMilli()) != 1
        ) throw new ApiException(503, "白白币发行状态异常");
        return through.equals(due);
    }
}
