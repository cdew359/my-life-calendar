package cn.imlaomi.cloud.growth.entity;

/** 白白币流水的固定业务来源；后续来源需在明确对应事务契约后扩展。 */
public enum CoinSource {
    /** 成就解锁奖励，当前只允许入账 1 枚或 2 枚，不消耗全服抢币池。 */
    ACHIEVEMENT,
}
