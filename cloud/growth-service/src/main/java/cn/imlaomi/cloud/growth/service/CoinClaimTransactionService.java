package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.dao.CoinRequestDao;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.CoinClaimResponse;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.entity.CoinRequestEntity;
import cn.imlaomi.cloud.growth.entity.CoinRequestOperation;
import cn.imlaomi.cloud.growth.entity.CoinRequestState;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.exception.CoinIssuancePending;
import cn.imlaomi.cloud.growth.util.CoinClaimIdentity;
import cn.imlaomi.cloud.growth.util.CoinPoolViews;
import cn.imlaomi.cloud.growth.util.CoinRequestViews;
import cn.imlaomi.cloud.growth.util.GrowthTransactions;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 领取唯一写事务：钱包→请求→池→来源流水，四项写入必须一起提交。 */
@Service
public class CoinClaimTransactionService {

    private final WalletService wallets;
    private final WalletDao walletRows;
    private final CoinRequestDao requests;
    private final CoinPoolDao pools;
    private final CoinTransactionDao coins;
    private final CoinDatabaseClock clock;
    private final DataSource source;

    /** 所有资金依赖共用同一数据源及事务管理器，不使用 Redis 或远程调用。 */
    public CoinClaimTransactionService(
        WalletService wallets,
        WalletDao walletRows,
        CoinRequestDao requests,
        CoinPoolDao pools,
        CoinTransactionDao coins,
        CoinDatabaseClock clock,
        DataSource source
    ) {
        this.wallets = wallets;
        this.walletRows = walletRows;
        this.requests = requests;
        this.pools = pools;
        this.coins = coins;
        this.clock = clock;
        this.source = source;
    }

    /** 固定领取一枚；先锁钱包并当前读防重，跨发行边界时回滚后交外层补发。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CoinClaimResponse claim(String account, String requestId) {
        GrowthTransactions.requireWritableReadCommitted(source);
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            400,
            "白白币账号无效"
        );
        CoinClaimIdentity.validateRequestId(requestId);
        var wallet = wallets.lock(account);
        var previous = requests.findForUpdate(account, requestId);
        if (previous != null) {
            var ledger = coins.findBySourceForUpdate(
                account,
                CoinSource.POOL_CLAIM,
                CoinClaimIdentity.reference(requestId)
            );
            return CoinClaimResponse.from(
                CoinRequestViews.snapshot(account, requestId, previous, ledger, wallet),
                true
            );
        }
        var pool = pools.findForUpdate();
        var now = clock.now();
        var view = CoinPoolViews.snapshot(pool, now);
        if (!view.issuanceCaughtUp()) throw new CoinIssuancePending();
        if (now.toEpochMilli() < pool.updatedAt()) throw new ApiException(
            503,
            "发行池时间异常，请稍后重试"
        );
        String reference = CoinClaimIdentity.reference(requestId);
        if (
            coins.findBySourceForUpdate(account, CoinSource.POOL_CLAIM, reference) != null
        ) throw new ApiException(503, "白白币领取记录不一致，请稍后重试");

        CoinRequestEntity row;
        if (pool.available() == 0) {
            row = new CoinRequestEntity(
                account,
                requestId,
                CoinRequestOperation.COIN_CLAIM,
                CoinClaimIdentity.fingerprint(),
                CoinRequestState.SOLD_OUT,
                null,
                0,
                null,
                null,
                now.toEpochMilli()
            );
        } else {
            if (pools.tryClaim(pool.version(), now.toEpochMilli()) != 1) throw new ApiException(
                503,
                "白白币库存状态异常，请使用原请求编号核对"
            );
            var posting = wallets.post(
                new WalletPostingCommand(account, CoinSource.POOL_CLAIM, reference, 1)
            );
            if (posting.replayed()) throw new ApiException(503, "白白币领取记录不一致，请稍后重试");
            row = new CoinRequestEntity(
                account,
                requestId,
                CoinRequestOperation.COIN_CLAIM,
                CoinClaimIdentity.fingerprint(),
                CoinRequestState.SUCCEEDED,
                posting.transactionId(),
                1,
                posting.balanceAfter(),
                posting.walletVersion(),
                posting.createdAt()
            );
        }
        if (requests.insert(row) != 1) throw new ApiException(503, "白白币领取结果写入失败");
        var ledger = coins.findBySourceForUpdate(account, CoinSource.POOL_CLAIM, reference);
        return CoinClaimResponse.from(
            CoinRequestViews.snapshot(
                account,
                requestId,
                row,
                ledger,
                walletRows.findForUpdate(account)
            ),
            false
        );
    }
}
