package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.dto.CoinPoolResponse;
import cn.imlaomi.cloud.growth.util.CoinPoolViews;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 在短只读事务中读取全服池，不锁库存，不触发发行或领取。 */
@Service
public class CoinPoolReadService {

    private final CoinPoolDao pools;

    /** 注入普通池查询与数据库时钟 DAO，不依赖钱包、Redis 或远程统计。 */
    public CoinPoolReadService(CoinPoolDao pools) {
        this.pools = pools;
    }

    /** 先取得池快照，再观察数据库时间；跨过发行边界时可明确提示尚未补齐。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CoinPoolResponse read() {
        var pool = pools.find();
        return CoinPoolViews.snapshot(pool, pools.currentTime());
    }
}
