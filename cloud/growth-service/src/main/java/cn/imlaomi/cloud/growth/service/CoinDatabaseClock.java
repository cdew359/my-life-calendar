package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** 发行日只依据数据库时刻，测试可替换时钟而不等待真实 07:00。 */
@Service
public class CoinDatabaseClock {

    private final CoinPoolDao pools;

    /** 注入数据库时钟查询，不依赖服务器 JVM 时区。 */
    public CoinDatabaseClock(CoinPoolDao pools) {
        this.pools = pools;
    }

    /** 每次重新读取数据库当前时刻，损坏时间明确失败。 */
    public Instant now() {
        var now = pools.currentTime();
        if (now == null || now.toEpochMilli() <= 0) throw new ApiException(
            503,
            "白白币数据库时间暂不可用"
        );
        return now;
    }
}
