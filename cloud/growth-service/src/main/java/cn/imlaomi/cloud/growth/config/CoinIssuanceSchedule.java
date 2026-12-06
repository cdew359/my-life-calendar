package cn.imlaomi.cloud.growth.config;

import cn.imlaomi.cloud.growth.service.CoinIssuanceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 显式开启后补偿每日发行；每次只处理一批，不重置缺失池或无限重试。 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "growth.coin.issuance-scheduler-enabled", havingValue = "true")
public class CoinIssuanceSchedule {

    private static final Logger LOG = LoggerFactory.getLogger(CoinIssuanceSchedule.class);
    private final CoinIssuanceService issuance;

    /** 注入独立发行代理，调度自身不持有数据库事务。 */
    public CoinIssuanceSchedule(CoinIssuanceService issuance) {
        this.issuance = issuance;
    }

    /** 启动时补一批，后续分钟检查继续推进长期停机的遗漏日期。 */
    @EventListener(ApplicationReadyEvent.class)
    public void startup() {
        compensate();
    }

    /** 每分钟检查补发，不依赖一次性 cron 唤醒必达。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void compensate() {
        try {
            if (!issuance.issueBatch()) LOG.warn("Coin issuance catch-up remains pending");
        } catch (RuntimeException failure) {
            LOG.warn("Coin issuance failed: {}", failure.getClass().getSimpleName());
        }
    }

    /** 固定北京时间每天 07:00 唤醒，多实例由数据库池锁及日期唯一键防重。 */
    @Scheduled(cron = "0 0 7 * * *", zone = "Asia/Shanghai")
    public void daily() {
        compensate();
    }
}
