package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.entity.*;

/** 核对商品、永久订单、扣款和所有权后才产生公开视图，不修复或覆盖历史。 */
public final class BadgeShopViews {

    /** 工具类无实例。 */
    private BadgeShopViews() {}

    /** 检查配置与唯一库存；停用不等于非法配置。 */
    public static void definition(BadgeDefinitionEntity row) {
        if (
            row == null ||
            !BadgeShopRequests.isCode(row.code()) ||
            !text(row.name(), 40) ||
            row.description() == null ||
            row.description().length() > 200 ||
            !icon(row.iconKey()) ||
            row.price() < 1 ||
            row.price() > 1000000 ||
            row.version() < 1 ||
            !(
                (row.remainingStock() == 1 && row.stockVersion() == 0) ||
                (row.remainingStock() == 0 && row.stockVersion() == 1)
            ) ||
            row.createdAt() <= 0 ||
            row.updatedAt() < row.createdAt()
        ) throw inconsistent();
    }

    /** 目录只包含上架商品，不公开购买者。 */
    public static Product product(BadgeDefinitionEntity row) {
        definition(row);
        if (!row.enabled()) throw inconsistent();
        return new Product(
            row.code(),
            row.name(),
            row.description(),
            row.iconKey(),
            Long.toString(row.price()),
            Long.toString(row.version()),
            Long.toString(row.remainingStock()),
            row.remainingStock() == 0
        );
    }

    /** 无记录只表达未知，不能由此退款、补库存或再次扣款。 */
    public static PurchaseResponse unknown(String request) {
        return new PurchaseResponse(request, Status.UNKNOWN, null, false);
    }

    /** 任何成功必须同时具有精确匹配的本人扣款流水和唯一所有权。 */
    public static PurchaseResponse purchase(
        String account,
        String request,
        BadgeOrderEntity row,
        CoinTransactionEntity ledger,
        WalletEntity wallet,
        UserBadgeEntity owned
    ) {
        if (
            row == null ||
            !account.equals(row.accountId()) ||
            !request.equals(row.requestId()) ||
            !CoinClaimIdentity.isUuid(row.id()) ||
            !CoinClaimIdentity.isUuid(row.requestId()) ||
            !BadgeShopRequests.isCode(row.badgeCode()) ||
            row.fingerprint() == null ||
            !row.fingerprint().matches("[0-9a-f]{64}") ||
            row.definitionVersion() < 1 ||
            !text(row.nameSnapshot(), 40) ||
            !icon(row.iconKeySnapshot()) ||
            row.priceSnapshot() < 1 ||
            row.priceSnapshot() > 1000000 ||
            row.status() == null ||
            row.completedAt() <= 0 ||
            wallet == null ||
            !account.equals(wallet.accountId()) ||
            wallet.balance() < 0 ||
            wallet.version() < 0 ||
            wallet.createdAt() <= 0 ||
            wallet.updatedAt() < wallet.createdAt()
        ) throw inconsistent();
        if (
            row.status() != BadgeOrderState.PRODUCT_CHANGED &&
            !BadgeShopRequests.fingerprint(
                new PurchaseCommand(request, row.badgeCode(), row.definitionVersion())
            ).equals(row.fingerprint())
        ) throw inconsistent();
        if (row.status() == BadgeOrderState.SUCCEEDED) {
            if (
                !CoinClaimIdentity.isUuid(row.transactionId()) ||
                row.chargedCoins() != row.priceSnapshot() ||
                row.balanceAfter() == null ||
                row.balanceAfter() < 0 ||
                row.balanceAfter() > Long.MAX_VALUE - row.priceSnapshot() ||
                row.walletVersion() == null ||
                row.walletVersion() < 1 ||
                ledger == null ||
                !row.transactionId().equals(ledger.id()) ||
                !account.equals(ledger.accountId()) ||
                ledger.sourceType() != CoinSource.SHOP_PURCHASE ||
                !BadgeShopRequests.reference(request).equals(ledger.sourceReference()) ||
                ledger.delta() != -row.priceSnapshot() ||
                ledger.balanceAfter() != row.balanceAfter() ||
                ledger.walletVersion() != row.walletVersion() ||
                ledger.createdAt() != row.completedAt() ||
                wallet.version() < ledger.walletVersion() ||
                wallet.updatedAt() < row.completedAt() ||
                (wallet.version() == ledger.walletVersion() &&
                    wallet.balance() != ledger.balanceAfter()) ||
                owned == null ||
                !row.id().equals(owned.orderId()) ||
                !account.equals(owned.accountId()) ||
                !row.badgeCode().equals(owned.badgeCode()) ||
                owned.orderStatus() != BadgeOrderState.SUCCEEDED ||
                owned.acquiredAt() != row.completedAt()
            ) throw inconsistent();
        } else if (
            row.transactionId() != null ||
            row.chargedCoins() != 0 ||
            row.balanceAfter() != null ||
            row.walletVersion() != null ||
            ledger != null ||
            (owned != null && row.id().equals(owned.orderId()))
        ) throw inconsistent();
        return new PurchaseResponse(
            request,
            Status.valueOf(row.status().name()),
            new PurchaseResult(
                row.id(),
                row.badgeCode(),
                row.nameSnapshot(),
                row.iconKeySnapshot(),
                Long.toString(row.priceSnapshot()),
                Long.toString(row.definitionVersion()),
                Long.toString(row.chargedCoins()),
                row.transactionId(),
                row.balanceAfter() == null ? null : Long.toString(row.balanceAfter()),
                row.walletVersion() == null ? null : Long.toString(row.walletVersion()),
                row.completedAt()
            ),
            false
        );
    }

    /** 展示缺失是合法空状态；非空选择必须由调用方核对为本人所有权。 */
    public static Display display(String account, BadgeDisplayEntity row, UserBadgeEntity owned) {
        if (row == null) return new Display(null, "0");
        if (
            !account.equals(row.accountId()) ||
            row.version() < 0 ||
            row.createdAt() <= 0 ||
            row.updatedAt() < row.createdAt() ||
            (row.version() == 0 && row.badgeCode() != null) ||
            (row.badgeCode() != null &&
                (!BadgeShopRequests.isCode(row.badgeCode()) ||
                    owned == null ||
                    !account.equals(owned.accountId()) ||
                    !row.badgeCode().equals(owned.badgeCode())))
        ) throw inconsistent();
        return new Display(row.badgeCode(), Long.toString(row.version()));
    }

    /** 名称必须非空且有界，保留原购买快照。 */
    private static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max;
    }

    /** 图标是有限长度资源键，不能是 URL 或 HTML。 */
    private static boolean icon(String value) {
        return value != null && value.matches("[a-z][a-z0-9_-]{0,47}");
    }

    /** 关系损坏保持失败，不伪造成功或自动修账。 */
    public static ApiException inconsistent() {
        return new ApiException(503, "商城记录不一致，请使用原请求编号核对");
    }
}
