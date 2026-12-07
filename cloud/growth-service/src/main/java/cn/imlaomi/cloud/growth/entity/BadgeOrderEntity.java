package cn.imlaomi.cloud.growth.entity;

/** 购买请求的永久终态及价格、扣款快照，不覆盖既有历史。 */
public record BadgeOrderEntity(
    /** 服务端生成的订单标准小写 UUID。 */
    String id,
    /** 已鉴权的购买账号，不接受客户端覆盖。 */
    String accountId,
    /** 客户端稳定请求 UUID，与账号共同防重。 */
    String requestId,
    /** 规范购买输入的 SHA-256 摘要，用于检测同键改内容。 */
    String fingerprint,
    /** 本次请求的稳定商品编码。 */
    String badgeCode,
    /** 作出最终决定时的商品配置版本快照。 */
    long definitionVersion,
    /** 订单成立时的商品名称快照。 */
    String nameSnapshot,
    /** 订单成立时的固定图标资源键快照。 */
    String iconKeySnapshot,
    /** 当时的商品价格，失败订单也保留报价。 */
    long priceSnapshot,
    /** 成功或确定失败终态；UNKNOWN 不写入数据库。 */
    BadgeOrderState status,
    /** 成功扣款的本人流水 UUID，失败为 null。 */
    String transactionId,
    /** 实际扣币正数，成功等于报价，失败为零。 */
    long chargedCoins,
    /** 扣款后的历史余额，失败为 null。 */
    Long balanceAfter,
    /** 扣款后的历史钱包版本，失败为 null。 */
    Long walletVersion,
    /** 终态完成时间，Unix 毫秒，也是授予时间。 */
    long completedAt
) {}
