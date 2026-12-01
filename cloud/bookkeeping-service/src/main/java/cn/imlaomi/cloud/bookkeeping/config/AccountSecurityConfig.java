package cn.imlaomi.cloud.bookkeeping.config;

import cn.imlaomi.cloud.bookkeeping.client.UserClient;
import cn.imlaomi.cloud.common.security.AccountResolver;
import org.springframework.context.annotation.*;

@Configuration
public class AccountSecurityConfig {

    /** 交给公共过滤器校验账号；调用异常继续传播为 503。 */
    @Bean
    AccountResolver remoteAccounts(UserClient client) {
        return id -> client.exists(id).exists();
    }
}
