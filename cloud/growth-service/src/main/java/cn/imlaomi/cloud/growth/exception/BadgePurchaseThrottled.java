package cn.imlaomi.cloud.growth.exception;

import cn.imlaomi.cloud.common.exception.ApiException;

/** 商城入口流量受限，未执行购买，不能解释为售罄。 */
public final class BadgePurchaseThrottled extends ApiException {

    private final long retryAfterSeconds;

    /** 将一秒窗口内剩余毫秒转换为响应头等待秒数。 */
    public BadgePurchaseThrottled(long millis) {
        super(429, "购买操作太快，请稍后使用原请求编号重试");
        retryAfterSeconds = Math.max(1, (millis + 999) / 1000);
    }

    /** 等待结束不代表业务已执行，仍使用原请求 ID。 */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
