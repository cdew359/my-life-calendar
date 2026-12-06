package cn.imlaomi.cloud.growth.entity;

/** 账号当前钱包，对应 growth_wallet；数值约束由业务层和数据库共同校验。 */
public record WalletEntity(
    /** 服务端鉴权取得的账号，也是钱包主键，一个账号对应一个钱包。 */
    String accountId,
    /** 当前白白币余额，非负整数，首次创建为 0。 */
    long balance,
    /** 当前钱包版本，首次为 0，每次真正入账增加 1，重复请求不增加。 */
    long version,
    /** 钱包创建时间，Unix 毫秒时间戳。 */
    long createdAt,
    /** 最近一次真实余额变更时间，Unix 毫秒时间戳，初始值为创建时间。 */
    long updatedAt
) {}
