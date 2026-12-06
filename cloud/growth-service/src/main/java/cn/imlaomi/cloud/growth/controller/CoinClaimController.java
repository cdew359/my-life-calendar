package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.CoinClaimResponse;
import cn.imlaomi.cloud.growth.service.CoinClaimEndpointService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 登录用户主动领取发行池资源的唯一公开写入口。 */
@RestController
public class CoinClaimController {

    private final CoinClaimEndpointService service;

    /** 注入事务外领取编排业务。 */
    public CoinClaimController(CoinClaimEndpointService service) {
        this.service = service;
    }

    /** 抢领一枚白白币，重复请求返回原终态，不重复扣库存或入账。 */
    @PostMapping(value = "/api/growth/coin-claims", consumes = "application/json")
    public ResponseEntity<CoinClaimResponse> claim(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody byte[] body
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.claim(account, body));
    }
}
