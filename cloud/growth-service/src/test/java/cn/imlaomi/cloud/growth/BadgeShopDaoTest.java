package cn.imlaomi.cloud.growth;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Configuration;

/** H2 数据层契约，禁止装配业务初始化器、HTTP、Feign 或生产配置。 */
@SpringBootTest(
    classes = BadgeShopDaoTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-badge-shop;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql,classpath:/badge-shop-test-schema.sql",
    }
)
class BadgeShopDaoTest extends BadgeShopDaoContract {

    /** 仅使用真实 Mapper、数据库连接池及自动事务管理器。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    static class Fixture {}
}
