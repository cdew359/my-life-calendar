package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.CoinRequestOperation;

/** 领取 POST 的确定终态，返回前已完成事务提交；未知提交使用原 ID 查询。 */
public record CoinClaimResponse(
    /** 本次客户端稳定请求 UUID。 */
    String requestId,
    /** 固定领取业务类型。 */
    CoinRequestOperation operation,
    /** 已持久化的 SUCCEEDED 或 SOLD_OUT。 */
    CoinRequestResponse.Status status,
    /** 是否复用已存在的请求终态。 */
    boolean replayed,
    /** 实际领取数量字符串。 */
    String amount,
    /** 成功流水 UUID，无库存时为空。 */
    String transactionId,
    /** 成功时的历史余额字符串，无库存时为空。 */
    String balanceAfter,
    /** 成功时的历史钱包版本字符串，无库存时为空。 */
    String walletVersion,
    /** 终态对应的 Unix 毫秒时间。 */
    long completedAt
) {
    /** 复用已核对的终态展示，不把 UNKNOWN 转成成功或无库存。 */
    public static CoinClaimResponse from(CoinRequestResponse response, boolean replayed) {
        if (
            response.result() == null || response.status() == CoinRequestResponse.Status.UNKNOWN
        ) throw new IllegalStateException("Claim result not confirmed");
        var result = response.result();
        return new CoinClaimResponse(
            response.requestId(),
            response.operation(),
            response.status(),
            replayed,
            result.amount(),
            result.transactionId(),
            result.balanceAfter(),
            result.walletVersion(),
            result.completedAt()
        );
    }
}
