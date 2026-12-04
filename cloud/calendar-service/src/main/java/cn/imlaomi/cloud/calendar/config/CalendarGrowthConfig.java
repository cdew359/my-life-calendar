package cn.imlaomi.cloud.calendar.config;

import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 日历服务的成长内部调用配置，与登录及 AI 桥接密钥分离。 */
@Configuration
public class CalendarGrowthConfig {

    /** 注册成长验签工具；未配置时不阻止旧日历启动，调用内部统计接口会明确失败。 */
    @Bean
    GrowthBridgeTokens growthBridgeTokens(@Value("${GROWTH_BRIDGE_SECRET:}") String secret) {
        return new GrowthBridgeTokens(secret);
    }
}
