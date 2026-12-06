package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.AchievementListResponse;
import cn.imlaomi.cloud.growth.dto.AchievementRefreshResponse;
import cn.imlaomi.cloud.growth.service.AchievementQueryService;
import cn.imlaomi.cloud.growth.service.AchievementRefreshEndpointService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 已登录用户的成就查询与刷新入口，账号只取登录过滤器写入的请求属性。 */
@RestController
@RequestMapping("/api/growth/achievements")
public class AchievementController {

    private final AchievementQueryService service;
    private final AchievementRefreshEndpointService refresh;

    /** 注入只读查询与显式刷新业务。 */
    public AchievementController(
        AchievementQueryService service,
        AchievementRefreshEndpointService refresh
    ) {
        this.service = service;
        this.refresh = refresh;
    }

    /** 查看本人的成就规则、可信进度和已解锁记录，不发放奖励。 */
    @GetMapping
    public ResponseEntity<AchievementListResponse> list(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(account));
    }

    /** 核对本人成就并发放尚未领取的奖励，部分完成时明确返回待确认项。 */
    @PostMapping(value = "/refresh", consumes = "application/json")
    public ResponseEntity<AchievementRefreshResponse> refresh(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody byte[] body
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(refresh.refresh(account, body));
    }
}
