package cn.imlaomi.cloud.calendar.client;

import cn.imlaomi.cloud.common.dto.WeeklySources.Diaries;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "diary-service", contextId = "weeklyDiary")
public interface WeeklyDiaryClient {
    /** 按签名周一日期获取当前用户统计。 */
    @PostMapping(value = "/internal/weekly/diary", consumes = "text/plain")
    Diaries read(@RequestHeader("X-Weekly-Token") String token, @RequestBody String week);
}
