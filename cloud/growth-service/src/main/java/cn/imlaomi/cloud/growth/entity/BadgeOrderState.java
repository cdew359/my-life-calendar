package cn.imlaomi.cloud.growth.entity;

/** 商城永久请求结果，未查到记录的 UNKNOWN 仅用于未来公开响应。 */
public enum BadgeOrderState {
    /** 已扣款并授予徽章。 */ SUCCEEDED,
    /** 全服唯一库存已经售罄。 */ SOLD_OUT,
    /** 受理本次购买时余额不足，不能用同一请求在充值后再扣款。 */ INSUFFICIENT_BALANCE,
    /** 商品未上架，不能使用同一失败请求在重新上架后购买。 */ UNAVAILABLE,
    /** 客户端确认的商品配置已经改变，需要重新确认并使用新请求。 */ PRODUCT_CHANGED,
}
