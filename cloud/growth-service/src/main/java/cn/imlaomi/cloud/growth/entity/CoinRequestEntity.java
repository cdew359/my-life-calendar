package cn.imlaomi.cloud.growth.entity;

/** 不可变领取终态；SOLD_OUT 的流水、余额及版本必须为空。 */
public record CoinRequestEntity(
    /** 领取账号，与请求编号组成联合主键，隔离不同用户的请求。 */
    String accountId,
    /** 客户端为一次领取生成的 UUID；结果未确认时重用，避免重复领取。 */
    String requestId,
    /** 请求业务类型，当前固定为 COIN_CLAIM，表示领取发行池中的一枚币。 */
    CoinRequestOperation operation,
    /** 规范化业务参数的摘要，用于判断同一请求编号是否被用于不同请求内容。 */
    String fingerprint,
    /** 已确定的领取结果：SUCCEEDED 表示成功，SOLD_OUT 表示当次无库存。 */
    CoinRequestState status,
    /** 成功领取对应的唯一钱包流水编号；无库存时为空。 */
    String transactionId,
    /** 本次实际领取数量，成功为 1，无库存为 0。 */
    long amount,
    /** 成功领取后的历史余额快照；无库存时为空，不代表当前余额。 */
    Long balanceAfter,
    /** 成功领取后的钱包版本快照；无库存时为空。 */
    Long walletVersion,
    /** 记录领取终态的时间，Unix 毫秒时间戳。 */
    long completedAt
) {}
