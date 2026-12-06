package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.AchievementRefreshLimitDao;
import cn.imlaomi.cloud.growth.exception.AchievementRefreshThrottled;
import org.springframework.stereotype.Service;

/** 将原子 Redis 冷却结果转换为业务结果，不把 Redis 故障当成允许刷新。 */
@Service
public class AchievementRefreshRateLimiter {

    private final AchievementRefreshLimitDao limits;

    /** 注入 Redis 访问层，不创建本机锁或本地限流缓存。 */
    public AchievementRefreshRateLimiter(AchievementRefreshLimitDao limits) {
        this.limits = limits;
    }

    /** 每账号五秒最多开始一次刷新，业务失败也不提前释放冷却以避免放大故障。 */
    public void check(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        Long remaining;
        try {
            remaining = limits.acquire(account);
        } catch (RuntimeException failure) {
            throw new ApiException(503, "成就刷新限流服务暂不可用，请稍后重试");
        }
        if (remaining == null || remaining < 0 || remaining > 5000) throw new ApiException(
            503,
            "成就刷新限流服务暂不可用，请稍后重试"
        );
        if (remaining > 0) throw new AchievementRefreshThrottled((remaining + 999) / 1000);
    }
}
