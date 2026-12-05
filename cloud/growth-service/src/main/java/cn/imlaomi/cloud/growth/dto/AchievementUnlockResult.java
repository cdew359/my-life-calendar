package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import java.util.Objects;

/** 单项解锁的内部结果；仅未达标时没有历史快照，不作为公共 API 的金额模型。 */
public record AchievementUnlockResult(Status status, UserAchievementEntity achievement) {
    /** 限定三种结果与快照的对应关系，避免把缺失记录误报为已发奖。 */
    public AchievementUnlockResult {
        Objects.requireNonNull(status, "status");
        if (
            (status == Status.NOT_REACHED) != (achievement == null)
        ) throw new IllegalArgumentException("成就解锁结果与快照不一致");
    }

    /** 未达标、历史已解锁、本次新解锁；只有 UNLOCKED 表示本次新增奖励。 */
    public enum Status {
        NOT_REACHED,
        ALREADY_UNLOCKED,
        UNLOCKED,
    }
}
