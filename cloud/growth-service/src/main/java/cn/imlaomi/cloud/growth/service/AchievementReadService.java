package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.UserAchievementDao;
import cn.imlaomi.cloud.growth.dto.AchievementListResponse;
import cn.imlaomi.cloud.growth.dto.AchievementListResponse.Definition;
import cn.imlaomi.cloud.growth.dto.AchievementListResponse.Unlocked;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 只在本地数据库的短只读事务中组合规则与历史，不调用网络或奖励业务。 */
@Service
public class AchievementReadService {

    private final AchievementDefinitionService definitions;
    private final UserAchievementDao achievements;

    /** 注入规则读取代理与普通解锁查询 DAO，不依赖钱包和解锁服务。 */
    public AchievementReadService(
        AchievementDefinitionService definitions,
        UserAchievementDao achievements
    ) {
        this.definitions = definitions;
        this.achievements = achievements;
    }

    /** 在同一个只读 RR 快照内读取两类本地数据，传入的进度已由外层从可信提供方取得。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AchievementListResponse read(String account, AchievementProgress progress) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        var enabled = definitions
            .listEnabled()
            .stream()
            .map(definition ->
                new Definition(
                    definition.code(),
                    definition.name(),
                    definition.description(),
                    definition.metricType(),
                    definition.targetValue(),
                    definition.level(),
                    rewardFor(definition.level()),
                    definition.version()
                )
            )
            .toList();
        var unlocked = achievements
            .listByAccount(account)
            .stream()
            .map(row -> snapshot(account, row))
            .toList();
        return new AchievementListResponse(progress, enabled, unlocked);
    }

    /** 校验并转换本人历史快照，损坏记录明确失败，不丢弃或用新配置覆盖。 */
    private Unlocked snapshot(String account, UserAchievementEntity row) {
        if (
            row == null ||
            !account.equals(row.accountId()) ||
            row.achievementCode() == null ||
            !row.achievementCode().matches("[A-Za-z0-9_-]{1,48}") ||
            row.definitionVersion() < 1 ||
            row.nameSnapshot() == null ||
            row.nameSnapshot().isBlank() ||
            row.nameSnapshot().length() > 40 ||
            row.metricTypeSnapshot() == null ||
            row.targetValueSnapshot() < 1 ||
            row.targetValueSnapshot() > 1000000000L ||
            row.metricValueSnapshot() < row.targetValueSnapshot() ||
            row.levelSnapshot() == null ||
            row.rewardCoins() != rewardFor(row.levelSnapshot()) ||
            row.unlockedAt() <= 0 ||
            !("achievement:" + row.achievementCode()).equals(row.rewardReference())
        ) throw new IllegalStateException("Invalid achievement snapshot");
        return new Unlocked(
            row.achievementCode(),
            row.definitionVersion(),
            row.nameSnapshot(),
            row.metricTypeSnapshot(),
            row.targetValueSnapshot(),
            row.metricValueSnapshot(),
            row.levelSnapshot(),
            row.rewardCoins(),
            row.unlockedAt()
        );
    }

    /** 展示固定等级奖励，不使用客户端或可随意配置的金额。 */
    private long rewardFor(AchievementLevel level) {
        return switch (level) {
            case SMALL -> 1;
            case LARGE -> 2;
        };
    }
}
