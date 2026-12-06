package cn.imlaomi.cloud.growth.dto;

import java.time.LocalDate;

/** 全服发行池公开快照，不暴露内部版本、账号或发行起点配置。 */
public record CoinPoolResponse(
    /** 当前可领取数量，以字符串避免前端整数精度损失。 */
    String available,
    /** 此池累计发行数量，不包含成就奖励。 */
    String totalIssued,
    /** 此池累计成功领取数量。 */
    String totalClaimed,
    /** 已连续发行到的北京时间日期；尚未发行时为空。 */
    LocalDate issuedThrough,
    /** 严格晚于观测时刻的下一次计划发行时间，Unix 毫秒时间戳。 */
    long nextReleaseAt,
    /** 截至观测时刻是否已补齐所有到期日期，尚未到首发时刻也为 true。 */
    boolean issuanceCaughtUp,
    /** 数据库提供的观测时间，Unix 毫秒时间戳。 */
    long observedAt
) {}
