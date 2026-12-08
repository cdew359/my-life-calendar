package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.entity.*;
import cn.imlaomi.cloud.growth.service.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** H2/MySQL 共用完整购买验收，不以裸 SQL 扣库存替代资金事务验证。 */
abstract class BadgeShopContract {

    @Autowired
    JdbcTemplate db;

    @Autowired
    BadgeDefinitionDao definitions;

    @Autowired
    BadgeOrderDao orders;

    @Autowired
    UserBadgeDao owned;

    @Autowired
    BadgeDisplayDao displayRows;

    @Autowired
    WalletDao walletRows;

    @Autowired
    WalletService wallets;

    @Autowired
    BadgeShopReadService reads;

    @Autowired
    BadgePurchaseTransactionService purchases;

    @Autowired
    BadgeDisplayTransactionService displays;

    @Autowired
    BadgeShopService endpoint;

    @Autowired
    BadgeShopFixture.TestClock clock;

    @Autowired
    PlatformTransactionManager manager;

    /** 仅清空测试数据，按外键顺序操作，不扫描或连接任何生产库。 */
    @BeforeEach
    void resetBusinessData() {
        for (String table : List.of(
            "growth_badge_display",
            "growth_user_badge",
            "growth_badge_order",
            "growth_badge_definition",
            "growth_coin_request",
            "growth_coin_issue",
            "growth_coin_pool",
            "growth_coin_transaction",
            "growth_wallet"
        ))
            db.update("DELETE FROM " + table);
        clock.fixed = null;
        for (String code : List.of("cat_paw", "little_star", "four_leaf_clover"))
            definitions.insertMissing(BadgeShopDaoContract.definition(code));
    }

    /** 库存、余额、流水、订单和唯一所有权一起提交，零余额仍可读。 */
    @Test
    void purchasesOneBadgeAndConservesAllWrites() {
        fund("alice", 1);
        var result = purchases.purchase("alice", command("cat_paw"));
        assertEquals(Status.SUCCEEDED, result.status());
        assertFalse(result.replayed());
        assertEquals("0", result.result().balanceAfter());
        assertEquals("1", result.result().chargedCoins());
        assertEquals(0, definitions.find("cat_paw").remainingStock());
        assertEquals(result, reads.result("alice", result.requestId()));
        assertEquals("cat_paw", reads.mine("alice", null, 20).items().get(0).badgeCode());
        assertConserved();
    }

    /** 重放返回原余额及名称快照，之后入账和改商品配置不改变历史。 */
    @Test
    void replaysOriginalSnapshotAfterNewIncomeAndProductEdits() {
        fund("alice", 2);
        var command = command("cat_paw");
        var first = purchases.purchase("alice", command);
        fund("alice", 1);
        db.update(
            "UPDATE growth_badge_definition SET name='新名字',price=2,version=2,enabled=FALSE WHERE code='cat_paw'"
        );
        var replay = purchases.purchase("alice", command);
        assertTrue(replay.replayed());
        assertEquals(first.result(), replay.result());
        assertEquals(first.result().name(), reads.mine("alice", null, 20).items().get(0).name());
        assertEquals(2, walletRows.find("alice").balance());
        assertConserved();
    }

    /** 相同请求编号换商品或确认版本都会冲突，不产生第二次扣款。 */
    @Test
    void rejectsChangedPayloadForExistingRequest() {
        fund("alice", 2);
        var command = command("cat_paw");
        purchases.purchase("alice", command);
        var before = rows();
        for (var changed : List.of(
            new PurchaseCommand(command.requestId(), "little_star", 1),
            new PurchaseCommand(command.requestId(), "cat_paw", 2)
        )) {
            assertEquals(
                409,
                assertThrows(ApiException.class, () -> purchases.purchase("alice", changed)).status
            );
            assertEquals(
                409,
                assertThrows(ApiException.class, () -> reads.replay("alice", changed)).status
            );
        }
        assertEquals(before, rows());
    }

    /** 余额不足保存永久失败，同编号充值后仍失败，新编号才是新尝试。 */
    @Test
    void insufficientBalanceIsPermanentWithoutChargingOrReserving() {
        var command = command("cat_paw");
        var failure = purchases.purchase("alice", command);
        assertEquals(Status.INSUFFICIENT_BALANCE, failure.status());
        assertEquals("0", failure.result().chargedCoins());
        assertNull(failure.result().transactionId());
        assertEquals(1, definitions.find("cat_paw").remainingStock());
        fund("alice", 1);
        assertEquals(Status.INSUFFICIENT_BALANCE, purchases.purchase("alice", command).status());
        assertEquals(Status.SUCCEEDED, purchases.purchase("alice", command("cat_paw")).status());
        assertConserved();
    }

