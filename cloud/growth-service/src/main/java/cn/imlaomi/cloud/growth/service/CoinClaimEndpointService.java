package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.CoinClaimResponse;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse;
import cn.imlaomi.cloud.growth.exception.CoinIssuancePending;
import cn.imlaomi.cloud.growth.util.CoinClaimRequests;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** HTTP 编排不持有数据库事务，准入与补发完成后才进入独立领取事务。 */
@Service
public class CoinClaimEndpointService {

    private final CoinRequestQueryService queries;
    private final CoinClaimRateLimiter limits;
    private final CoinIssuanceService issuance;
    private final CoinClaimTransactionService claims;

    /** 注入独立代理，确保补发提交、领取提交及事务外 Redis 调用的边界有效。 */
    public CoinClaimEndpointService(
        CoinRequestQueryService queries,
        CoinClaimRateLimiter limits,
        CoinIssuanceService issuance,
        CoinClaimTransactionService claims
    ) {
        this.queries = queries;
        this.limits = limits;
        this.issuance = issuance;
        this.claims = claims;
    }

    /** 已知终态先重放；只有明确跨发行边界的写前回滚允许有限补发重试。 */
    @Transactional(propagation = Propagation.NEVER)
    public CoinClaimResponse claim(String account, byte[] body) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        String id = CoinClaimRequests.parse(body);
        var previous = queries.get(account, id);
        if (previous.status() != CoinRequestResponse.Status.UNKNOWN) return CoinClaimResponse.from(
            previous,
            true
        );
        limits.check(account);
        if (!issuance.issueBatch()) throw new CoinIssuancePending();
        try {
            return claims.claim(account, id);
        } catch (CoinIssuancePending beforeWrite) {
            if (!issuance.issueBatch()) throw beforeWrite;
            return claims.claim(account, id);
        }
    }
}
