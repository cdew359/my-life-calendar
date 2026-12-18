package cn.imlaomi.cloud.bookkeeping.dao;

import cn.imlaomi.cloud.common.dto.WeeklySources.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

public interface WeeklyBookDao {
    String FROM_BOOK = """
    FROM book_transaction t JOIN book_ledger l ON l.id=t.ledger_id
    JOIN book_category c ON c.ledger_id=l.id AND c.id=t.category_id
    WHERE l.owner_id=#{account} AND t.deleted_at IS NULL AND t.occurred_on >= #{start}
    AND t.occurred_on < #{end}
    """;

    /** 按天汇总两周的全部有效流水，不受客户端分页限制。 */
    @Select(
        "SELECT CAST(t.occurred_on AS CHAR(10)),t.type,COALESCE(t.scope,'UNCLASSIFIED'),c.name,SUM(t.amount_cent),COUNT(*) " +
            FROM_BOOK +
            " GROUP BY t.occurred_on,t.type,t.scope,c.name ORDER BY t.occurred_on,t.type,t.scope,c.name"
    )
    List<Group> groups(
        @Param("account") String account,
        @Param("start") java.time.LocalDate start,
        @Param("end") java.time.LocalDate end
    );

    /** 仅展示本周前三笔支出，备注绝不进入模型输入。 */
    @Select(
        "SELECT CAST(t.occurred_on AS CHAR(10)),c.name,t.amount_cent,t.remark " +
            FROM_BOOK +
            " AND t.type='EXPENSE' ORDER BY t.amount_cent DESC,t.occurred_on,t.id LIMIT 3"
    )
    List<Large> largest(
        @Param("account") String account,
        @Param("start") java.time.LocalDate start,
        @Param("end") java.time.LocalDate end
    );
}
