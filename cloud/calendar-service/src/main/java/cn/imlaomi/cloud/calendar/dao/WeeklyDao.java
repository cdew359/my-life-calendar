package cn.imlaomi.cloud.calendar.dao;

import cn.imlaomi.cloud.calendar.dto.Weekly.*;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WeeklyDao {
    /** 获取授权和调度点。 */
    @Select(
        "SELECT account_id,enabled,next_week,next_due,revision FROM cloud_weekly_settings WHERE account_id=#{account}"
    )
    Settings settings(@Param("account") String account);

    /** 与定时派发、授权变更按同一账号串行处理。 */
    @Select(
        "SELECT account_id,enabled,next_week,next_due,revision FROM cloud_weekly_settings WHERE account_id=#{account} FOR UPDATE"
    )
    Settings lockSettings(@Param("account") String account);

    /** 首次设置时初始化。 */
    @Insert(
        "INSERT IGNORE INTO cloud_weekly_settings VALUES(#{s.account},false,#{s.week},#{s.due},0)"
    )
    int init(@Param("s") Settings s);

    /** 旧设备不能重新启用已撤销的授权。 */
    @Update(
        "UPDATE cloud_weekly_settings SET enabled=#{s.enabled},next_week=#{s.week},next_due=#{s.due},revision=revision+1 WHERE account_id=#{s.account} AND revision=#{s.revision}"
    )
    int change(@Param("s") Settings s);

    /** 按到期时间分批调度。 */
    @Select(
        "SELECT account_id,enabled,next_week,next_due,revision FROM cloud_weekly_settings WHERE enabled=true AND next_due<=#{now} ORDER BY next_due LIMIT 10"
    )
    List<Settings> due(@Param("now") long now);

    /** 在派发事务中推进游标。 */
    @Update(
        "UPDATE cloud_weekly_settings SET next_week=#{week},next_due=#{due} WHERE account_id=#{s.account} AND enabled=true AND next_due=#{s.due} AND revision=#{s.revision}"
    )
    int advance(@Param("s") Settings s, @Param("week") LocalDate week, @Param("due") long due);

    /** 复核沿用原报告，保留手写内容。 */
    @Insert(
        "INSERT INTO cloud_weekly_report(account_id,week_start,kind,phase,next_run,task_id) VALUES(#{k.account},#{k.week},#{k.kind},'QUEUED',#{now},UUID()) ON DUPLICATE KEY UPDATE phase='QUEUED',task_id=UUID(),next_run=#{now},lease_id=NULL,attempts=0"
    )
    int enqueue(@Param("k") Key k, @Param("now") long now);

    /** 撤销时使所有在途任务失效。 */
    @Update(
        "UPDATE cloud_weekly_report SET phase='STOPPED',next_run=NULL,lease_id=NULL WHERE account_id=#{account} AND next_run IS NOT NULL"
    )
    int cancel(@Param("account") String account);

    /** 到期租约允许重新接管。 */
    @Select(
        "SELECT account_id,week_start,kind FROM cloud_weekly_report WHERE next_run<=#{now} ORDER BY next_run,week_start,kind LIMIT 1"
    )
    Key candidate(@Param("now") long now);

    /** 条件争抢执行权。 */
    @Update(
        "UPDATE cloud_weekly_report SET lease_id=#{lease},next_run=#{until} WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND next_run<=#{now}"
    )
    int claim(
        @Param("k") Key k,
        @Param("lease") String lease,
        @Param("now") long now,
        @Param("until") long until
    );

    /** 发送前复核授权及执行权。 */
    @Select(
        "SELECT COUNT(*) FROM cloud_weekly_report WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND lease_id=#{lease} AND next_run>#{now} AND EXISTS(SELECT 1 FROM cloud_weekly_settings WHERE account_id=#{k.account} AND enabled=true)"
    )
    int authorized(@Param("k") Key k, @Param("lease") String lease, @Param("now") long now);

    /** 读取本人快照。 */
    @Select(
        "SELECT account_id,week_start,kind,phase,task_id,attempts,snapshot,cutoff,content_hash,ai_text,generated_at,draft,reflection,goal,version,unread FROM cloud_weekly_report WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind}"
    )
    Job get(@Param("k") Key k);

    /** 先保存统计，模型失败时仍可读。 */
    @Update(
        "UPDATE cloud_weekly_report SET snapshot=#{snapshot},cutoff=#{now},phase='GENERATING' WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND lease_id=#{lease} AND next_run>#{now}"
    )
    int stats(
        @Param("k") Key k,
        @Param("lease") String lease,
        @Param("now") long now,
        @Param("snapshot") String snapshot
    );

    /** 拒绝过期任务回写，独立保存人工版本。 */
    @Update(
        "UPDATE cloud_weekly_report SET phase=#{phase},next_run=NULL,lease_id=NULL,ai_text=#{text},content_hash=#{hash},generated_at=#{now},unread=true,version=version+1 WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND lease_id=#{lease} AND next_run>#{now}"
    )
    int complete(
        @Param("k") Key k,
        @Param("lease") String lease,
        @Param("now") long now,
        @Param("phase") String phase,
        @Param("text") String text,
        @Param("hash") String hash
    );

    /** 失败不覆盖已有正文。 */
    @Update(
        "UPDATE cloud_weekly_report SET phase=#{phase},next_run=#{retry},attempts=attempts+1,lease_id=NULL WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND lease_id=#{lease} AND next_run>#{now}"
    )
    int fail(
        @Param("k") Key k,
        @Param("lease") String lease,
        @Param("now") long now,
        @Param("phase") String phase,
        @Param("retry") Long retry
    );

    /** 以周为界每次取十二周。 */
    @Select(
        "SELECT week_start,kind,phase,unread FROM cloud_weekly_report WHERE account_id=#{account} AND week_start<#{before} ORDER BY week_start DESC,kind LIMIT 36"
    )
    List<Brief> list(@Param("account") String account, @Param("before") LocalDate before);

    /** 核对版本，避免同时编辑覆盖。 */
    @Update(
        "UPDATE cloud_weekly_report SET draft=#{e.draft},reflection=#{e.reflection},goal=#{e.goal},version=version+1,unread=false WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND version=#{e.version}"
    )
    int edit(@Param("k") Key k, @Param("e") Edit e);

    /** 只读过当前版本。 */
    @Update(
        "UPDATE cloud_weekly_report SET unread=false WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND version=#{version}"
    )
    int seen(@Param("k") Key k, @Param("version") long version);

    /** 重新统计已有报告。 */
    @Update(
        "UPDATE cloud_weekly_report SET phase='QUEUED',task_id=UUID(),next_run=#{now},attempts=0,lease_id=NULL WHERE account_id=#{k.account} AND week_start=#{k.week} AND kind=#{k.kind} AND lease_id IS NULL AND phase<>'QUEUED' AND EXISTS(SELECT 1 FROM cloud_weekly_settings WHERE account_id=#{k.account} AND enabled=true)"
    )
    int refresh(@Param("k") Key k, @Param("now") long now);
}
