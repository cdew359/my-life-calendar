package cn.imlaomi.cloud.growth.entity;

/**
 * 账号当前钱包，对应 growth_wallet；数值约束由业务层和数据库共同校验。
 *
 * @param accountId 服务端鉴权取得的账号，也是钱包主键
 * @param balance 当前白白币余额，非负整数，首次创建为 0
 * @param version 当前钱包版本，首次为 0，每次真正入账增加 1，重复请求不增加
 * @param createdAt 创建时间，Unix 毫秒时间戳
 * @param updatedAt 最近一次真实余额变更时间，初始值为创建时间
 */
public record WalletEntity(
    String accountId,
    long balance,
    long version,
    long createdAt,
    long updatedAt
) {}
