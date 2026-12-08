package cn.imlaomi.cloud.growth;

import org.springframework.boot.test.context.SpringBootTest;

/** 使用 H2 执行完整真实业务与持久化契约，MySQL 会重复运行同一组验收。 */
@SpringBootTest(
    classes = BadgeShopFixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:badge-shop-business;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql,classpath:/badge-shop-test-schema.sql",
    }
)
class BadgeShopTransactionTest extends BadgeShopContract {}