    /** 配置变更先于停用判断，必须重新确认，不能悄悄用新价格扣款。 */
    @Test
    void preservesProductChangedAndUnavailableResults() {
        fund("alice", 2);
        db.update(
            "UPDATE growth_badge_definition SET price=2,version=2,enabled=FALSE WHERE code='cat_paw'"
        );
        var changed = command("cat_paw");
        assertEquals(Status.PRODUCT_CHANGED, purchases.purchase("alice", changed).status());
        assertEquals(
            Status.UNAVAILABLE,
            purchases.purchase("alice", new PurchaseCommand(id(), "cat_paw", 2)).status()
        );
        db.update("UPDATE growth_badge_definition SET enabled=TRUE,version=3 WHERE code='cat_paw'");
        assertEquals(Status.PRODUCT_CHANGED, purchases.purchase("alice", changed).status());
        assertEquals(
            Status.SUCCEEDED,
            purchases.purchase("alice", new PurchaseCommand(id(), "cat_paw", 3)).status()
        );
        assertEquals(0, walletRows.find("alice").balance());
        assertConserved();
    }

    /** 商品不存在时回滚补建钱包，不创建虚构订单或库存。 */
    @Test
    void nonexistentProductRollsBackWalletInitialization() {
        var command = command("not_found");
        assertEquals(
            404,
            assertThrows(ApiException.class, () -> purchases.purchase("alice", command)).status
        );
        assertNull(walletRows.find("alice"));
        assertEquals(Status.UNKNOWN, reads.result("alice", command.requestId()).status());
    }

    /** 同请求号属于各自账号，另一账号只能得到售罄，不能读取赢家的订单。 */
    @Test
    void separatesAccountsAndKeepsSoldOutPermanent() {
        fund("alice", 1);
        fund("Alice", 1);
        var command = command("cat_paw");
        purchases.purchase("alice", command);
        assertEquals(Status.UNKNOWN, reads.result("Alice", command.requestId()).status());
        assertEquals(Status.SOLD_OUT, purchases.purchase("Alice", command).status());
        assertEquals(1, walletRows.find("Alice").balance());
        assertTrue(reads.mine("Alice", null, 20).items().isEmpty());
        assertConserved();
    }

    /** 普通目录、未知结果和本人列表均不补建钱包或展示设置，编码游标有界。 */
    @Test
    void readsPagesWithoutWritingOrInitializingAnything() {
        var before = rows();
        var page = reads.catalog(null, 2);
        assertEquals(2, page.items().size());
        assertTrue(page.hasMore());
        assertEquals(1, reads.catalog(page.nextAfterCode(), 2).items().size());
        assertNull(reads.result("alice", id()).result());
        assertEquals(new Display(null, "0"), reads.mine("alice", null, 20).display());
        assertEquals(before, rows());
    }

    /** 本人徽章分页保留稳定顺序，展示选择即使不在这一页也能正确读取。 */
    @Test
    void ownedPagesRetainSelectionOutsidePage() {
        fund("alice", 2);
        fund("alice", 1);
        for (String code : List.of("cat_paw", "little_star", "four_leaf_clover"))
            purchases.purchase("alice", command(code));
        displays.select("alice", new DisplayCommand("little_star", 0));
        var page = reads.mine("alice", null, 2);
        assertEquals(
            List.of("cat_paw", "four_leaf_clover"),
            page.items().stream().map(OwnedBadge::badgeCode).toList()
        );
        assertTrue(page.hasMore());
        assertEquals("little_star", page.display().badgeCode());
        assertEquals(1, reads.mine("alice", page.nextAfterCode(), 2).items().size());
        assertConserved();
    }

