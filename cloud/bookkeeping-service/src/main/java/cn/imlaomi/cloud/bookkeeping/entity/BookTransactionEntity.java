package cn.imlaomi.cloud.bookkeeping.entity;

import java.time.LocalDate;

/** 金额以整数分存储，原始新增指纹不随编辑变化。 */
public record BookTransactionEntity(
    /** 流水的全局唯一标识。 */
    String id,
    /** 所属个人账本，所有查询和写入均以此限定用户范围。 */
    String ledgerId,
    /** 客户端新增请求身份，重试同一请求不能重复入账。 */
    String clientRequestId,
    /** 原始新增输入摘要，编辑和历史归属补齐均不覆盖。 */
    String createFingerprint,
    /** 收支方向：INCOME 收入、EXPENSE 支出。 */
    String type,
    /** 以整数分保存的正金额，避免浮点误差。 */
    long amountCent,
    /** 当前账本内匹配收支方向的分类标识。 */
    String categoryId,
    /** 用户确认的业务日期，决定计入哪个月或哪一天。 */
    LocalDate occurredOn,
    /** 本笔收支的可选说明。 */
    String remark,
    /** 乐观锁版本，防止多设备编辑静默覆盖。 */
    long version,
    /** 首次入账的服务端毫秒时间戳。 */
    long createdAt,
    /** 最近修改的服务端毫秒时间戳。 */
    long updatedAt,
    /** 逻辑删除时间；NULL 表示有效流水。 */
    Long deletedAt,
    /** 收支归属：FAMILY 家庭、PERSONAL 个人；NULL 表示待分类的历史记录。 */
    String scope
) {}
