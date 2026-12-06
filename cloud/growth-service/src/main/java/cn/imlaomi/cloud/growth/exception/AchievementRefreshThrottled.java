package cn.imlaomi.cloud.growth.exception;

import cn.imlaomi.cloud.common.exception.ApiException;

/** 保留刷新冷却剩余秒数，供 HTTP 层设置标准 Retry-After。 */
public class AchievementRefreshThrottled extends ApiException {

    private final long retryAfterSeconds;

    /** 记录明确的限流结果，不把它当成账号失效或发奖失败。 */
    public AchievementRefreshThrottled(long retryAfterSeconds) {
        super(429, "操作太频繁，请稍后刷新成就");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** 返回向上取整的等待秒数。 */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
