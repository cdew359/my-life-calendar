package cn.imlaomi.cloud.calendar.dto;

/** 统计边界解析后的最小计划状态，不携带正文，也不生成缺失标识。 */
public record CalendarPlanProgress(
    String id,
    boolean done,
    boolean deleted,
    boolean receivedShare
) {}
