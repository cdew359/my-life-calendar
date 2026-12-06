package cn.imlaomi.cloud.growth;

import org.springframework.boot.test.context.SpringBootTest;

/** H2 执行共享发行/领取业务契约，不用其锁行为代替 MySQL 验收。 */
@SpringBootTest(
    classes = CoinClaimFixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-claim-services;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/achievement-test-schema.sql,classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql",
    }
)
class CoinClaimServiceTest extends CoinClaimContract {}
