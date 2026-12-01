package cn.imlaomi.cloud.bookkeeping.entity;

/** 当前账号的唯一人民币账本。 */
public record BookLedgerEntity(
    String id,
    String ownerId,
    String name,
    String currency,
    long createdAt
) {}
