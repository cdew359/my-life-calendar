package cn.imlaomi.cloud.growth;

import cn.imlaomi.cloud.growth.client.CalendarProgressClient;
import cn.imlaomi.cloud.growth.client.DiaryProgressClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** 独立启动成长服务，后续逐步接入成就、白白币和徽章商城。 */
@SpringBootApplication
@MapperScan("cn.imlaomi.cloud.growth.dao")
@EnableFeignClients(
    basePackageClasses = { CalendarProgressClient.class, DiaryProgressClient.class }
)
public class GrowthApplication {

    /** 启动成长服务，读取配置并在已有成就表中补齐缺失的默认定义。 */
    public static void main(String[] args) {
        SpringApplication.run(GrowthApplication.class, args);
    }
}
