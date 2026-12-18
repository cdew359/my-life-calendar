package cn.imlaomi.cloud.calendar.service;

import static cn.imlaomi.cloud.calendar.dto.Weekly.*;

import cn.imlaomi.cloud.calendar.dao.WeeklyDao;
import cn.imlaomi.cloud.common.exception.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WeeklyQueue {

    private final WeeklyDao dao;

    /** 独立事务只做本地队列更新。 */
    public WeeklyQueue(WeeklyDao dao) {
        this.dao = dao;
    }

    /** 关闭与取消任务在同一事务内完成。 */
    @Transactional
    public void change(String account, boolean enabled, long revision, long now) {
        var week = firstWeek(now);
        var s = new Settings(account, enabled, week, initial(week), revision);
        dao.init(s);
        var old = dao.settings(account);
        if (old.revision() != revision) throw new ApiException(409, "授权设置已变化，请刷新");
        if (old.enabled() == enabled) return;
        if (dao.change(s) != 1) throw new ApiException(409, "授权设置已变化，请刷新");
        if (!enabled) dao.cancel(account);
    }

    /** 仅补齐本周缺失的模板。连点和网络重试不会重置已领取的任务。 */
    @Transactional
    public void generateCurrent(String account, long revision, long now) {
        var s = dao.lockSettings(account);
        if (s == null || !s.enabled() || s.revision() != revision) throw new ApiException(
            409,
            "请刷新并确认已开启自动周报"
        );
        var week = currentWeek(now);
        // 周日晚首次开启时，补上本周一轮复核。更早的待补任务仍按原顺序处理。
        if (now >= initial(week) && s.due() != review(week) && !s.week().isBefore(week)) {
            dao.advance(s, week, review(week));
        }
        for (Kind kind : Kind.values()) {
            var key = new Key(account, week, kind);
            if (dao.get(key) == null) dao.enqueue(key, now);
        }
    }

    /** 锁住该账号的调度游标。错过初稿和复核时一次生成完整周。 */
    @Transactional
    public void dispatch(Settings s, long now) {
        if (!s.enabled() || s.due() > now) return;
        boolean full = now >= review(s.week());
        var next = full ? s.week().plusWeeks(1) : s.week();
        if (dao.advance(s, next, full ? initial(next) : review(next)) != 1) return;
        for (Kind kind : Kind.values()) dao.enqueue(new Key(s.account(), s.week(), kind), now);
    }
}
