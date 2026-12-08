package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinClaimLimitDao;
import cn.imlaomi.cloud.growth.exception.BadgePurchaseThrottled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 商城 Redis 准入在数据库事务外执行，Redis 故障不降级为本地放行。 */
@Service
public class BadgePurchaseRateLimiter {

    private final CoinClaimLimitDao limits;
    private final int accountLimit, globalLimit;

    /** 复用 Lua 算法，使用商城独立配置与键空间。 */
    public BadgePurchaseRateLimiter(
        CoinClaimLimitDao limits,
        @Value("${growth.shop.purchase.account-per-second:5}") int accountLimit,
        @Value("${growth.shop.purchase.global-per-second:20}") int globalLimit
    ) {
        this.limits = limits;
        this.accountLimit = accountLimit;
        this.globalLimit = globalLimit;
    }

    /** 放行后才进入购买事务；损坏、超时或无返回都不改变业务库存。 */
    @Transactional(propagation = Propagation.NEVER)
    public void check(String account) {
        if (
            accountLimit < 1 || accountLimit > 20000 || globalLimit < 1 || globalLimit > 20000
        ) throw unavailable();
        Long result;
        try {
            result = limits.acquireShop(account, accountLimit, globalLimit);
        } catch (RuntimeException failure) {
            throw unavailable();
        }
        if (result == null || result < 0 || result > 1000) throw unavailable();
        if (result > 0) throw new BadgePurchaseThrottled(result);
    }

    /** 不返回 Redis 参数、正文或连接详情。 */
    private ApiException unavailable() {
        return new ApiException(503, "商城限流服务暂不可用");
    }
}
