package cn.imlaomi.cloud.growth;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Configuration;

/** H2 基础契约，不加载业务初始化器、HTTP、Feign 或真实用户配置。 */
@SpringBootTest(
    classes = CoinPoolDaoTest.Fixture.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=classpath:/growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:growth-coin-pool;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.schema-locations=classpath:/wallet-test-schema.sql,classpath:/coin-pool-test-schema.sql",
    }
)
class CoinPoolDaoTest extends CoinPoolDaoContract {

    /** 只装配真实 Mapper、连接池和自动事务管理器。 */
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan("cn.imlaomi.cloud.growth.dao")
    static class Fixture {}
}
