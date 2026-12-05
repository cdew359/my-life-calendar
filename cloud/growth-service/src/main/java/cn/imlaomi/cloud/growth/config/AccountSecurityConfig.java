package cn.imlaomi.cloud.growth.config;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.common.config.BodyLimit;
import cn.imlaomi.cloud.common.exception.ApiErrors;
import cn.imlaomi.cloud.common.security.AccountResolver;
import cn.imlaomi.cloud.growth.client.UserClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** 显式接入共享登录过滤器、正文限制与统一错误处理。 */
@Configuration
@Import({ ApiSecurity.class, BodyLimit.class, ApiErrors.class })
public class AccountSecurityConfig {

    /** 只查询合法的签名账号，每次重新确认，依赖故障由过滤器区分为 503。 */
    @Bean
    AccountResolver growthAccounts(UserClient users) {
        return account -> {
            if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) return false;
            var response = users.exists(account);
            if (response == null) throw new IllegalStateException("Invalid account response");
            return response.exists();
        };
    }
}
