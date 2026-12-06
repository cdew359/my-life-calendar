package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse;
import cn.imlaomi.cloud.growth.util.CoinClaimIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 本人请求查询入口，拒绝继承旧事务并严格校验路径 ID。 */
@Service
public class CoinRequestQueryService {

    private final CoinRequestReadService reads;

    /** 注入独立的只读事务代理，避免同类调用导致注解失效。 */
    public CoinRequestQueryService(CoinRequestReadService reads) {
        this.reads = reads;
    }

    /** 账号只来自登录上下文，客户端路径只能指定本账号下的请求编号。 */
    @Transactional(propagation = Propagation.NEVER)
    public CoinRequestResponse get(String account, String requestId) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        CoinClaimIdentity.validateRequestId(requestId);
        return reads.read(account, requestId);
    }
}
