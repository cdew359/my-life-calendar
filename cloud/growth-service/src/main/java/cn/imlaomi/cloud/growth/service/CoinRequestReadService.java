package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.growth.dao.CoinRequestDao;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.util.CoinClaimIdentity;
import cn.imlaomi.cloud.growth.util.CoinRequestViews;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 本人请求结果的短只读快照，不持有钱包或库存行锁。 */
@Service
public class CoinRequestReadService {

    private final CoinRequestDao requests;
    private final CoinTransactionDao coins;
    private final WalletDao wallets;

    /** 注入同一数据库中的普通查询 DAO，不依赖入账、Redis、池或远程统计。 */
    public CoinRequestReadService(
        CoinRequestDao requests,
        CoinTransactionDao coins,
        WalletDao wallets
    ) {
        this.requests = requests;
        this.coins = coins;
        this.wallets = wallets;
    }

    /** 同一只读 RR 快照核对终态、本人来源流水和钱包；缺记录不会触发其他查询或补建。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CoinRequestResponse read(String account, String requestId) {
        var row = requests.find(account, requestId);
        if (row == null) return CoinRequestViews.unknown(requestId);
        CoinRequestViews.validateRequest(account, requestId, row);
        var ledger = coins.findBySource(
            account,
            CoinSource.POOL_CLAIM,
            CoinClaimIdentity.reference(requestId)
        );
        return CoinRequestViews.snapshot(account, requestId, row, ledger, wallets.find(account));
    }
}
