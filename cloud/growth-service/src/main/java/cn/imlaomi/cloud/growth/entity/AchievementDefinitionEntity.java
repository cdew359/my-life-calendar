package cn.imlaomi.cloud.growth.entity;

/**
 * 一条成就定义，对应 growth_achievement_definition；不表示用户已经解锁。
 *
 * @param code 稳定且不可复用的成就编码，例如 first_plan
 * @param name 展示名称
 * @param description 展示说明
 * @param metricType 后端支持的可信统计类型
 * @param targetValue 达标数量，范围为 1 至 1,000,000,000，由后续业务层和数据库约束校验
 * @param level 成就等级，决定奖励 1 枚或 2 枚白白币
 * @param enabled 是否允许后续解锁，停用不影响已经解锁的记录
 * @param version 配置版本，修改配置时递增，用于发奖前核对配置是否变化
 * @param createdAt 创建时间，Unix 毫秒时间戳
 * @param updatedAt 最后修改时间，Unix 毫秒时间戳
 */
public record AchievementDefinitionEntity(
    String code,
    String name,
    String description,
    AchievementMetric metricType,
    long targetValue,
    AchievementLevel level,
    boolean enabled,
    long version,
    long createdAt,
    long updatedAt
) {}
