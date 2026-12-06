package cn.imlaomi.cloud.bookkeeping.service;

import cn.imlaomi.cloud.bookkeeping.dao.BookkeepingDao;
import cn.imlaomi.cloud.bookkeeping.dto.BookkeepingDtos.*;
import cn.imlaomi.cloud.bookkeeping.entity.*;
import cn.imlaomi.cloud.bookkeeping.util.BookkeepingRules;
import cn.imlaomi.cloud.bookkeeping.util.BookkeepingRules.Input;
import cn.imlaomi.cloud.common.exception.ApiException;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** 账本、分类与收支写入业务，所有外部访问从鉴权账号确定归属。 */
@Service
public class BookkeepingService {

    private final BookkeepingDao dao;
    private static final List<String> INCOME = List.of("工资", "奖金", "其他收入");
    private static final List<String> EXPENSE = List.of(
        "餐饮",
        "交通",
        "购物",
        "居住",
        "医疗",
        "学习",
        "娱乐",
        "其他支出"
    );

    /** 注入受 Spring 事务管理的真实 MyBatis 代理。 */
    public BookkeepingService(BookkeepingDao dao) {
        this.dao = dao;
    }

    /** 在同一事务里创建唯一账本和分类，重复调用只读取既有记录。 */
    @Transactional
    public LedgerResponse initialize(String account) {
        dao.initialize(
            new BookLedgerEntity(
                UUID.randomUUID().toString(),
                account,
                "个人账本",
                "CNY",
                System.currentTimeMillis()
            )
        );
        BookLedgerEntity ledger = requireLedger(account);
        for (String type : List.of("INCOME", "EXPENSE")) {
            List<String> names = type.equals("INCOME") ? INCOME : EXPENSE;
            for (int i = 0; i < names.size(); i++) dao.seed(
                new BookCategoryEntity(
                    UUID.randomUUID().toString(),
                    ledger.id(),
                    type + "_" + i,
                    type,
                    names.get(i),
                    (type.equals("INCOME") ? 0 : 10) + i
                )
            );
        }
        return new LedgerResponse(ledger, dao.categories(ledger.id(), null));
    }

    /** 非初始化接口不隐式创建账本。 */
    public BookLedgerEntity requireLedger(String account) {
        var ledger = dao.ledger(account);
        if (ledger == null) throw new ApiException(404, "请先打开并初始化个人账本");
        return ledger;
    }

    /** 返回当前账本的固定分类。 */
    public List<BookCategoryEntity> categories(String account, String type) {
        return dao.categories(
            requireLedger(account).id(),
            type == null ? null : BookkeepingRules.type(type)
        );
    }

    /** 唯一约束防重复，重试比对原始指纹并返回当前状态。 */
    @Transactional
    public TransactionResponse create(String account, CreateRequest body) {
        String request = BookkeepingRules.uuid(body.clientRequestId());
        Input input = BookkeepingRules.input(
            body.type(),
            body.amount(),
            body.categoryId(),
            body.occurredOn(),
            body.remark(),
            body.scope()
        );
        String ledger = requireLedger(account).id();
        requireCategory(ledger, input);
        long now = System.currentTimeMillis();
        String fingerprint = BookkeepingRules.fingerprint(input);
        dao.insert(
            new BookTransactionEntity(
                UUID.randomUUID().toString(),
                ledger,
                request,
                fingerprint,
                input.type(),
                input.cents(),
                input.categoryId(),
                input.date(),
                input.remark(),
                1,
                now,
                now,
                null,
                input.scope()
            )
        );
        var saved = dao.byRequest(ledger, request);
        if (
            !saved.createFingerprint().equals(fingerprint) || saved.deletedAt() != null
        ) throw conflict();
        return TransactionResponse.from(saved);
    }

    /** 通过版本条件更新，防止两台设备静默覆盖。 */
    @Transactional
    public TransactionResponse update(String account, String id, UpdateRequest body) {
        id = BookkeepingRules.uuid(id);
        long expected = BookkeepingRules.version(body.expectedVersion());
        Input input = BookkeepingRules.input(
            body.type(),
            body.amount(),
            body.categoryId(),
            body.occurredOn(),
            body.remark(),
            body.scope()
        );
        String ledger = requireLedger(account).id();
        var old = requireTransaction(ledger, id);
        requireCategory(ledger, input);
        var next = new BookTransactionEntity(
            id,
            ledger,
            old.clientRequestId(),
            old.createFingerprint(),
            input.type(),
            input.cents(),
            input.categoryId(),
            input.date(),
            input.remark(),
            old.version(),
            old.createdAt(),
            System.currentTimeMillis(),
            old.deletedAt(),
            input.scope()
        );
        if (dao.update(next, expected) != 1) throw conflict();
        return TransactionResponse.from(dao.transaction(ledger, id));
    }

    /** 标记删除；同一删除重试返回既有删除状态，不再次影响统计。 */
    @Transactional
    public TransactionResponse delete(String account, String id, DeleteRequest body) {
        id = BookkeepingRules.uuid(id);
        long expected = BookkeepingRules.version(body.expectedVersion());
        String ledger = requireLedger(account).id();
        var old = requireTransaction(ledger, id);
        if (old.deletedAt() != null) return TransactionResponse.from(old);
        if (dao.delete(ledger, id, expected, System.currentTimeMillis()) != 1) throw conflict();
        return TransactionResponse.from(dao.transaction(ledger, id));
    }

    /** 相同快照下读取总条数和稳定分页；筛选不影响另行查询的整月统计。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransactionPage list(
        String account,
        String month,
        String type,
        String category,
        int page,
        int size,
        String scope
    ) {
        var period = BookkeepingRules.month(month);
        scope = BookkeepingRules.scopeFilter(scope);
        if (page < 1 || size < 1 || size > 100) throw new ApiException(400, "分页参数无效");
        String ledger = requireLedger(account).id();
        if (type != null) BookkeepingRules.type(type);
        if (category != null) {
            category = BookkeepingRules.uuid(category);
            if (dao.category(ledger, category) == null) throw new ApiException(404, "分类不存在");
        }
        var start = period.atDay(1);
        var end = BookkeepingRules.nextMonth(period);
        var items = dao
            .list(ledger, start, end, type, category, (page - 1L) * size, size, scope)
            .stream()
            .map(TransactionResponse::from)
            .toList();
        return new TransactionPage(
            items,
            dao.count(ledger, start, end, type, category, scope),
            page,
            size
        );
    }

    /** 统一隐藏其他账号和不存在的流水。 */
    private BookTransactionEntity requireTransaction(String ledger, String id) {
        var row = dao.transaction(ledger, id);
        if (row == null) throw new ApiException(404, "记录不存在");
        return row;
    }

    /** 分类必须属于账本并匹配收支方向。 */
    private void requireCategory(String ledger, Input input) {
        var category = dao.category(ledger, input.categoryId());
        if (category == null) throw new ApiException(404, "分类不存在");
        if (!category.type().equals(input.type())) throw new ApiException(
            400,
            "分类与收支类型不一致"
        );
    }

    /** 冲突只说明需要核对，不泄露其他请求或已删除内容。 */
    private ApiException conflict() {
        return new ApiException(409, "记录已变更或请求身份已使用，请刷新核对后重试");
    }
}
