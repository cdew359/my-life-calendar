package cn.imlaomi.cloud.growth.entity;

/**
 * 一笔已提交的白白币流水，对应 growth_coin_transaction；记录入账当时的余额和版本。
 *
 * @param id 服务端生成的流水 UUID
 * @param accountId 所属账号，与 sourceType、sourceReference 共同确定一次业务入账
 * @param walletVersion 本笔完成后的钱包版本，同一账号每个版本仅有一笔流水
 * @param sourceType 固定业务来源，当前只支持成就奖励
 * @param sourceReference 稳定来源键，例如 achievement:first_plan，重试不能重新生成
 * @param delta 本次白白币变动数，当前成就奖励只允许 1 或 2
 * @param balanceAfter 本笔完成后的历史余额，不表示查询时的当前余额
 * @param createdAt 入账时间，Unix 毫秒时间戳，与本次钱包更新时间一致
 */
public record CoinTransactionEntity(
    String id,
    String accountId,
    long walletVersion,
    CoinSource sourceType,
    String sourceReference,
    long delta,
    long balanceAfter,
    long createdAt
) {}
