package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.CoinSource;

/**
 * 事务内入账方法的业务结果；真正提交仍取决于外层事务，未来 HTTP 响应需另行转换数值。
 *
 * @param transactionId 对应的原流水 UUID，重复入账返回同一值
 * @param sourceType 原流水的固定业务来源
 * @param sourceReference 原流水的稳定来源键
 * @param delta 原流水的变动枚数
 * @param balanceAfter 原流水入账后的历史余额，不随后续奖励变化
 * @param walletVersion 原流水对应的钱包版本
 * @param createdAt 原流水的入账时间，Unix 毫秒时间戳
 * @param replayed 是否命中已有流水，为 true 时不新增余额、版本或流水
 */
public record WalletPostingResult(
    String transactionId,
    CoinSource sourceType,
    String sourceReference,
    long delta,
    long balanceAfter,
    long walletVersion,
    long createdAt,
    boolean replayed
) {}
