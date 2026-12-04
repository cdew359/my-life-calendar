package cn.imlaomi.cloud.diary.config;

import cn.imlaomi.cloud.common.util.GrowthBridgeTokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 日记服务的成长内部鉴权配置，与用户登录和 AI 桥接配置分离。 */
@Configuration
public class DiaryGrowthConfig {

    /** 将成长验签工具交给 Spring 管理，缺失密钥时保留旧日记启动能力。 */
    @Bean
    GrowthBridgeTokens growthBridgeTokens(@Value("${GROWTH_BRIDGE_SECRET:}") String secret) {
        return new GrowthBridgeTokens(secret);
    }
}
