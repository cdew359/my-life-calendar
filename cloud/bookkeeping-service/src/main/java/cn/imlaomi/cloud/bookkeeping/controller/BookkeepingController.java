package cn.imlaomi.cloud.bookkeeping.controller;

import cn.imlaomi.cloud.bookkeeping.dto.BookkeepingDtos.*;
import cn.imlaomi.cloud.bookkeeping.entity.BookCategoryEntity;
import cn.imlaomi.cloud.bookkeeping.service.*;
import cn.imlaomi.cloud.common.config.ApiSecurity;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** 当前登录用户的个人记账接口。 */
@RestController
@RequestMapping("/api/bookkeeping")
public class BookkeepingController {

    private final BookkeepingService service;
    private final BookkeepingStatisticsService statistics;

    /** 注入收支与月度统计业务。 */
    public BookkeepingController(
        BookkeepingService service,
        BookkeepingStatisticsService statistics
    ) {
        this.service = service;
        this.statistics = statistics;
    }

    /** 查询已登录账号的记账能力，不初始化账本。 */
    @GetMapping("/capabilities")
    public Capabilities capabilities() {
        return new Capabilities("bookkeeping-v1", "CNY", List.of("FAMILY", "PERSONAL"));
    }

    /** 初始化或读取当前用户的唯一账本和分类。 */
    @PutMapping("/ledger")
    public LedgerResponse initialize(@RequestAttribute(ApiSecurity.ACCOUNT) String account) {
        return service.initialize(account);
    }

    /** 读取当前账本的固定分类。 */
    @GetMapping("/categories")
    public List<BookCategoryEntity> categories(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam(required = false) String type
    ) {
        return service.categories(account, type);
    }

    /** 分页筛选当前用户的月度流水。 */
    @GetMapping("/transactions")
    public TransactionPage list(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam String month,
        @RequestParam(required = false) String type,
        @RequestParam(required = false) String categoryId,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String scope
    ) {
        return service.list(account, month, type, categoryId, page, pageSize, scope);
    }

    /** 新增收支，重复请求不重复入账。 */
    @PostMapping("/transactions")
    public TransactionResponse create(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestBody CreateRequest body
    ) {
        return service.create(account, body);
    }

    /** 按预期版本修改当前用户流水。 */
    @PutMapping("/transactions/{id}")
    public TransactionResponse update(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable String id,
        @RequestBody UpdateRequest body
    ) {
        return service.update(account, id, body);
    }

    /** 按预期版本逻辑删除当前用户流水。 */
    @DeleteMapping("/transactions/{id}")
    public TransactionResponse delete(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @PathVariable String id,
        @RequestBody DeleteRequest body
    ) {
        return service.delete(account, id, body);
    }

    /** 查询整月收入、支出、结余和支出分类分布。 */
    @GetMapping("/statistics/monthly")
    public MonthlyStatistics monthly(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam String month,
        @RequestParam(required = false) String scope
    ) {
        return statistics.monthly(account, month, scope);
    }

    /** 查询所选日期的收入和支出，不为读取创建账本。 */
    @GetMapping("/statistics/daily")
    public DailyStatistics daily(
        @RequestAttribute(ApiSecurity.ACCOUNT) String account,
        @RequestParam String date,
        @RequestParam(required = false) String scope
    ) {
        return statistics.daily(account, date, scope);
    }
}
