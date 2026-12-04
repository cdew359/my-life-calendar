package cn.imlaomi.cloud.growth.entity;

/**
 * 已成功解锁的用户成就，对应 growth_user_achievement；快照保留解锁当时的规则。
 *
 * @param accountId 服务端鉴权取得的账号，与 achievementCode 组成联合主键
 * @param achievementCode 成就定义编码，同一账号同一成就仅有一条记录
 * @param definitionVersion 解锁时的配置版本
 * @param nameSnapshot 解锁时的成就名称
 * @param metricTypeSnapshot 解锁时的统计类型
 * @param targetValueSnapshot 解锁时的达标门槛
 * @param metricValueSnapshot 本次可信统计的实际数量
 * @param levelSnapshot 解锁时的等级
 * @param rewardCoins 实际奖励枚数，SMALL 为 1、LARGE 为 2
 * @param rewardReference 稳定奖励来源键，例如 achievement:first_plan，后续供钱包流水防重
 * @param unlockedAt 解锁时间，Unix 毫秒时间戳
 */
public record UserAchievementEntity(
    String accountId,
    String achievementCode,
    long definitionVersion,
    String nameSnapshot,
    AchievementMetric metricTypeSnapshot,
    long targetValueSnapshot,
    long metricValueSnapshot,
    AchievementLevel levelSnapshot,
    long rewardCoins,
    String rewardReference,
    long unlockedAt
) {}