    /** 佩戴和取消版本递增，旧请求不能覆盖新的选择，也不能展示别人的徽章。 */
    @Test
    void displayUsesOwnershipAndCompareAndSetIncludingCancellation() {
        fund("alice", 1);
        purchases.purchase("alice", command("cat_paw"));
        assertEquals(
            new Display("cat_paw", "1"),
            displays.select("alice", new DisplayCommand("cat_paw", 0))
        );
        assertEquals(
            403,
            assertThrows(ApiException.class, () ->
                displays.select("bob", new DisplayCommand("cat_paw", 0))
            ).status
        );
        assertNull(walletRows.find("bob"));
        assertNull(displayRows.find("bob"));
        assertEquals(new Display(null, "2"), displays.select("alice", new DisplayCommand(null, 1)));
        assertEquals(
            409,
            assertThrows(ApiException.class, () ->
                displays.select("alice", new DisplayCommand("cat_paw", 0))
            ).status
        );
        assertEquals(
            new Display("cat_paw", "3"),
            displays.select("alice", new DisplayCommand("cat_paw", 2))
        );
        assertEquals(
            409,
            assertThrows(ApiException.class, () ->
                displays.select("alice", new DisplayCommand(null, 2))
            ).status
        );
    }

    /** 五处真实约束故障分别触发整笔回滚，原请求仍未知，可在修复后按原 ID 成功。 */
    @Test
    void rollsBackStockWalletLedgerOrderAndOwnershipOnRealWriteFailures() {
        fund("alice", 1);
        String request = id();
        for (var fault : List.of(
            List.of("growth_badge_definition", "remaining_stock=1"),
            List.of("growth_wallet", "balance>=1"),
            List.of("growth_coin_transaction", "delta>0"),
            List.of("growth_badge_order", "charged_coins=0"),
            List.of("growth_user_badge", "account_id='nobody'")
        )) {
            var before = rows();
            db.execute(
                "ALTER TABLE " +
                    fault.get(0) +
                    " ADD CONSTRAINT reject_shop_write CHECK (" +
                    fault.get(1) +
                    ")"
            );
            try {
                assertThrows(DataAccessException.class, () ->
                    purchases.purchase("alice", new PurchaseCommand(request, "cat_paw", 1))
                );
            } finally {
                dropCheck(fault.get(0), "reject_shop_write");
            }
            assertEquals(before, rows());
            assertEquals(Status.UNKNOWN, reads.result("alice", request).status());
        }
        assertEquals(
            Status.SUCCEEDED,
            purchases.purchase("alice", new PurchaseCommand(request, "cat_paw", 1)).status()
        );
        assertConserved();
    }

