package cn.imlaomi.cloud.growth.entity;

import java.time.LocalDate;

/** 全服发行池快照；发行起点不可改，issuedThrough 为空表示尚未发行。 */
public record CoinPoolEntity(
    /** 发行池唯一标识，当前固定为 daily，表示全服每日发行池。 */
    String poolId,
    /** 首次上线的北京时间日期，日发行从这一天起计算，不追溯更早日期。 */
    LocalDate issuanceStartDate,
    /** 已连续完成发行的最后一个北京时间日期；为空表示尚未发行。 */
    LocalDate issuedThrough,
    /** 从发行起点至今累计发行的白白币数量，不包含成就奖励。 */
    long totalIssued,
    /** 用户累计从此发行池成功领取的白白币数量。 */
    long totalClaimed,
    /** 当前可领取库存，等于累计发行量减去累计领取量，未领取部分保留。 */
    long available,
    /** 发行池版本，更新时核对并递增，防止基于过期快照修改库存。 */
    long version,
    /** 发行池创建时间，Unix 毫秒时间戳。 */
    long createdAt,
    /** 最近一次发行或领取导致发行池变更的时间，Unix 毫秒时间戳。 */
    long updatedAt
) {}
