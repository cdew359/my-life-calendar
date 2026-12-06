package cn.imlaomi.cloud.growth.exception;

import cn.imlaomi.cloud.common.exception.ApiException;

/** 暂时没有流量名额，与库存耗尽的业务终态区分。 */
public final class CoinClaimThrottled extends ApiException {

    private final long retryAfterSeconds;

    /** 毫秒等待向上取整为 Retry-After 秒数。 */
    public CoinClaimThrottled(long waitMillis) {
        super(429, "领取操作太快，请稍后使用原请求编号重试");
        retryAfterSeconds = Math.max(1, (waitMillis + 999) / 1000);
    }

    /** 返回客户端应等待的秒数，不表示请求已经执行。 */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
