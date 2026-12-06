package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.UserAchievementDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.GrowthReadDtos.*;
import cn.imlaomi.cloud.growth.entity.WalletEntity;
import cn.imlaomi.cloud.growth.util.GrowthWalletViews;
import java.util.ArrayList;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 独立短只读事务组合本地钱包、流水和历史成就，不访问网络或奖励服务。 */
@Service
public class GrowthReadService {

    private final WalletDao wallets;
    private final CoinTransactionDao coins;
    private final UserAchievementDao achievements;

    /** 注入同一数据源的普通读取 DAO。 */
    public GrowthReadService(
        WalletDao wallets,
        CoinTransactionDao coins,
        UserAchievementDao achievements
    ) {
        this.wallets = wallets;
        this.coins = coins;
        this.achievements = achievements;
    }

    /** 读取本人余额和永久解锁数量，未建钱包时保留真实零状态且不插入。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Overview overview(String account) {
        var wallet = wallet(account);
        long count = achievements.countByAccount(account);
        if (count < 0 || (count > 0 && wallet == null)) throw GrowthWalletViews.inconsistent();
        return new Overview(
            wallet == null ? "0" : Long.toString(wallet.balance()),
            wallet == null ? "0" : Long.toString(wallet.version()),
            wallet != null,
            wallet == null ? null : wallet.updatedAt(),
            Long.toString(count)
        );
    }

    /** 按版本取有限游标页，历史项与当前钱包在同一 RR 快照核对，不锁定钱包。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransactionPage transactions(String account, TransactionQuery query) {
        var wallet = wallet(account);
        var rows = coins.listByAccount(
            account,
            query.beforeVersion(),
            query.sourceType(),
            query.pageSize() + 1
        );
        if (
            rows == null || rows.size() > query.pageSize() + 1
        ) throw GrowthWalletViews.inconsistent();
        var items = new ArrayList<Transaction>();
        long previous = Long.MAX_VALUE;
        boolean first = true;
        for (var row : rows) {
            var item = GrowthWalletViews.transaction(account, wallet, row);
            if (
                (!first && row.walletVersion() >= previous) ||
                (query.beforeVersion() != null && row.walletVersion() >= query.beforeVersion()) ||
                (query.sourceType() != null && row.sourceType() != query.sourceType())
            ) throw GrowthWalletViews.inconsistent();
            first = false;
            previous = row.walletVersion();
            items.add(item);
        }
        boolean more = items.size() > query.pageSize();
        if (more) items.remove(items.size() - 1);
        return new TransactionPage(
            items,
            more,
            more ? items.get(items.size() - 1).walletVersion() : null
        );
    }

    /** 同一事务普通读取钱包及最新一笔流水，识别孤立历史但不扫描全部流水。 */
    private WalletEntity wallet(String account) {
        var wallet = wallets.find(account);
        var latest = coins.listByAccount(account, null, null, 1);
        if (latest == null || latest.size() > 1) throw GrowthWalletViews.inconsistent();
        GrowthWalletViews.validateWallet(account, wallet, latest.isEmpty() ? null : latest.get(0));
        return wallet;
    }
}
