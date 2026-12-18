package cn.imlaomi.cloud.calendar.service;

import cn.imlaomi.cloud.calendar.dao.WeeklyDao;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "weekly.scheduler.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class WeeklyScheduler {

    private final WeeklyDao dao;
    private final WeeklyQueue queue;
    private final WeeklyWorker worker;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r ->
        new Thread(r, "weekly-reports")
    );

    /** 业务任务在专用单线程执行，不阻塞共享调度线程。 */
    public WeeklyScheduler(WeeklyDao dao, WeeklyQueue queue, WeeklyWorker worker) {
        this.dao = dao;
        this.queue = queue;
        this.worker = worker;
    }

    /** 持久化的到期时间同时覆盖周日初稿、周一复核、重试和停机补发。 */
    @Scheduled(initialDelay = 15000, fixedDelay = 15000)
    public void poll() {
        if (!running.compareAndSet(false, true)) return;
        pool.execute(() -> {
            try {
                long now = System.currentTimeMillis();
                for (var s : dao.due(now)) queue.dispatch(s, now);
                for (int i = 0; i < 12; i++) if (!worker.runOne()) break;
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(WeeklyScheduler.class).warn(
                    "Weekly dispatch failed: {}",
                    e.getClass().getSimpleName()
                );
            } finally {
                running.set(false);
            }
        });
    }

    /** 停止后未完成的租约可由后续实例接管。 */
    @PreDestroy
    public void close() {
        pool.shutdownNow();
    }
}
