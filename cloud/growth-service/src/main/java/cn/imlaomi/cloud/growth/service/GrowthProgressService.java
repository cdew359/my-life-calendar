package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.Request;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import cn.imlaomi.cloud.growth.client.CalendarProgressClient;
import cn.imlaomi.cloud.growth.client.DiaryProgressClient;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 顺序查询两个可信提供方，全部成功才返回完整进度，不查询或修改成长数据库。 */
@Service
public class GrowthProgressService {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long CLOCK_SKEW_MILLIS = 5000;
    private final CalendarProgressClient calendars;
    private final DiaryProgressClient diaries;
    private final GrowthBridgeTokens tokens;

    /** 注入固定服务名的 Feign 代理和专属签发工具，不接收客户端目标 URL。 */
    public GrowthProgressService(
        CalendarProgressClient calendars,
        DiaryProgressClient diaries,
        GrowthBridgeTokens tokens
    ) {
        this.calendars = calendars;
        this.diaries = diaries;
        this.tokens = tokens;
    }

    /**
     * 不允许在数据库事务内进行网络查询；账号须由调用方从已验证的登录上下文取得。
     * 查达成成就需要的数据
     */
    @Transactional(propagation = Propagation.NEVER)
    public AchievementProgress retrieve(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            403,
            "成长账号无效"
        );
        try {
            String body = JSON.writeValueAsString(new Request());
            long calendarStarted = System.currentTimeMillis();
            var calendar = calendars.retrieve(
                tokens.issue(account, GrowthBridgeTokens.CALENDAR_PROGRESS, body),
                body
            );
            if (calendar == null) throw new IllegalArgumentException();
            verifyObservation(calendar.observedAt(), calendarStarted, System.currentTimeMillis());
            long diaryStarted = System.currentTimeMillis();
            var diary = diaries.retrieve(
                tokens.issue(account, GrowthBridgeTokens.DIARY_PROGRESS, body),
                body
            );
            if (diary == null) throw new IllegalArgumentException();
            verifyObservation(diary.observedAt(), diaryStarted, System.currentTimeMillis());
            return new AchievementProgress(
                calendar.completedPlanCount(),
                diary.diaryEntryCount(),
                calendar.observedAt(),
                diary.observedAt()
            );
        } catch (Exception failure) {
            // 不把 Feign 异常中的响应、凭据、URL 或数据库细节传播到公共边界。
            throw new ApiException(503, "成长进度暂不可用，请稍后重试");
        }
    }

    /** 观测时间应落在本次请求前后窗口内，允许提供方与调用方相差最多 5 秒。 */
    private static void verifyObservation(long observedAt, long startedAt, long finishedAt) {
        if (
            observedAt < startedAt - CLOCK_SKEW_MILLIS ||
            observedAt > finishedAt + CLOCK_SKEW_MILLIS
        ) throw new IllegalArgumentException("Stale or future progress observation");
    }
}
