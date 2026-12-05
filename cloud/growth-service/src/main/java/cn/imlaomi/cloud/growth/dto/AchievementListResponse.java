package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.AchievementMetric;
import java.util.List;

/** 当前启用规则、可信进度和历史解锁分别展示；达到当前门槛不等于已经解锁。 */
public record AchievementListResponse(
    AchievementProgress progress,
    List<Definition> definitions,
    List<Unlocked> unlocked
) {
    /** 复制列表，避免响应构造完成后被调用方改变。 */
    public AchievementListResponse {
        definitions = List.copyOf(definitions);
        unlocked = List.copyOf(unlocked);
    }

    /** 当前启用定义的展示模型，奖励由等级确定，不暴露内部数据库字段。 */
    public record Definition(
        String code,
        String name,
        String description,
        AchievementMetric metricType,
        long targetValue,
        AchievementLevel level,
        long rewardCoins,
        long version
    ) {}

    /** 历史解锁展示快照，不含账号和内部奖励来源，不随当前配置变化。 */
    public record Unlocked(
        String code,
        long definitionVersion,
        String name,
        AchievementMetric metricType,
        long targetValue,
        long metricValue,
        AchievementLevel level,
        long rewardCoins,
        long unlockedAt
    ) {}
}
