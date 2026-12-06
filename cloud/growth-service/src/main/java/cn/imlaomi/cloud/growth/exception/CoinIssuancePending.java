package cn.imlaomi.cloud.growth.exception;

import cn.imlaomi.cloud.common.exception.ApiException;

/** 只在领取写入前发现到期日期未补齐时抛出，允许事务外有限补发。 */
public final class CoinIssuancePending extends ApiException {

    /** 表示补发未完成，不代表库存抢空或未知事务已经失败。 */
    public CoinIssuancePending() {
        super(503, "白白币正在补发，请保留原请求编号后重试");
    }
}
