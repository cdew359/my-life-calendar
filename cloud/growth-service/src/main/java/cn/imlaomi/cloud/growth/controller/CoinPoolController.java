package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.CoinPoolResponse;
import cn.imlaomi.cloud.growth.service.CoinPoolQueryService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** 已登录用户查看全服白白币发行池的入口。 */
@RestController
public class CoinPoolController {

    private final CoinPoolQueryService service;

    /** 注入池状态只读查询业务。 */
    public CoinPoolController(CoinPoolQueryService service) {
        this.service = service;
    }

    /** 查看白白币库存、发行进度及下次发行时间，不发币、不领取。 */
    @GetMapping("/api/growth/coin-pool")
    public ResponseEntity<CoinPoolResponse> get(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(account));
    }
}
