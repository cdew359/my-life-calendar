package cn.imlaomi.cloud.growth.entity;

/** 用户日历上的单个徽章展示选择，取消后仍保留版本历史。 */
public record BadgeDisplayEntity(
    /** 主键，每个账号最多一个展示设置。 */
    String accountId,
    /** 正在展示的本人徽章编码，null 表示不展示。 */
    String badgeCode,
    /** 展示设置的乐观锁版本，初始化零，修改或取消后递增。 */
    long version,
    /** 首次创建展示设置的 Unix 毫秒时间。 */
    long createdAt,
    /** 最近变更展示设置的 Unix 毫秒时间。 */
    long updatedAt
) {}
