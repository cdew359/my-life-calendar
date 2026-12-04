package cn.imlaomi.cloud.growth.entity;

/** 成就等级；奖励金额由后端固定规则确定，不接受数据库任意配置金额。 */
public enum AchievementLevel {
    /** 小成就，成功解锁时奖励 1 枚白白币。 */
    SMALL,

    /** 大成就，成功解锁时奖励 2 枚白白币。 */
    LARGE,
}
