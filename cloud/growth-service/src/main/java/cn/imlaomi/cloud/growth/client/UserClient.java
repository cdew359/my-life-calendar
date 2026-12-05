package cn.imlaomi.cloud.growth.client;

import cn.imlaomi.cloud.common.dto.AccountExistsResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** 使用固定内部接口确认已验签的登录账号仍然存在。 */
@FeignClient(
    name = "user-service",
    contextId = "growthUser",
    configuration = GrowthUserFeignConfig.class
)
public interface UserClient {
    /** 查询签名账号的存在状态，不接收或转发客户端登录令牌。 */
    @GetMapping("/internal/accounts/{id}")
    AccountExistsResponse exists(@PathVariable("id") String id);
}
