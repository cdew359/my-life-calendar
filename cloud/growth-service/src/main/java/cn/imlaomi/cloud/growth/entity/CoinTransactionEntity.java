package cn.imlaomi.cloud.growth.entity;

/** 一笔已提交的白白币流水，对应 growth_coin_transaction；记录入账当时的余额和版本。 */
public record CoinTransactionEntity(
    /** 服务端生成的流水 UUID，唯一标识一笔余额变动。 */
    String id,
    /** 所属账号，与业务来源类型、来源键共同确定一次业务入账。 */
    String accountId,
    /** 本笔完成后的钱包版本，同一账号每个版本仅有一笔流水。 */
    long walletVersion,
    /** 固定业务来源，用于区分成就奖励与发行池领取。 */
    CoinSource sourceType,
    /** 稳定业务来源键，例如 achievement:first_plan，重试必须保持不变以防重复入账。 */
    String sourceReference,
    /** 本次白白币变动数，成就奖励为 1 或 2，发行池领取为 1。 */
    long delta,
    /** 本笔完成后的历史余额快照，不表示查询时的当前余额。 */
    long balanceAfter,
    /** 入账时间，Unix 毫秒时间戳，与本次钱包更新时间一致。 */
    long createdAt
) {}
