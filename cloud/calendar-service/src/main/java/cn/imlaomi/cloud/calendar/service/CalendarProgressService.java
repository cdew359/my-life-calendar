package cn.imlaomi.cloud.calendar.service;

import cn.imlaomi.cloud.calendar.dao.CalendarStateDao;
import cn.imlaomi.cloud.calendar.dto.CalendarPlanProgress;
import cn.imlaomi.cloud.calendar.util.CalendarProgressJson;
import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.CalendarProgressResponse;
import cn.imlaomi.cloud.common.exception.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 读取当前账号云端计划的可信进度，不修改日历、不评估成就或发放奖励。 */
@Service
public class CalendarProgressService {

    private final CalendarStateDao states;

    /** 注入原有按账号查询的 MyBatis DAO，不读取其他账号快照。 */
    public CalendarProgressService(CalendarStateDao states) {
        this.states = states;
    }

    /** 统计本人有效已完成计划并按 ID 去重；缺失快照为零，读取失败不伪装成零。 */
    @Transactional(readOnly = true)
    public CalendarProgressResponse retrieve(String account) {
        try {
            var state = states.find(account);
            long count =
                state == null
                    ? 0
                    : CalendarProgressJson.read(state.payload())
                          .stream()
                          .filter(plan -> plan.done() && !plan.deleted() && !plan.receivedShare())
                          .map(CalendarPlanProgress::id)
                          .distinct()
                          .count();
            return new CalendarProgressResponse(count, System.currentTimeMillis());
        } catch (Exception failure) {
            throw new ApiException(503, "日历进度暂不可用");
        }
    }
}
