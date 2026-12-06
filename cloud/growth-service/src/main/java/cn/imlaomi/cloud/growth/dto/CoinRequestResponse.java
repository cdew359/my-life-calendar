package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.CoinRequestOperation;

/** 本人一次领取请求的查询结果，不包含账号、指纹或内部来源键。 */
public record CoinRequestResponse(
    /** 被查询的客户端请求 UUID，未知结果也原样返回。 */
    String requestId,
    /** 当前支持的业务类型，固定为 COIN_CLAIM。 */
    CoinRequestOperation operation,
    /** 当前快照可见的终态，或尚未看到记录的 UNKNOWN。 */
    Status status,
    /** 已保存的历史结果；UNKNOWN 时为空，不据此推断事务失败。 */
    Result result
) {
    /** 仅响应允许 UNKNOWN；数据库仍只保存确定终态。 */
    public enum Status {
        /** 原请求已经成功领取一枚。 */
        SUCCEEDED,
        /** 原请求核对时没有库存，该请求不会在后续自动转成功。 */
        SOLD_OUT,
        /** 本次未读到已提交记录，可能仍在执行或提交，须保留原请求 ID。 */
        UNKNOWN,
    }

    /** 持久化终态的公开历史快照，余额不代表查询时的当前钱包余额。 */
    public record Result(
        /** 实际领取数量的十进制字符串，成功为 1，无库存为 0。 */
        String amount,
        /** 成功时的关联流水 UUID，无库存时为空。 */
        String transactionId,
        /** 成功入账后的历史余额字符串，无库存时为空。 */
        String balanceAfter,
        /** 成功入账后的历史钱包版本字符串，无库存时为空。 */
        String walletVersion,
        /** 保存终态时的 Unix 毫秒时间戳。 */
        long completedAt
    ) {}
}
