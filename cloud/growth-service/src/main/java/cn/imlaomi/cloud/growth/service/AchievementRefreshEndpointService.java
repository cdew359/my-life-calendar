package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.growth.dto.AchievementRefreshResponse;
import cn.imlaomi.cloud.growth.util.AchievementRefreshRequests;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 公共刷新编排：严格请求校验、分布式限流，然后复用已有的逐项独立事务。 */
@Service
public class AchievementRefreshEndpointService {

    private final AchievementRefreshRateLimiter limiter;
    private final AchievementRefreshService refresh;

    /** 注入限流与真实发奖代理，不复制底层事务和奖励防重逻辑。 */
    public AchievementRefreshEndpointService(
        AchievementRefreshRateLimiter limiter,
        AchievementRefreshService refresh
    ) {
        this.limiter = limiter;
        this.refresh = refresh;
    }

    /** 不开启大事务；格式错误不消耗冷却，限流失败不查询进度或发奖。 */
    @Transactional(propagation = Propagation.NEVER)
    public AchievementRefreshResponse refresh(String account, byte[] body) {
        AchievementRefreshRequests.validate(body);
        limiter.check(account);
        return AchievementRefreshResponse.from(refresh.refresh(account));
    }
}
