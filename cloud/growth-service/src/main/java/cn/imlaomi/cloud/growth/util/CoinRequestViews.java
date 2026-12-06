package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse.Result;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse.Status;
import cn.imlaomi.cloud.growth.entity.CoinRequestEntity;
import cn.imlaomi.cloud.growth.entity.CoinRequestOperation;
import cn.imlaomi.cloud.growth.entity.CoinRequestState;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import cn.imlaomi.cloud.growth.entity.WalletEntity;

/** 将同一只读快照中的请求、本人流水与钱包核对后转换成公开响应。 */
public final class CoinRequestViews {

    /** 工具类不创建实例。 */
    private CoinRequestViews() {}

    /** 只接受匹配本人请求的合法协议，损坏记录 503，已占用的不同协议 409。 */
    public static void validateRequest(String account, String requestId, CoinRequestEntity row) {
        if (
            row == null ||
            !account.equals(row.accountId()) ||
            !requestId.equals(row.requestId()) ||
            row.operation() == null ||
            row.fingerprint() == null ||
            !row.fingerprint().matches("[0-9a-f]{64}") ||
            row.status() == null ||
            row.completedAt() <= 0
        ) throw inconsistent();
        if (
            row.operation() != CoinRequestOperation.COIN_CLAIM ||
            !CoinClaimIdentity.fingerprint().equals(row.fingerprint())
        ) throw new ApiException(409, "该请求编号已用于不同的领取协议");
    }

    /** 未见记录只返回 UNKNOWN，不代表失败、不查询他人记录，也不补发币。 */
    public static CoinRequestResponse unknown(String requestId) {
        return new CoinRequestResponse(
            requestId,
            CoinRequestOperation.COIN_CLAIM,
            Status.UNKNOWN,
            null
        );
    }

    /** 核对持久化终态与本人流水及钱包，保留历史金额、余额与版本。 */
    public static CoinRequestResponse snapshot(
        String account,
        String requestId,
        CoinRequestEntity row,
        CoinTransactionEntity ledger,
        WalletEntity wallet
    ) {
        validateRequest(account, requestId, row);
        if (
            wallet == null ||
            !account.equals(wallet.accountId()) ||
            wallet.balance() < 0 ||
            wallet.version() < 0 ||
            wallet.createdAt() <= 0 ||
            wallet.updatedAt() < wallet.createdAt()
        ) throw inconsistent();

        if (row.status() == CoinRequestState.SOLD_OUT) {
            if (
                row.amount() != 0 ||
                row.transactionId() != null ||
                row.balanceAfter() != null ||
                row.walletVersion() != null ||
                ledger != null
            ) throw inconsistent();
            return new CoinRequestResponse(
                requestId,
                row.operation(),
                Status.SOLD_OUT,
                new Result("0", null, null, null, row.completedAt())
            );
        }
        if (
            row.status() != CoinRequestState.SUCCEEDED ||
            row.amount() != 1 ||
            !CoinClaimIdentity.isUuid(row.transactionId()) ||
            row.balanceAfter() == null ||
            row.balanceAfter() < 1 ||
            row.walletVersion() == null ||
            row.walletVersion() < 1 ||
            ledger == null ||
            !row.transactionId().equals(ledger.id()) ||
            !account.equals(ledger.accountId()) ||
            ledger.sourceType() != CoinSource.POOL_CLAIM ||
            !CoinClaimIdentity.reference(requestId).equals(ledger.sourceReference()) ||
            ledger.delta() != 1 ||
            row.balanceAfter() != ledger.balanceAfter() ||
            row.walletVersion() != ledger.walletVersion() ||
            row.completedAt() != ledger.createdAt() ||
            wallet.version() < ledger.walletVersion() ||
            (wallet.version() == ledger.walletVersion() &&
                wallet.balance() != ledger.balanceAfter())
        ) throw inconsistent();

        return new CoinRequestResponse(
            requestId,
            row.operation(),
            Status.SUCCEEDED,
            new Result(
                "1",
                row.transactionId(),
                Long.toString(row.balanceAfter()),
                Long.toString(row.walletVersion()),
                row.completedAt()
            )
        );
    }

    /** 关系损坏不包装成成功或无库存，也不自动修账或重发。 */
    private static ApiException inconsistent() {
        return new ApiException(503, "白白币领取记录不一致，请稍后重试");
    }
}
