package cn.imlaomi.cloud.growth.entity;

/** 一条成就定义，对应 growth_achievement_definition；不表示用户已经解锁。 */
public record AchievementDefinitionEntity(
    /** 稳定且不可复用的成就编码，例如 first_plan，用于识别同一项成就。 */
    String code,
    /** 成就展示名称。 */
    String name,
    /** 成就展示说明，用于向用户解释达成条件。 */
    String description,
    /** 后端支持的可信统计类型，决定使用完成计划数还是有效日记数判断达标。 */
    AchievementMetric metricType,
    /** 达标所需数量，范围为 1 至 1,000,000,000。 */
    long targetValue,
    /** 成就等级，SMALL 奖励 1 枚白白币，LARGE 奖励 2 枚。 */
    AchievementLevel level,
    /** 是否允许后续解锁，停用不影响已经解锁的历史记录。 */
    boolean enabled,
    /** 配置版本，修改配置时递增，用于发奖前核对配置是否变化。 */
    long version,
    /** 成就定义创建时间，Unix 毫秒时间戳。 */
    long createdAt,
    /** 成就定义最后修改时间，Unix 毫秒时间戳。 */
    long updatedAt
) {}
