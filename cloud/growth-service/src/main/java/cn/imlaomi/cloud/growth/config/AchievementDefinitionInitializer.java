package cn.imlaomi.cloud.growth.config;

import cn.imlaomi.cloud.growth.service.AchievementDefinitionService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** 已有表结构准备好后补缺默认定义，不负责建表或修改原有配置。 */
@Component
public class AchievementDefinitionInitializer implements ApplicationRunner {

    private final AchievementDefinitionService definitions;

    /** 注入带事务代理的业务服务，保证初始化异常时整批回滚。 */
    public AchievementDefinitionInitializer(AchievementDefinitionService definitions) {
        this.definitions = definitions;
    }

    /** 应用启动时调用补缺业务，数据库或表缺失时让启动明确失败。 */
    @Override
    public void run(ApplicationArguments args) {
        definitions.initializeDefaults();
    }
}
