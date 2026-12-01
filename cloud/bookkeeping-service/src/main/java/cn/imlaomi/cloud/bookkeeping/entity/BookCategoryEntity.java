package cn.imlaomi.cloud.bookkeeping.entity;

/** 归属于某一账本的固定收支分类。 */
public record BookCategoryEntity(
    String id,
    String ledgerId,
    String code,
    String type,
    String name,
    int sortOrder
) {}
