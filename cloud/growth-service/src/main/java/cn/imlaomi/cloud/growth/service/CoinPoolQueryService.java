package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.CoinPoolResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 池状态查询入口，确保独立只读代理不继承调用方已有的数据库事务。 */
@Service
public class CoinPoolQueryService {

    private final CoinPoolReadService reads;

    /** 注入由 Spring 管理的独立只读事务代理。 */
    public CoinPoolQueryService(CoinPoolReadService reads) {
        this.reads = reads;
    }

    /** 仅接受登录上下文账号，查询全服共享池，不按客户端参数选择其他池。 */
    @Transactional(propagation = Propagation.NEVER)
    public CoinPoolResponse get(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        return reads.read();
    }
}
