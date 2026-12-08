package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.GrowthReadDtos.Transaction;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import cn.imlaomi.cloud.growth.entity.WalletEntity;

/** 只校验并展示同一只读快照，不扫描修账、不覆盖历史或产生新余额。 */
public final class GrowthWalletViews {

    /** 工具类不需要实例。 */
    private GrowthWalletViews() {}

    /** 校验钱包与最新流水；不存在钱包和流水是合法空状态，关系损坏则明确失败。 */
    public static void validateWallet(
        String account,
        WalletEntity wallet,
        CoinTransactionEntity latest
    ) {
        if (wallet == null) {
            if (latest != null) throw inconsistent();
            return;
        }
        if (
            !account.equals(wallet.accountId()) ||
            wallet.balance() < 0 ||
            wallet.version() < 0 ||
            wallet.createdAt() <= 0 ||
            wallet.updatedAt() < wallet.createdAt()
        ) throw inconsistent();
        if (wallet.version() == 0) {
            if (wallet.balance() != 0 || latest != null) throw inconsistent();
        } else {
            if (latest == null) throw inconsistent();
            transaction(account, wallet, latest);
            if (
                latest.walletVersion() != wallet.version() ||
                latest.balanceAfter() != wallet.balance() ||
                latest.createdAt() != wallet.updatedAt()
            ) throw inconsistent();
        }
    }

    /** 核对本人来源、UUID、金额及历史版本，再去掉内部账号和来源键。 */
    public static Transaction transaction(
        String account,
        WalletEntity wallet,
        CoinTransactionEntity row
    ) {
        if (
            wallet == null ||
            row == null ||
            !account.equals(row.accountId()) ||
            !CoinClaimIdentity.isUuid(row.id()) ||
            row.walletVersion() < 1 ||
            row.walletVersion() > wallet.version() ||
            row.createdAt() <= 0 ||
            row.balanceAfter() < 0 ||
            row.balanceAfter() < row.delta() ||
            (row.walletVersion() == wallet.version() && row.balanceAfter() != wallet.balance())
        ) throw inconsistent();
        boolean achievement =
            row.sourceType() == CoinSource.ACHIEVEMENT &&
            row.sourceReference() != null &&
            row.sourceReference().matches("achievement:[A-Za-z0-9_-]{1,48}") &&
            (row.delta() == 1 || row.delta() == 2);
        boolean claim =
            row.sourceType() == CoinSource.POOL_CLAIM &&
            row.sourceReference() != null &&
            row.sourceReference().startsWith("coin-claim:") &&
            CoinClaimIdentity.isUuid(row.sourceReference().substring("coin-claim:".length())) &&
            row.delta() == 1;
        boolean purchase =
            row.sourceType() == CoinSource.SHOP_PURCHASE &&
            row.sourceReference() != null &&
            row.sourceReference().startsWith("shop-purchase:") &&
            CoinClaimIdentity.isUuid(row.sourceReference().substring("shop-purchase:".length())) &&
            row.delta() >= -1000000 &&
            row.delta() <= -1 &&
            row.balanceAfter() <= Long.MAX_VALUE + row.delta();
        if (!achievement && !claim && !purchase) throw inconsistent();
        return new Transaction(
            row.id(),
            row.sourceType(),
            Long.toString(row.delta()),
            Long.toString(row.balanceAfter()),
            Long.toString(row.walletVersion()),
            row.createdAt()
        );
    }

    /** 保留异常现场，不把损坏钱包或历史静默转换成零余额/空列表。 */
    public static ApiException inconsistent() {
        return new ApiException(503, "白白币钱包与流水记录不一致，请稍后重试");
    }
}
