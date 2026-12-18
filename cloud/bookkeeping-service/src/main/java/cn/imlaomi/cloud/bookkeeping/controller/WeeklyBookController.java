package cn.imlaomi.cloud.bookkeeping.controller;

import cn.imlaomi.cloud.bookkeeping.dao.WeeklyBookDao;
import cn.imlaomi.cloud.common.dto.WeeklySources;
import cn.imlaomi.cloud.common.dto.WeeklySources.Money;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class WeeklyBookController {

    private final WeeklyBookDao dao;
    private final String secret;

    /** 周报独立签名密钥缺失时拒绝调用。 */
    public WeeklyBookController(
        WeeklyBookDao dao,
        @Value("${WEEKLY_BRIDGE_SECRET:}") String secret
    ) {
        this.dao = dao;
        this.secret = secret;
    }

    /** 仅允许签名账号读取指定周及其上一周。 */
    @PostMapping(value = "/internal/weekly/bookkeeping", consumes = "text/plain")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Money read(
        @RequestHeader(value = "X-Weekly-Token", required = false) String token,
        @RequestBody String body
    ) {
        var p = WeeklySources.verify(secret, WeeklySources.BOOK, token, body);
        var w = p.start();
        return new Money(
            dao.groups(p.account(), w.minusWeeks(1), w.plusWeeks(1)),
            dao.largest(p.account(), w, w.plusWeeks(1))
        );
    }
}
