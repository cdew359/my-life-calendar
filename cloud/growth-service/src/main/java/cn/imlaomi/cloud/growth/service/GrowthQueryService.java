package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.GrowthReadDtos.*;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 三个只读入口的参数与协议边界，数据库查询交给独立事务代理。 */
@Service
public class GrowthQueryService {

    private static final Capabilities CAPABILITIES = new Capabilities(
        "growth-v1",
        "BAIBAI_COIN",
        List.of(
            "wallet-overview",
            "wallet-transactions",
            "achievements",
            "achievement-refresh",
            "coin-pool",
            "coin-claims",
            "request-results"
        )
    );
    private final GrowthReadService reads;

    /** 注入只读数据库代理，不依赖 Redis 或远程成就进度。 */
    public GrowthQueryService(GrowthReadService reads) {
        this.reads = reads;
    }

    /** 返回已实现协议，不探测业务依赖或初始化钱包。 */
    @Transactional(propagation = Propagation.NEVER)
    public Capabilities capabilities(String account) {
        validateAccount(account);
        return CAPABILITIES;
    }

    /** 在事务外校验账号，再进入独立只读钱包/成就快照。 */
    @Transactional(propagation = Propagation.NEVER)
    public Overview overview(String account) {
        validateAccount(account);
        return reads.overview(account);
    }

    /** 严格验证游标、页长与固定来源，账号只从外层鉴权取得。 */
    @Transactional(propagation = Propagation.NEVER)
    public TransactionPage transactions(
        String account,
        String beforeVersion,
        int pageSize,
        String sourceType
    ) {
        validateAccount(account);
        if (pageSize < 1 || pageSize > 100) throw invalid();
        Long before = null;
        CoinSource source = null;
        try {
            if (beforeVersion != null) {
                if (!beforeVersion.matches("[1-9][0-9]{0,18}")) throw invalid();
                before = Long.parseLong(beforeVersion);
            }
            if (sourceType != null) {
                source = CoinSource.valueOf(sourceType);
                // 商城目前只有数据层，公开读取仍保持已发布的两个来源。
                if (
                    source != CoinSource.ACHIEVEMENT && source != CoinSource.POOL_CLAIM
                ) throw invalid();
            }
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
        return reads.transactions(account, new TransactionQuery(before, pageSize, source));
    }

    /** 格式校验不代替 HTTP 登录，禁止将昵称或路径当作查询账号。 */
    private void validateAccount(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
    }

    /** 不把客户端查询参数带入错误消息或 SQL。 */
    private ApiException invalid() {
        return new ApiException(400, "钱包流水分页或来源参数无效");
    }
}
