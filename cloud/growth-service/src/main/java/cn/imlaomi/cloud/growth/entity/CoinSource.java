package cn.imlaomi.cloud.growth.entity;

/** 白白币流水的固定业务来源；后续来源需在明确对应事务契约后扩展。 */
public enum CoinSource {
    /** 成就解锁奖励，当前只允许入账 1 枚或 2 枚，不消耗全服抢币池。 */
    ACHIEVEMENT,
    /** 发行池领取来源，仅允许 +1，必须与库存扣减及领取结果在同一事务提交。 */
    POOL_CLAIM,
    /** 商城购买扣款来源；当前仅定义持久化类型，钱包入账 Service 尚未开放该来源。 */
    SHOP_PURCHASE,
}
