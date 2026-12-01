package cn.imlaomi.cloud.bookkeeping.entity;

import java.math.BigDecimal;

/** MySQL SUM 的精确结果，避免聚合值被窄整数截断。 */
public record BookAggregateEntity(
    String type,
    String categoryId,
    String name,
    BigDecimal amountCent,
    long count
) {}
