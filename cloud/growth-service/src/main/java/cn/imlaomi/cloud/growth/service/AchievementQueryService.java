package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.AchievementListResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 先取得远程可信进度，再调用独立只读代理读取本地成就，不触发发奖。 */
@Service
public class AchievementQueryService {

    private final GrowthProgressService progress;
    private final AchievementReadService reads;

    /** 注入可信进度查询和本地只读事务代理。 */
    public AchievementQueryService(GrowthProgressService progress, AchievementReadService reads) {
        this.progress = progress;
        this.reads = reads;
    }

    /** 仅接受已验证账号，拒绝在外层事务中等待网络，不返回伪造零进度或部分列表。 */
    @Transactional(propagation = Propagation.NEVER)
    public AchievementListResponse list(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        return reads.read(account, progress.retrieve(account));
    }
}
