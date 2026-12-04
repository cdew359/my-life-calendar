package cn.imlaomi.cloud.growth.entity;

/** 成就支持的可信统计类型；新增统计能力需要先补充后端实现。 */
public enum AchievementMetric {
    /** 当前账号自己创建、未删除且已完成的不同计划数量，不包含收到的分享副本。 */
    PLAN_COMPLETED_COUNT,

    /** 当前账号未删除且正文去除首尾空白后非空的云端日记数量。 */
    DIARY_ENTRY_COUNT,
}
