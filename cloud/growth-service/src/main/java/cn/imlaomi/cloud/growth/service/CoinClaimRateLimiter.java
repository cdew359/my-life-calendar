package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinClaimLimitDao;
import cn.imlaomi.cloud.growth.exception.CoinClaimThrottled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 新请求在数据库事务外取得共享流量资格，故障不绕过 Redis 放行。 */
@Service
public class CoinClaimRateLimiter {

    private final CoinClaimLimitDao limits;
    private final int accountLimit;
    private final int globalLimit;

    /** 注入 Lua DAO 与有限流量阈值，阈值不等于用户每天可领次数。 */
    public CoinClaimRateLimiter(
        CoinClaimLimitDao limits,
        @Value("${growth.coin.claim.account-per-second:5}") int accountLimit,
        @Value("${growth.coin.claim.global-per-second:20}") int globalLimit
    ) {
        this.limits = limits;
        this.accountLimit = accountLimit;
        this.globalLimit = globalLimit;
    }

    /** Redis 超时、无返回、损坏键或非法阈值均 503；命中窗口返回 429。 */
    @Transactional(propagation = Propagation.NEVER)
    public void check(String account) {
        if (
            accountLimit < 1 || accountLimit > 20000 || globalLimit < 1 || globalLimit > 20000
        ) throw unavailable();
        Long result;
        try {
            result = limits.acquire(account, accountLimit, globalLimit);
        } catch (RuntimeException failure) {
            throw unavailable();
        }
        if (result == null || result < 0 || result > 1000) throw unavailable();
        if (result > 0) throw new CoinClaimThrottled(result);
    }

    /** 依赖故障不返回无库存，也不在本机建立替代限流器。 */
    private ApiException unavailable() {
        return new ApiException(503, "白白币领取限流服务暂不可用");
    }
}
