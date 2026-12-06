package cn.imlaomi.cloud.growth.entity;

import java.time.LocalDate;

/** 每个北京时间日期的唯一发行凭据，amount 固定为一，不覆盖历史。 */
public record CoinIssueEntity(
    /** 所属发行池标识，与发行日期组成联合主键，防止同一天重复发行。 */
    String poolId,
    /** 本次发行对应的北京时间日期；补发时记录应发行日期。 */
    LocalDate issueDate,
    /** 当天发行的白白币数量，当前规则固定为 1 枚。 */
    long amount,
    /** 实际执行发行的时间，Unix 毫秒时间戳，可能晚于对应日期。 */
    long issuedAt
) {}