    /** 已有 RR/只读外层与 NEVER 编排都被拒绝，不把写操作落在错误的连接上。 */
    @Test
    void rejectsWrongTransactionsBeforeWriting() {
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(IllegalTransactionStateException.class, () ->
            tx.execute(s -> purchases.purchase("alice", command("cat_paw")))
        );
        tx.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class, () ->
            tx.execute(s -> displays.select("alice", new DisplayCommand(null, 0)))
        );
        assertThrows(IllegalTransactionStateException.class, () ->
            tx.execute(s -> endpoint.catalog("alice", null, 20))
        );
        assertNull(walletRows.find("alice"));
    }

    /** 孤立或错位的商城流水不会被当成可重试成功，也不自动修复。 */
    @Test
    void corruptedHistoryFailsWithoutRepairingOrGrantingAgain() {
        fund("alice", 1);
        var command = command("cat_paw");
        purchases.purchase("alice", command);
        db.update(
            "UPDATE growth_coin_transaction SET source_reference=? WHERE source_type='SHOP_PURCHASE'",
            "shop-purchase:" + id()
        );
        var before = rows();
        assertEquals(
            503,
            assertThrows(ApiException.class, () ->
                reads.result("alice", command.requestId())
            ).status
        );
        assertEquals(
            503,
            assertThrows(ApiException.class, () -> purchases.purchase("alice", command)).status
        );
        assertEquals(before, rows());
    }

    /** 符合十六进制形态但不匹配订单内容的摘要仍是损坏，不误报为成功。 */
    @Test
    void detectsChangedStoredFingerprintWithoutTouchingFunds() {
        fund("alice", 1);
        var command = command("cat_paw");
        purchases.purchase("alice", command);
        db.update("UPDATE growth_badge_order SET fingerprint=?", "b".repeat(64));
        var before = rows();
        assertEquals(
            503,
            assertThrows(ApiException.class, () ->
                reads.result("alice", command.requestId())
            ).status
        );
        assertEquals(
            503,
            assertThrows(ApiException.class, () -> reads.replay("alice", command)).status
        );
        assertEquals(before, rows());
    }

    /** 真实提交之后丢回执不会自动再扣款，原编号重放不依赖 Redis 可用。 */
    @Test
    void resolvesLostReceiptUsingOriginalRequestWithoutRedisOrSecondDebit() {
        fund("alice", 1);
        var command = command("cat_paw");
        var factory = new ProxyFactory(purchases);
        factory.setProxyTargetClass(true);
        factory.addAdvice(
            (MethodInterceptor) invocation -> {
                invocation.proceed();
                throw new IllegalStateException("test receipt lost");
            }
        );
        var limits = mock(CoinClaimLimitDao.class);
        when(limits.acquireShop("alice", 5, 20)).thenReturn(0L);
        var lost = new BadgeShopService(
            reads,
            (BadgePurchaseTransactionService) factory.getProxy(),
            displays,
            new BadgePurchaseRateLimiter(limits, 5, 20)
        );
        assertThrows(IllegalStateException.class, () -> lost.purchase("alice", body(command)));
        when(limits.acquireShop("alice", 5, 20)).thenThrow(
            new IllegalStateException("test redis unavailable")
        );
        var retry = new BadgeShopService(
            reads,
            purchases,
            displays,
            new BadgePurchaseRateLimiter(limits, 5, 20)
        );
        assertTrue(retry.purchase("alice", body(command)).replayed());
        verify(limits, times(1)).acquireShop("alice", 5, 20);
        assertConserved();
    }

    /** 创建足额真实奖励流水，不伪造只有余额没有来源的初始钱包。 */
    void fund(String account, long amount) {
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(s ->
            wallets.post(
                new WalletPostingCommand(
                    account,
                    CoinSource.ACHIEVEMENT,
                    "achievement:" + id(),
                    amount
                )
            )
        );
    }

    /** 新购买只选择商品，数量固定一枚。 */
    static PurchaseCommand command(String code) {
        return new PurchaseCommand(id(), code, 1);
    }

    /** 测试请求按生产严格格式传递，不含账号或价格。 */
    static byte[] body(PurchaseCommand command) {
        return (
            "{\"requestId\":\"" +
            command.requestId() +
            "\",\"badgeCode\":\"" +
            command.badgeCode() +
            "\",\"expectedDefinitionVersion\":\"" +
            command.expectedDefinitionVersion() +
            "\"}"
        ).getBytes(StandardCharsets.UTF_8);
    }

    /** 多表金额、数量与版本守恒，不仅断言返回成功。 */
    void assertConserved() {
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_wallet w WHERE w.balance<>(SELECT COALESCE(SUM(t.delta),0) FROM growth_coin_transaction t WHERE t.account_id=w.account_id) OR w.version<>(SELECT COUNT(*) FROM growth_coin_transaction t WHERE t.account_id=w.account_id)",
                Integer.class
            )
        );
        long count = db.queryForObject("SELECT COUNT(*) FROM growth_user_badge", Long.class);
        assertEquals(
            count,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_badge_order WHERE status='SUCCEEDED'",
                Long.class
            )
        );
        assertEquals(
            count,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_coin_transaction WHERE source_type='SHOP_PURCHASE'",
                Long.class
            )
        );
        assertEquals(
            count,
            db.queryForObject(
                "SELECT COALESCE(SUM(1-remaining_stock),0) FROM growth_badge_definition",
                Long.class
            )
        );
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_badge_order o JOIN growth_coin_transaction t ON o.transaction_id=t.id WHERE o.status='SUCCEEDED' AND (t.delta<>-o.price_snapshot OR t.account_id<>o.account_id OR t.balance_after<>o.balance_after OR t.wallet_version<>o.wallet_version)",
                Integer.class
            )
        );
    }

    /** 保留完整虚构测试行，用于实际回滚和损坏后无自动修复核对。 */
    List<List<Map<String, Object>>> rows() {
        return List.of(
            "growth_wallet",
            "growth_coin_transaction",
            "growth_badge_definition",
            "growth_badge_order",
            "growth_user_badge",
            "growth_badge_display"
        )
            .stream()
            .map(table -> db.queryForList("SELECT * FROM " + table + " ORDER BY 1"))
            .toList();
    }

    /** 按实际数据库语法删除故障约束，始终保留其他业务约束。 */
    void dropCheck(String table, String name) {
        String product = db.execute(
            (org.springframework.jdbc.core.ConnectionCallback<String>) c ->
                c.getMetaData().getDatabaseProductName()
        );
        db.execute(
            "ALTER TABLE " +
                table +
                ("MySQL".equals(product) ? " DROP CHECK " : " DROP CONSTRAINT ") +
                name
        );
    }

    /** 每个新业务意图使用规范小写 UUID。 */
    static String id() {
        return UUID.randomUUID().toString();
    }
}
