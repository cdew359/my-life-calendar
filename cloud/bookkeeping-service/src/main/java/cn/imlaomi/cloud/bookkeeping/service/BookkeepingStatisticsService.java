package cn.imlaomi.cloud.bookkeeping.service;

import cn.imlaomi.cloud.bookkeeping.dao.BookkeepingDao;
import cn.imlaomi.cloud.bookkeeping.dto.BookkeepingDtos.*;
import cn.imlaomi.cloud.bookkeeping.entity.BookAggregateEntity;
import cn.imlaomi.cloud.bookkeeping.util.*;
import java.math.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class BookkeepingStatisticsService {

    private final BookkeepingDao dao;
    private final BookkeepingService service;

    /** 注入账本归属和聚合数据访问。 */
    public BookkeepingStatisticsService(BookkeepingDao dao, BookkeepingService service) {
        this.dao = dao;
        this.service = service;
    }

    /** 对当天有效流水做精确汇总；无账本返回空统计，不产生初始化写入。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DailyStatistics daily(String account, String value, String scope) {
        var day = BookkeepingRules.date(value);
        scope = BookkeepingRules.scopeFilter(scope);
        var ledger = dao.ledger(account);
        BigDecimal income = BigDecimal.ZERO,
            expense = BigDecimal.ZERO;
        long incomeCount = 0,
            expenseCount = 0;
        if (ledger != null) {
            var end = day.equals(java.time.LocalDate.of(9999, 12, 31)) ? null : day.plusDays(1);
            for (var group : dao.aggregate(ledger.id(), day, end, scope)) {
                if (group.type().equals("INCOME")) {
                    income = income.add(group.amountCent());
                    incomeCount += group.count();
                } else {
                    expense = expense.add(group.amountCent());
                    expenseCount += group.count();
                }
            }
        }
        return new DailyStatistics(
            day.toString(),
            "CNY",
            BookkeepingAmounts.yuan(income),
            BookkeepingAmounts.yuan(expense),
            incomeCount,
            expenseCount
        );
    }

    /** 同一快照中查询整月全部分组，再以 BigDecimal 推导概览和比例。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MonthlyStatistics monthly(String account, String month, String scope) {
        var period = BookkeepingRules.month(month);
        scope = BookkeepingRules.scopeFilter(scope);
        var groups = dao.aggregate(
            service.requireLedger(account).id(),
            period.atDay(1),
            BookkeepingRules.nextMonth(period),
            scope
        );
        BigDecimal income = BigDecimal.ZERO,
            expense = BigDecimal.ZERO;
        long incomeCount = 0,
            expenseCount = 0;
        for (var group : groups) {
            if (group.type().equals("INCOME")) {
                income = income.add(group.amountCent());
                incomeCount += group.count();
            } else {
                expense = expense.add(group.amountCent());
                expenseCount += group.count();
            }
        }
        List<CategoryExpense> categories = new ArrayList<>();
        var ordered = groups
            .stream()
            .filter(g -> g.type().equals("EXPENSE"))
            .sorted(
                Comparator.comparing(BookAggregateEntity::amountCent)
                    .reversed()
                    .thenComparing(BookAggregateEntity::categoryId)
            )
            .toList();
        for (var group : ordered)
            categories.add(
                new CategoryExpense(
                    group.categoryId(),
                    group.name(),
                    BookkeepingAmounts.yuan(group.amountCent()),
                    group.count(),
                    expense.signum() == 0
                        ? "0.0"
                        : group
                              .amountCent()
                              .multiply(BigDecimal.valueOf(100))
                              .divide(expense, 1, RoundingMode.HALF_UP)
                              .toPlainString()
                )
            );
        return new MonthlyStatistics(
            period.toString(),
            "CNY",
            BookkeepingAmounts.yuan(income),
            BookkeepingAmounts.yuan(expense),
            BookkeepingAmounts.yuan(income.subtract(expense)),
            incomeCount,
            expenseCount,
            List.copyOf(categories)
        );
    }
}
