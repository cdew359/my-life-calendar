package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.service.BadgeShopService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 当前登录用户的商城、购买结果和徽章展示入口。 */
@RestController
public class BadgeShopController {

    private final BadgeShopService service;

    /** 注入商城业务，不让 Controller 直接访问 DAO。 */
    public BadgeShopController(BadgeShopService service) {
        this.service = service;
    }

    /** 查询已上架徽章，包含售罄商品。 */
    @GetMapping("/api/growth/shop/badges")
    public ResponseEntity<Catalog> catalog(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam(required = false) String afterCode,
        @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.catalog(account, afterCode, pageSize));
    }

    /** 使用白白币购买一枚徽章，重复请求返回原结果。 */
    @PostMapping(value = "/api/growth/shop/purchases", consumes = "application/json")
    public ResponseEntity<PurchaseResponse> purchase(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody byte[] body
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.purchase(account, body));
    }

    /** 查询本人购买结果，超时后用原请求编号核对。 */
    @GetMapping("/api/growth/shop/purchases/{requestId}")
    public ResponseEntity<PurchaseResponse> result(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable String requestId
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.result(account, requestId));
    }

    /** 查询本人已购徽章及当前展示选择。 */
    @GetMapping("/api/growth/badges/mine")
    public ResponseEntity<Mine> mine(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam(required = false) String afterCode,
        @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.mine(account, afterCode, pageSize));
    }

    /** 设置或取消日历上展示的本人徽章。 */
    @PutMapping(value = "/api/growth/badges/display", consumes = "application/json")
    public ResponseEntity<Display> display(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody byte[] body
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(service.display(account, body));
    }
}
