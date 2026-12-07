package cn.imlaomi.cloud.growth.entity;

/** 全服唯一徽章所有权，只允许由本人成功购买订单授予。 */
public record UserBadgeEntity(
    /** 主键，确保同一商品在整个服务器最多有一个所有者。 */
    String badgeCode,
    /** 最终拥有该徽章的账号。 */
    String accountId,
    /** 产生所有权的唯一成功订单 UUID。 */
    String orderId,
    /** 固定 SUCCEEDED，与订单联合外键保证失败订单不能授予徽章。 */
    BadgeOrderState orderStatus,
    /** 获得时间，必须与成功订单完成时间一致。 */
    long acquiredAt
) {}
