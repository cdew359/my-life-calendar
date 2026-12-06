package cn.imlaomi.cloud.growth.entity;

/** 数据库只保存确定终态；UNKNOWN 属于未来查询协议，不可写入本枚举。 */
public enum CoinRequestState {
    /** 库存、钱包及关联流水在同一事务内成功提交。 */
    SUCCEEDED,
    /** 核对时没有库存，该请求后续不重新执行。 */
    SOLD_OUT,
}
