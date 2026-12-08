package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.util.*;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 设置展示的独立 RC 事务，旧版本不能覆盖新的佩戴或取消选择。 */
@Service
public class BadgeDisplayTransactionService {

    private final WalletService wallets;
    private final BadgeDisplayDao displays;
    private final UserBadgeDao badges;
    private final BadgeOrderDao orders;
    private final CoinTransactionDao coins;
    private final CoinDatabaseClock clock;
    private final DataSource source;

    /** 使用与购买相同的钱包首锁与数据源，不在事务中访问远程账号。 */
    public BadgeDisplayTransactionService(
        WalletService wallets,
        BadgeDisplayDao displays,
        UserBadgeDao badges,
        BadgeOrderDao orders,
        CoinTransactionDao coins,
        CoinDatabaseClock clock,
        DataSource source
    ) {
        this.wallets = wallets;
        this.displays = displays;
        this.badges = badges;
        this.orders = orders;
        this.coins = coins;
        this.clock = clock;
        this.source = source;
    }

    /** 选择必须属于本人，取消也递增版本；失败不留下补建的设置或钱包。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Display select(String account, DisplayCommand command) {
        GrowthTransactions.requireWritableReadCommitted(source);
        BadgeShopRequests.account(account);
        BadgeShopRequests.validate(command);
        var wallet = wallets.lock(account);
        var latest = coins.listByAccount(account, null, null, 1);
        GrowthWalletViews.validateWallet(account, wallet, latest.isEmpty() ? null : latest.get(0));
        long now = clock.now().toEpochMilli();
        displays.insertMissing(account, now);
        var current = displays.findForUpdate(account);
        if (current == null) throw BadgeShopViews.inconsistent();
        BadgeShopViews.display(
            account,
            current,
            current.badgeCode() == null ? null : badges.findOwned(account, current.badgeCode())
        );
        if (
            current.version() != command.expectedVersion() || current.version() == Long.MAX_VALUE
        ) throw new ApiException(409, "展示设置已变化，请刷新后重试");
        var owned =
            command.badgeCode() == null ? null : badges.findOwned(account, command.badgeCode());
        if (command.badgeCode() != null && owned == null) throw new ApiException(
            403,
            "只能展示自己拥有的徽章"
        );
        if (owned != null) {
            var order = orders.findById(account, owned.orderId());
            if (order == null) throw BadgeShopViews.inconsistent();
            BadgeShopViews.purchase(
                account,
                order.requestId(),
                order,
                coins.findBySource(
                    account,
                    CoinSource.SHOP_PURCHASE,
                    BadgeShopRequests.reference(order.requestId())
                ),
                wallet,
                owned
            );
        }
        if (
            displays.updateSelection(account, command.badgeCode(), current.version(), now) != 1
        ) throw BadgeShopViews.inconsistent();
        return BadgeShopViews.display(account, displays.findForUpdate(account), owned);
    }
}
