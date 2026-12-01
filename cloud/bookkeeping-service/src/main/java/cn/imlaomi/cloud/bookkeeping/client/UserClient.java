package cn.imlaomi.cloud.bookkeeping.client;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.*;

/** 通过服务发现访问既有账号接口。 */
@FeignClient(name = "user-service", configuration = UserClient.Internal.class)
public interface UserClient {
    /** 检查签名令牌对应的账号是否仍存在。 */
    @GetMapping("/internal/accounts/{id}")
    AccountExistsResponse exists(@PathVariable("id") String id);

    class Internal {

        /** 内部凭据只附加到账号服务的 Feign 请求。 */
        @Bean
        RequestInterceptor internalHeader(@Value("${cloud.internal-key}") String key) {
            return template -> template.header("X-Internal-Key", key);
        }
    }
}
