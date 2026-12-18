package cn.imlaomi.cloud.calendar.client;

import cn.imlaomi.cloud.common.dto.WeeklySources.Money;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "bookkeeping-service", contextId = "weeklyBook")
public interface WeeklyBookClient {
    /** 按签名周一日期获取当前用户统计。 */
    @PostMapping(value = "/internal/weekly/bookkeeping", consumes = "text/plain")
    Money read(@RequestHeader("X-Weekly-Token") String token, @RequestBody String week);
}
