package cn.imlaomi.cloud.growth;

import cn.imlaomi.cloud.growth.dao.CoinPoolDao;
import cn.imlaomi.cloud.growth.service.*;
import java.time.Instant;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** 真实 DAO 与事务业务最小上下文；不连接 Nacos、用户服务或调度。 */
@TestComponent
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@MapperScan("cn.imlaomi.cloud.growth.dao")
@Import({
    WalletService.class,
    CoinIssuanceService.class,
    CoinClaimTransactionService.class,
    CoinRequestReadService.class,
    CoinRequestQueryService.class,
})
class CoinClaimFixture {

    /** 测试时钟支持固定边界与顺序变化，未固定时仍读取真实数据库。 */
    @Bean
    TestClock coinTestClock(CoinPoolDao pools) {
        return new TestClock(pools);
    }

    /** 只替换时间，不替换 Mapper、SQL、事务或钱包业务。 */
    static class TestClock extends CoinDatabaseClock {

        volatile Instant fixed;
        final ConcurrentLinkedQueue<Instant> readings = new ConcurrentLinkedQueue<>();

        /** 保留真实数据库查询，供 MySQL 实际时间映射验证。 */
        TestClock(CoinPoolDao pools) {
            super(pools);
        }

        /** 优先消费明确时间序列，再使用固定时刻或真实数据库时钟。 */
        @Override
        public Instant now() {
            var next = readings.poll();
            return next != null ? next : fixed != null ? fixed : super.now();
        }
    }
}
