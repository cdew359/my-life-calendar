package cn.imlaomi.cloud.bookkeeping.dao;

import cn.imlaomi.cloud.bookkeeping.entity.*;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 所有流水和分类操作都显式限定当前账本。 */
public interface BookkeepingDao {
    /** 依靠 owner_id 唯一约束串行化并发初始化。 */
    int initialize(BookLedgerEntity ledger);
    /** 按已鉴权账号读取唯一账本。 */
    BookLedgerEntity ledger(@Param("owner") String owner);
    /** 幂等写入该账本的固定分类。 */
    int seed(BookCategoryEntity category);
    /** 查询账本内分类，可选收支类型。 */
    List<BookCategoryEntity> categories(@Param("ledger") String ledger, @Param("type") String type);
    /** 按账本和分类身份查询，禁止跨账本引用。 */
    BookCategoryEntity category(@Param("ledger") String ledger, @Param("id") String id);
    /** 使用请求唯一约束入账，不覆盖已有内容。 */
    int insert(BookTransactionEntity transaction);
    /** 查询同账本同请求对应的当前状态，包括删除标记。 */
    BookTransactionEntity byRequest(
        @Param("ledger") String ledger,
        @Param("request") String request
    );
    /** 读取当前账本内一笔记录，含删除状态供冲突判断。 */
    BookTransactionEntity transaction(@Param("ledger") String ledger, @Param("id") String id);
    /** 按账本、身份和版本原子更新有效流水。 */
    int update(@Param("row") BookTransactionEntity row, @Param("expected") long expected);
    /** 按归属和版本逻辑删除，不物理移除幂等凭据。 */
    int delete(
        @Param("ledger") String ledger,
        @Param("id") String id,
        @Param("expected") long expected,
        @Param("now") long now
    );
    /** 稳定分页查询当前月筛选结果。 */
    List<BookTransactionEntity> list(
        @Param("ledger") String ledger,
        @Param("start") LocalDate start,
        @Param("end") LocalDate end,
        @Param("type") String type,
        @Param("category") String category,
        @Param("offset") long offset,
        @Param("size") int size,
        @Param("scope") String scope
    );
    /** 对相同筛选条件统计总条数。 */
    long count(
        @Param("ledger") String ledger,
        @Param("start") LocalDate start,
        @Param("end") LocalDate end,
        @Param("type") String type,
        @Param("category") String category,
        @Param("scope") String scope
    );
    /** 一条 SQL 获取整月全部分组，所有汇总从同一快照推导。 */
    List<BookAggregateEntity> aggregate(
        @Param("ledger") String ledger,
        @Param("start") LocalDate start,
        @Param("end") LocalDate end,
        @Param("scope") String scope
    );
}
