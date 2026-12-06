package cn.imlaomi.cloud.growth.entity;

/** 已成功解锁的用户成就，对应 growth_user_achievement；快照保留解锁当时的规则。 */
public record UserAchievementEntity(
    /** 服务端鉴权取得的账号，与成就编码组成联合主键，隔离不同用户的解锁记录。 */
    String accountId,
    /** 成就定义编码，同一账号同一成就仅有一条解锁记录。 */
    String achievementCode,
    /** 解锁时采用的成就配置版本，后续修改配置不会改变此历史值。 */
    long definitionVersion,
    /** 解锁时的成就名称快照。 */
    String nameSnapshot,
    /** 解锁时的可信统计类型快照。 */
    AchievementMetric metricTypeSnapshot,
    /** 解锁时的达标数量门槛快照。 */
    long targetValueSnapshot,
    /** 本次用于判断达标的可信统计实际数量。 */
    long metricValueSnapshot,
    /** 解锁时的成就等级快照，决定本次奖励金额。 */
    AchievementLevel levelSnapshot,
    /** 实际奖励的白白币枚数，SMALL 为 1，LARGE 为 2。 */
    long rewardCoins,
    /** 稳定奖励来源键，例如 achievement:first_plan，用于关联钱包流水并防止重复发奖。 */
    String rewardReference,
    /** 成就解锁时间，Unix 毫秒时间戳。 */
    long unlockedAt
) {}
