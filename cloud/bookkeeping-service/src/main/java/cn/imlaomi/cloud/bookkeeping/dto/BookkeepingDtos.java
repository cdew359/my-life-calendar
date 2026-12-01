package cn.imlaomi.cloud.bookkeeping.dto;

import cn.imlaomi.cloud.bookkeeping.entity.*;
import cn.imlaomi.cloud.bookkeeping.util.BookkeepingAmounts;
import cn.imlaomi.cloud.common.util.TextInputDeserializer;
import java.util.List;
import tools.jackson.databind.annotation.JsonDeserialize;

/** 记账接口的明确请求和响应协议。 */
public final class BookkeepingDtos {

    public record Capabilities(String capability, String currency) {}

    public record LedgerResponse(BookLedgerEntity ledger, List<BookCategoryEntity> categories) {}

    public record CreateRequest(
        String clientRequestId,
        String type,
        @JsonDeserialize(using = TextInputDeserializer.class) String amount,
        String categoryId,
        String occurredOn,
        String remark
    ) {}

    public record UpdateRequest(
        String type,
        @JsonDeserialize(using = TextInputDeserializer.class) String amount,
        String categoryId,
        String occurredOn,
        String remark,
        Long expectedVersion
    ) {}

    public record DeleteRequest(Long expectedVersion) {}

    public record TransactionResponse(
        String id,
        String type,
        String amount,
        String categoryId,
        String occurredOn,
        String remark,
        long version,
        long createdAt,
        long updatedAt,
        Long deletedAt
    ) {
        /** 仅返回显示所需字段，不暴露归属、指纹或内部请求身份。 */
        public static TransactionResponse from(BookTransactionEntity row) {
            return new TransactionResponse(
                row.id(),
                row.type(),
                BookkeepingAmounts.yuan(row.amountCent()),
                row.categoryId(),
                row.occurredOn().toString(),
                row.remark(),
                row.version(),
                row.createdAt(),
                row.updatedAt(),
                row.deletedAt()
            );
        }
    }

    public record TransactionPage(
        List<TransactionResponse> items,
        long total,
        int page,
        int pageSize
    ) {}

    public record CategoryExpense(
        String categoryId,
        String name,
        String amount,
        long count,
        String percentage
    ) {}

    public record MonthlyStatistics(
        String month,
        String currency,
        String income,
        String expense,
        String net,
        long incomeCount,
        long expenseCount,
        List<CategoryExpense> expenseByCategory
    ) {}

    public record DailyStatistics(
        String date,
        String currency,
        String income,
        String expense,
        long incomeCount,
        long expenseCount
    ) {}
}
