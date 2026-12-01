package cn.imlaomi.cloud.bookkeeping.entity;

import java.time.LocalDate;

/** 金额以整数分存储，原始新增指纹不随编辑变化。 */
public record BookTransactionEntity(
    String id,
    String ledgerId,
    String clientRequestId,
    String createFingerprint,
    String type,
    long amountCent,
    String categoryId,
    LocalDate occurredOn,
    String remark,
    long version,
    long createdAt,
    long updatedAt,
    Long deletedAt
) {}
