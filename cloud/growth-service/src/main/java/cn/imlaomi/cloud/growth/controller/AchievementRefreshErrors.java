package cn.imlaomi.cloud.growth.controller;

import cn.imlaomi.cloud.common.dto.ApiErrorResponse;
import cn.imlaomi.cloud.growth.exception.AchievementRefreshThrottled;
import cn.imlaomi.cloud.growth.exception.BadgePurchaseThrottled;
import cn.imlaomi.cloud.growth.exception.CoinClaimThrottled;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 为成长服务各写入口的限流和媒体类型错误补充响应，其余异常仍使用共享处理。 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class AchievementRefreshErrors {

    /** 商城流量受限返回等待时间，不保存售罄订单。 */
    @ExceptionHandler(BadgePurchaseThrottled.class)
    public ResponseEntity<ApiErrorResponse> purchaseThrottled(BadgePurchaseThrottled failure) {
        return ResponseEntity.status(429)
            .header("Retry-After", Long.toString(failure.retryAfterSeconds()))
            .cacheControl(CacheControl.noStore())
            .body(new ApiErrorResponse(failure.getMessage()));
    }

    /** 抢币流量受限返回等待时间，不与库存耗尽混淆。 */
    @ExceptionHandler(CoinClaimThrottled.class)
    public ResponseEntity<ApiErrorResponse> coinThrottled(CoinClaimThrottled failure) {
        return ResponseEntity.status(429)
            .header("Retry-After", Long.toString(failure.retryAfterSeconds()))
            .cacheControl(CacheControl.noStore())
            .body(new ApiErrorResponse(failure.getMessage()));
    }

    /** 请求必须明确声明 JSON 类型，避免把媒体类型错误误报成服务故障。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> unsupported(
        HttpMediaTypeNotSupportedException failure
    ) {
        return ResponseEntity.status(415)
            .cacheControl(CacheControl.noStore())
            .body(new ApiErrorResponse("请使用 application/json"));
    }

    /** 提示账号多久后可再次刷新，禁止缓存该限流结果。 */
    @ExceptionHandler(AchievementRefreshThrottled.class)
    public ResponseEntity<ApiErrorResponse> throttled(AchievementRefreshThrottled failure) {
        return ResponseEntity.status(429)
            .header("Retry-After", Long.toString(failure.retryAfterSeconds()))
            .cacheControl(CacheControl.noStore())
            .body(new ApiErrorResponse(failure.getMessage()));
    }
}
