package cn.imlaomi.cloud.growth.dto;

import java.util.List;
import java.util.Objects;

/** 内部刷新结果；奖励仅累计本次已确认提交的新解锁，不代表余额或待确认项的最终结果。 */
public record AchievementRefreshResult(
    AchievementProgress progress,
    List<Item> evaluated,
    List<String> pendingCodes,
    long awardedCoins
) {
    /** 固化结果集合，不允许调用方修改已评估项或待确认列表。 */
    public AchievementRefreshResult {
        Objects.requireNonNull(progress, "progress");
        evaluated = List.copyOf(evaluated);
        pendingCodes = List.copyOf(pendingCodes);
        if (awardedCoins < 0) throw new IllegalArgumentException("本次确认奖励不能为负");
    }

    /** 没有失败或尚未处理项时，才表示本次评估已经完整完成。 */
    public boolean complete() {
        return pendingCodes.isEmpty();
    }

    /** 未达标时单项结果没有快照，仍通过编码明确它属于哪个成就。 */
    public record Item(String achievementCode, AchievementUnlockResult result) {}
}
