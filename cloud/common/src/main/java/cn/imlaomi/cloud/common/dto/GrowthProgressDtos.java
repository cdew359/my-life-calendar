package cn.imlaomi.cloud.common.dto;

/** 成长服务与日历、日记服务之间的最小统计协议；账号只由内部签名传递。 */
public final class GrowthProgressDtos {

    /** 仅作为 DTO 命名空间使用，不创建外层对象。 */
    private GrowthProgressDtos() {}

    /** 空统计请求；不提供账号、完成数量、奖励金额或任意筛选条件。 */
    public record Request() {}

    /**
     * 日历服务读取当前账号权威快照后的统计结果，不包含计划正文。
     *
     * @param completedPlanCount 本人未删除已完成计划的不同 ID 数量，必填且非负
     * @param observedAt 提供方完成读取后的 Unix 毫秒时间戳，必填且大于零
     */
    public record CalendarProgressResponse(Long completedPlanCount, Long observedAt) {
        /** 拒绝不完整或非法响应，避免缺失数量被当作成功统计的零值。 */
        public CalendarProgressResponse {
            validate(completedPlanCount, observedAt);
        }
    }

    /**
     * 日记服务读取当前账号权威库后的统计结果，不包含日记正文。
     *
     * @param diaryEntryCount 本人未删除且正文非空的有效云端日记数量，必填且非负
     * @param observedAt 提供方完成读取后的 Unix 毫秒时间戳，必填且大于零
     */
    public record DiaryProgressResponse(Long diaryEntryCount, Long observedAt) {
        /** 拒绝不完整或非法响应，不把依赖失败伪装成零篇日记。 */
        public DiaryProgressResponse {
            validate(diaryEntryCount, observedAt);
        }
    }

    /** 验证两种协议共同的数值约束；网络时效和账号校验由调用边界另行完成。 */
    private static void validate(Long count, Long observedAt) {
        if (
            count == null || count < 0 || observedAt == null || observedAt <= 0
        ) throw new IllegalArgumentException("成长进度响应无效");
    }
}
