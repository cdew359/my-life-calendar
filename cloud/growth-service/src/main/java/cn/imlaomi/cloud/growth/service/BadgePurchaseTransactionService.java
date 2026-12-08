package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.entity.*;
import cn.imlaomi.cloud.growth.util.*;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 只购买一件的完整同库 RC 事务，不在事务里调用 Redis、Feign 或模型。 */
@Service
public class BadgePurchaseTransactionService {

    private final WalletService wallets;
    private final WalletDao walletRows;
    private final CoinTransactionDao coins;
    private final BadgeDefinitionDao definitions;
    private final BadgeOrderDao orders;
    private final UserBadgeDao badges;
    private final CoinDatabaseClock clock;
    private final DataSource source;

    /** 所有资金和所有权依赖使用同一 DataSource 与 Spring 事务管理器。 */
    public BadgePurchaseTransactionService(
        WalletService wallets,
        WalletDao walletRows,
        CoinTransactionDao coins,
        BadgeDefinitionDao definitions,
        BadgeOrderDao orders,
        UserBadgeDao badges,
        CoinDatabaseClock clock,
        DataSource source
    ) {
        this.wallets = wallets;
        this.walletRows = walletRows;
        this.coins = coins;
        this.definitions = definitions;
        this.orders = orders;
        this.badges = badges;
        this.clock = clock;
        this.source = source;
    }

    /** 钱包→原请求→商品，条件扣库存、扣款、流水、订单、所有权任一步失败全部回滚。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PurchaseResponse purchase(String account, PurchaseCommand command) {
        //基础校验
        GrowthTransactions.requireWritableReadCommitted(source);
        BadgeShopRequests.account(account);
        BadgeShopRequests.validate(command);
        //锁钱包
        var wallet = wallets.lock(account);
        //校验最后一次流水和钱包状态是否合理
        var latest = coins.listByAccount(account, null, null, 1);
        GrowthWalletViews.validateWallet(account, wallet, latest.isEmpty() ? null : latest.get(0));
        var previous = orders.findByRequestForUpdate(account, command.requestId());
        var ledger = coins.findBySourceForUpdate(
            account,
            CoinSource.SHOP_PURCHASE,
            BadgeShopRequests.reference(command.requestId())
        );
        if (previous != null) {
            var result = BadgeShopViews.purchase(
                account,
                command.requestId(),
                previous,
                ledger,
                wallet,
                badges.findByCode(previous.badgeCode())
            );
            if (
                !BadgeShopRequests.fingerprint(command).equals(previous.fingerprint())
            ) throw new ApiException(409, "该请求编号已用于不同的购买内容");
            return result.asReplay();
        }
        if (ledger != null) throw BadgeShopViews.inconsistent();
        var product = definitions.findForUpdate(command.badgeCode());
        if (product == null) throw new ApiException(404, "徽章商品不存在");
        BadgeShopViews.definition(product);
        var owner = badges.findByCode(product.code());
        if (
            (product.remainingStock() == 1 && owner != null) ||
            (product.remainingStock() == 0 && owner == null)
        ) throw BadgeShopViews.inconsistent();
        long now = clock.now().toEpochMilli();
        if (
            now < wallet.updatedAt() || now < product.updatedAt()
        ) throw BadgeShopViews.inconsistent();
        BadgeOrderState state =
            product.version() != command.expectedDefinitionVersion()
                ? BadgeOrderState.PRODUCT_CHANGED
                : !product.enabled()
                  ? BadgeOrderState.UNAVAILABLE
                  : product.remainingStock() == 0
                    ? BadgeOrderState.SOLD_OUT
                    : wallet.balance() < product.price()
                      ? BadgeOrderState.INSUFFICIENT_BALANCE
                      : BadgeOrderState.SUCCEEDED;
        String transactionId = null;
        Long balance = null,
            version = null;
        if (state == BadgeOrderState.SUCCEEDED) {
            if (wallet.version() == Long.MAX_VALUE) throw new ApiException(409, "钱包版本已达上限");
            if (
                definitions.trySell(
                    product.code(),
                    product.version(),
                    product.stockVersion(),
                    now
                ) != 1 ||
                walletRows.tryDebit(account, wallet.version(), product.price(), now) != 1
            ) throw BadgeShopViews.inconsistent();
            transactionId = UUID.randomUUID().toString();
            balance = wallet.balance() - product.price();
            version = wallet.version() + 1;
            if (
                coins.insert(
                    new CoinTransactionEntity(
                        transactionId,
                        account,
                        version,
                        CoinSource.SHOP_PURCHASE,
                        BadgeShopRequests.reference(command.requestId()),
                        -product.price(),
                        balance,
                        now
                    )
                ) != 1
            ) throw BadgeShopViews.inconsistent();
        }
        var order = new BadgeOrderEntity(
            UUID.randomUUID().toString(),
            account,
            command.requestId(),
            BadgeShopRequests.fingerprint(command),
            product.code(),
            product.version(),
            product.name(),
            product.iconKey(),
            product.price(),
            state,
            transactionId,
            state == BadgeOrderState.SUCCEEDED ? product.price() : 0,
            balance,
            version,
            now
        );
        if (orders.insert(order) != 1) throw BadgeShopViews.inconsistent();
        if (
            state == BadgeOrderState.SUCCEEDED &&
            badges.insert(new UserBadgeEntity(product.code(), account, order.id(), state, now)) != 1
        ) throw BadgeShopViews.inconsistent();
        return BadgeShopViews.purchase(
            account,
            command.requestId(),
            order,
            coins.findBySourceForUpdate(
                account,
                CoinSource.SHOP_PURCHASE,
                BadgeShopRequests.reference(command.requestId())
            ),
            walletRows.findForUpdate(account),
            badges.findByCode(product.code())
        );
    }
}
