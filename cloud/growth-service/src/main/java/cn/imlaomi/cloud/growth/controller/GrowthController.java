package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.GrowthReadDtos.*;
import cn.imlaomi.cloud.growth.service.GrowthQueryService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 登录后的成长能力、个人总览与钱包流水只读入口。 */
@RestController
@RequestMapping("/api/growth")
public class GrowthController {

    private final GrowthQueryService service;

    /** 注入三个只读接口的业务入口。 */
    public GrowthController(GrowthQueryService service) {
        this.service = service;
    }

    /** 查看已支持的成长功能，不初始化钱包或检查实时依赖健康。 */
    @GetMapping("/capabilities")
    public ResponseEntity<Capabilities> capabilities(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.capabilities(account));
    }

    /** 查看本人白白币余额、钱包版本及已解锁成就数量，不发放奖励。 */
    @GetMapping("/overview")
    public ResponseEntity<Overview> overview(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.overview(account));
    }

    /** 按版本游标分页查看本人钱包历史流水，可筛选来源。 */
    @GetMapping("/wallet/transactions")
    public ResponseEntity<TransactionPage> transactions(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam(required = false) String beforeVersion,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sourceType
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.transactions(account, beforeVersion, pageSize, sourceType));
    }
}
