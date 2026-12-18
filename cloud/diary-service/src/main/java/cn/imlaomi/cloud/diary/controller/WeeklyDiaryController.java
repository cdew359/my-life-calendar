package cn.imlaomi.cloud.diary.controller;

import cn.imlaomi.cloud.common.dto.WeeklySources;
import cn.imlaomi.cloud.common.dto.WeeklySources.Diaries;
import cn.imlaomi.cloud.diary.dao.WeeklyDiaryDao;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class WeeklyDiaryController {

    private final WeeklyDiaryDao dao;
    private final String secret;

    /** 周报独立签名密钥缺失时拒绝调用。 */
    public WeeklyDiaryController(
        WeeklyDiaryDao dao,
        @Value("${WEEKLY_BRIDGE_SECRET:}") String secret
    ) {
        this.dao = dao;
        this.secret = secret;
    }

    /** 仅允许签名账号读取指定周及其上一周。 */
    @PostMapping(value = "/internal/weekly/diary", consumes = "text/plain")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Diaries read(
        @RequestHeader(value = "X-Weekly-Token", required = false) String token,
        @RequestBody String body
    ) {
        var p = WeeklySources.verify(secret, WeeklySources.DIARY, token, body);
        var w = p.start();
        return dao.counts(
            p.account(),
            w.minusWeeks(1).toString(),
            w.toString(),
            w.plusWeeks(1).toString(),
            "[^\\x{0}-\\x{20}]"
        );
    }
}
