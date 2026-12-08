package cn.imlaomi.cloud.growth;

import cn.imlaomi.cloud.growth.dao.CoinClaimLimitDao;
import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.service.*;
import java.time.Instant;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.*;

/** 真实 Mapper、资金与商城事务；不导入业务初始化器、注册或调度。 */
@TestComponent
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@MapperScan("cn.imlaomi.cloud.growth.dao")
@Import({
    WalletService.class,
    BadgeShopReadService.class,
    BadgePurchaseTransactionService.class,
    BadgeDisplayTransactionService.class,
    BadgeShopService.class,
    BadgePurchaseRateLimiter.class,
    CoinClaimLimitDao.class,
})
class BadgeShopFixture {

    /** 与已有奖励时钟保持同一时间线，所有业务 SQL 仍真实执行。 */
    @Bean
    TestClock badgeClock(CoinPoolDao pools) {
        return new TestClock(pools);
    }

    /** 仅替换时刻，所有 SQL 与 Spring 事务均真实执行。 */
    static class TestClock extends CoinDatabaseClock {

        volatile Instant fixed;
        volatile boolean databaseClock;

        /** 保留与生产一致的依赖签名。 */
        TestClock(CoinPoolDao pools) {
            super(pools);
        }

        /** 返回可由测试调整的固定时刻。 */
        @Override
        public Instant now() {
            return fixed != null ? fixed : databaseClock ? super.now() : Instant.now();
        }
    }
}
