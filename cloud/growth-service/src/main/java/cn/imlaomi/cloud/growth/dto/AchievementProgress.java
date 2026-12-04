package cn.imlaomi.cloud.growth.dto;

/** 两个提供方本次完整返回的进度；观测时间分别保留，不代表跨服务全局快照。 */
public record AchievementProgress(
    long completedPlanCount,
    long diaryEntryCount,
    long calendarObservedAt,
    long diaryObservedAt
) {}
