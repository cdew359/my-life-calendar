package cn.imlaomi.cloud.growth.config;

import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 成长服务的内部凭据签发配置，未配置时保留配置读取但拒绝远程统计。 */
@Configuration
public class GrowthProgressConfig {

    /** 注入与两个统计提供方一致的成长专属密钥，不复用用户登录凭据。 */
    @Bean
    GrowthBridgeTokens growthBridgeTokens(@Value("${GROWTH_BRIDGE_SECRET:}") String secret) {
        return new GrowthBridgeTokens(secret);
    }
}
