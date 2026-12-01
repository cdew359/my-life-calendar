package cn.imlaomi.cloud.bookkeeping;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** 独立运行个人收支和统计业务。 */
@SpringBootApplication(
    scanBasePackages = { "cn.imlaomi.cloud.bookkeeping", "cn.imlaomi.cloud.common" }
)
@EnableFeignClients
@MapperScan("cn.imlaomi.cloud.bookkeeping.dao")
public class BookkeepingApplication {

    /** 启动记账服务，不加载日历合并、AI 或 ES 业务。 */
    public static void main(String[] args) {
        SpringApplication.run(BookkeepingApplication.class, args);
    }
}
