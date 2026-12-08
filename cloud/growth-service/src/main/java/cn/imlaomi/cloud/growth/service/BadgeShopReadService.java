package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.entity.*;
import cn.imlaomi.cloud.growth.util.*;
import java.util.ArrayList;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 商城只读 RR 快照，不创建钱包、补库存或取得数据库行锁。 */
@Service
public class BadgeShopReadService {

    private final BadgeDefinitionDao definitions;
    private final BadgeOrderDao orders;
    private final UserBadgeDao badges;
    private final BadgeDisplayDao displays;
    private final WalletDao wallets;
    private final CoinTransactionDao coins;

    /** 注入同库普通读取 DAO，不依赖 Redis 或远程服务。 */
    public BadgeShopReadService(
        BadgeDefinitionDao definitions,
        BadgeOrderDao orders,
        UserBadgeDao badges,
        BadgeDisplayDao displays,
        WalletDao wallets,
        CoinTransactionDao coins
    ) {
        this.definitions = definitions;
        this.orders = orders;
        this.badges = badges;
        this.displays = displays;
        this.wallets = wallets;
        this.coins = coins;
    }

    /** 按稳定编码返回有界目录，额外读取一条判断下一页。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Catalog catalog(String after, int size) {
        BadgeShopRequests.page(after, size);
        var rows = definitions.listVisible(after, size + 1);
        if (rows == null || rows.size() > size + 1) throw BadgeShopViews.inconsistent();
        var items = new ArrayList<Product>();
        String previous = after;
        for (var row : rows) {
            if (
                previous != null && row.code().compareTo(previous) <= 0
            ) throw BadgeShopViews.inconsistent();
            items.add(BadgeShopViews.product(row));
            previous = row.code();
        }
        boolean more = items.size() > size;
        if (more) items.remove(items.size() - 1);
        return new Catalog(items, more, more ? items.get(items.size() - 1).code() : null);
    }

    /** 本人未知请求返回 UNKNOWN；已知终态需要核对本人流水和所有权。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchaseResponse result(String account, String request) {
        BadgeShopRequests.account(account);
        BadgeShopRequests.requestId(request);
        var row = orders.findByRequest(account, request);
        return row == null
            ? BadgeShopViews.unknown(request)
            : snapshot(account, row, wallet(account));
    }

    /** 写入口的只读预查；同编号改内容在 Redis 和写库之前拒绝。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchaseResponse replay(String account, PurchaseCommand command) {
        BadgeShopRequests.account(account);
        BadgeShopRequests.validate(command);
        var row = orders.findByRequest(account, command.requestId());
        if (row == null) return null;
        var result = snapshot(account, row, wallet(account));
        if (
            !BadgeShopRequests.fingerprint(command).equals(row.fingerprint())
        ) throw new ApiException(409, "该请求编号已用于不同的购买内容");
        return result.asReplay();
    }

    /** 按本人有界读取永久徽章，名称采用历史购买快照，附当前展示选择。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Mine mine(String account, String after, int size) {
        BadgeShopRequests.account(account);
        BadgeShopRequests.page(after, size);
        var wallet = wallet(account);
        var rows = badges.listByAccount(account, after, size + 1);
        if (rows == null || rows.size() > size + 1) throw BadgeShopViews.inconsistent();
        var items = new ArrayList<OwnedBadge>();
        String previous = after;
        for (var row : rows) {
            if (
                row == null ||
                !account.equals(row.accountId()) ||
                (previous != null && row.badgeCode().compareTo(previous) <= 0)
            ) throw BadgeShopViews.inconsistent();
            var order = orders.findById(account, row.orderId());
            if (order == null) throw BadgeShopViews.inconsistent();
            var purchase = snapshot(account, order, wallet);
            if (purchase.status() != Status.SUCCEEDED) throw BadgeShopViews.inconsistent();
            items.add(
                new OwnedBadge(
                    row.badgeCode(),
                    order.nameSnapshot(),
                    order.iconKeySnapshot(),
                    row.acquiredAt()
                )
            );
            previous = row.badgeCode();
        }
        var selection = displays.find(account);
        var selected =
            selection == null || selection.badgeCode() == null
                ? null
                : badges.findOwned(account, selection.badgeCode());
        if (selected != null) {
            var order = orders.findById(account, selected.orderId());
            if (
                order == null || snapshot(account, order, wallet).status() != Status.SUCCEEDED
            ) throw BadgeShopViews.inconsistent();
        }
        boolean more = items.size() > size;
        if (more) items.remove(items.size() - 1);
        return new Mine(
            items,
            more,
            more ? items.get(items.size() - 1).badgeCode() : null,
            BadgeShopViews.display(account, selection, selected)
        );
    }

    /** 同一 RR 快照内核对最新流水，合法空状态不会建钱包。 */
    private WalletEntity wallet(String account) {
        var wallet = wallets.find(account);
        var latest = coins.listByAccount(account, null, null, 1);
        if (latest == null || latest.size() > 1) throw BadgeShopViews.inconsistent();
        GrowthWalletViews.validateWallet(account, wallet, latest.isEmpty() ? null : latest.get(0));
        return wallet;
    }

    /** 购买结果使用固定来源查询本人扣款，不跟随现在的商品名称或价格变化。 */
    private PurchaseResponse snapshot(String account, BadgeOrderEntity order, WalletEntity wallet) {
        var ledger = coins.findBySource(
            account,
            CoinSource.SHOP_PURCHASE,
            BadgeShopRequests.reference(order.requestId())
        );
        return BadgeShopViews.purchase(
            account,
            order.requestId(),
            order,
            ledger,
            wallet,
            badges.findByCode(order.badgeCode())
        );
    }
}
