package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult.Status;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.AchievementMetric;
import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import java.util.List;

/** 公共刷新结果；金额是十进制字符串，待确认项不能被当作没有发奖。 */
public record AchievementRefreshResponse(
    AchievementProgress progress,
    List<Item> evaluated,
    List<String> pendingCodes,
    String awardedCoins,
    boolean complete
) {
    /** 固化公共列表，避免后续变更已经生成的响应。 */
    public AchievementRefreshResponse {
        evaluated = List.copyOf(evaluated);
        pendingCodes = List.copyOf(pendingCodes);
    }

    /** 转换已提交的内部结果，不重新发奖或推断待确认项的提交状态。 */
    public static AchievementRefreshResponse from(AchievementRefreshResult result) {
        return new AchievementRefreshResponse(
            result.progress(),
            result
                .evaluated()
                .stream()
                .map(item ->
                    new Item(
                        item.achievementCode(),
                        item.result().status(),
                        snapshot(item.result().achievement())
                    )
                )
                .toList(),
            result.pendingCodes(),
            Long.toString(result.awardedCoins()),
            result.complete()
        );
    }

    /** 只输出展示快照，排除账号与内部奖励来源，未达标没有快照。 */
    private static Snapshot snapshot(UserAchievementEntity row) {
        if (row == null) return null;
        return new Snapshot(
            row.achievementCode(),
            row.definitionVersion(),
            row.nameSnapshot(),
            row.metricTypeSnapshot(),
            row.targetValueSnapshot(),
            row.metricValueSnapshot(),
            row.levelSnapshot(),
            Long.toString(row.rewardCoins()),
            row.unlockedAt()
        );
    }

    /** 一个已完成评估的成就，状态明确区分新解锁、历史和未达标。 */
    public record Item(String achievementCode, Status status, Snapshot achievement) {}

    /** 历史展示字段与实际发放数，后续配置变化不覆盖原有奖励。 */
    public record Snapshot(
        String code,
        long definitionVersion,
        String name,
        AchievementMetric metricType,
        long targetValue,
        long metricValue,
        AchievementLevel level,
        String rewardCoins,
        long unlockedAt
    ) {}
}
