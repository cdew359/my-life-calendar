package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse;
import cn.imlaomi.cloud.growth.service.CoinRequestQueryService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** 已登录用户核对本人领取请求结果的入口。 */
@RestController
public class CoinRequestController {

    private final CoinRequestQueryService service;

    /** 注入本人请求的只读查询业务。 */
    public CoinRequestController(CoinRequestQueryService service) {
        this.service = service;
    }

    /** 查询本人一次抢币的结果，未查到返回 UNKNOWN，不补发白白币。 */
    @GetMapping("/api/growth/requests/{requestId}")
    public ResponseEntity<CoinRequestResponse> get(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable("requestId") String requestId
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.get(account, requestId));
    }
}
