package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.config.ApiSecurity;
import cn.imlaomi.cloud.growth.dto.AchievementListResponse;
import cn.imlaomi.cloud.growth.service.AchievementQueryService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 已登录用户的成就查询入口，账号只取登录过滤器写入的请求属性。 */
@RestController
@RequestMapping("/api/growth/achievements")
public class AchievementController {

    private final AchievementQueryService service;

    /** 注入只读成就查询业务。 */
    public AchievementController(AchievementQueryService service) {
        this.service = service;
    }

    /** 查看本人的成就规则、可信进度和已解锁记录，不发放奖励。 */
    @GetMapping
    public ResponseEntity<AchievementListResponse> list(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(account));
    }
}
