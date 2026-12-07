package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.entity.*;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** H2/MySQL 共用真实持久化契约；手工组装仅作测试，不代表购买 Service 已实现。 */
abstract class BadgeShopDaoContract {

    static final long NOW = 1796601600000L;

    @Autowired
    BadgeDefinitionDao definitions;

    @Autowired
    BadgeOrderDao orders;

    @Autowired
    UserBadgeDao ownerships;

    @Autowired
    BadgeDisplayDao displays;

    @Autowired
    WalletDao wallets;

    @Autowired
    CoinTransactionDao coins;

    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager manager;

    /** 按外键顺序清理专用测试库，保留原有迁移完成的结构。 */
    @BeforeEach
    void resetRows() {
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
        for (String account : List.of("alice", "Alice", "bob")) wallets.insertMissing(account, NOW);
    }

    /** 全部普通读取缺失返回空，不隐式建商品、订单、所有权或展示设置。 */
    @Test
    void missingLookupsNeverInitializeRows() {
        assertNull(definitions.find("cat_paw"));
        assertTrue(definitions.listVisible(null, 20).isEmpty());
        assertNull(orders.findByRequest("alice", id()));
        assertNull(orders.findById("alice", id()));
        assertNull(ownerships.findByCode("cat_paw"));
        assertNull(ownerships.findOwned("alice", "cat_paw"));
        assertTrue(ownerships.listByAccount("alice", null, 20).isEmpty());
        assertNull(displays.find("alice"));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_badge_display", Integer.class)
        );
    }

    /** 中文配置完整映射，上架目录有界稳定分页，售罄仍可展示，补缺不能重置库存。 */
    @Test
    void catalogMappingPagingAndInsertMissingPreserveSoldStock() {
        for (String code : List.of("cat_paw", "little_star", "four_leaf_clover"))
            definitions.insertMissing(definition(code));
        var original = definitions.find("cat_paw");
        assertEquals(definition("cat_paw"), original);
        assertEquals(
            List.of("cat_paw", "four_leaf_clover"),
            definitions.listVisible(null, 2).stream().map(BadgeDefinitionEntity::code).toList()
        );
        assertEquals("little_star", definitions.listVisible("four_leaf_clover", 2).get(0).code());
        assertEquals(1, definitions.trySell("cat_paw", 1, 0, NOW + 1));
        var sold = definitions.find("cat_paw");
        definitions.insertMissing(
            new BadgeDefinitionEntity(
                "cat_paw",
                "新名字",
                "不能覆盖",
                "other",
                999,
                false,
                2,
                1,
                0,
                NOW + 2,
                NOW + 2
            )
        );
        assertEquals(sold, definitions.find("cat_paw"));
        assertEquals(0, definitions.listVisible(null, 1).get(0).remainingStock());
        db.update(
            "UPDATE growth_badge_definition SET enabled=FALSE,version=version+1 WHERE code='little_star'"
        );
        assertEquals(2, definitions.listVisible(null, 20).size());
        assertNull(definitions.find("CAT_PAW"));
        assertNull(definitions.find("cat_paw' OR '1'='1"));
        assertTrue(definitions.listVisible("z' OR '1'='1", 20).isEmpty());
    }

    /** 条件扣库存拒绝旧配置、旧库存版本、未上架、时间倒退及第二次扣减。 */
    @Test
    void stockCanOnlyMoveFromOneToZero() {
        definitions.insertMissing(definition("cat_paw"));
        assertEquals(0, definitions.trySell("missing", 1, 0, NOW));
        assertEquals(0, definitions.trySell("cat_paw", 2, 0, NOW));
        assertEquals(0, definitions.trySell("cat_paw", 1, 1, NOW));
        assertEquals(0, definitions.trySell("cat_paw", 1, 0, NOW - 1));
        db.update("UPDATE growth_badge_definition SET enabled=FALSE WHERE code='cat_paw'");
        assertEquals(0, definitions.trySell("cat_paw", 1, 0, NOW));
        db.update("UPDATE growth_badge_definition SET enabled=TRUE WHERE code='cat_paw'");
        assertEquals(1, definitions.trySell("cat_paw", 1, 0, NOW + 1));
        assertEquals(0, definitions.trySell("cat_paw", 1, 0, NOW + 2));
        assertEquals(0, definitions.trySell("cat_paw", 1, 1, NOW + 2));
        assertEquals(1, definitions.find("cat_paw").stockVersion());
        rejected(() -> db.update("UPDATE growth_badge_definition SET remaining_stock=-1"));
        rejected(() -> db.update("UPDATE growth_badge_definition SET remaining_stock=1"));
        assertEquals(0, definitions.find("cat_paw").remainingStock());
    }

    /** 库存、价格、图标及版本均受数据库约束，不能写入不可展示或无限库存的配置。 */
    @Test
    void catalogConstraintsRejectInvalidDefinitions() {
        definitions.insertMissing(definition("cat_paw"));
        for (String change : List.of(
            "price=0",
            "price=1000001",
            "version=0",
            "stock_version=-1",
            "remaining_stock=2",
            "name=' '",
            "icon_key='https://invalid'",
            "code='UPPER'",
            "created_at=0",
            "updated_at=" + (NOW - 1)
        ))
            rejected(() -> db.update("UPDATE growth_badge_definition SET " + change));
        assertEquals(definition("cat_paw"), definitions.find("cat_paw"));
    }

    /** 足额余额与版本同一条件扣减，非法金额、余额不足、过期版本均不写入。 */
    @Test
    void debitIsConditionalNonnegativeAndOverflowSafe() {
        fund("alice", 2);
        var before = wallets.find("alice");
        for (long amount : new long[] { -1, 0, 3, 1000001, Long.MAX_VALUE })
            assertEquals(0, wallets.tryDebit("alice", before.version(), amount, NOW + 2));
        assertEquals(0, wallets.tryDebit("alice", before.version() + 1, 1, NOW + 2));
        assertEquals(0, wallets.tryDebit("alice", before.version(), 1, NOW - 1));
        assertEquals(0, wallets.tryDebit("missing", 0, 1, NOW + 2));
        assertEquals(0, wallets.tryDebit("Alice", 0, 1, NOW + 2));
        assertEquals(before, wallets.find("alice"));
        assertEquals(1, wallets.tryDebit("alice", before.version(), 2, NOW + 2));
        assertEquals(0, wallets.find("alice").balance());
        assertEquals(before.version() + 1, wallets.find("alice").version());
        assertEquals(0, wallets.tryDebit("alice", before.version(), 1, NOW + 3));
        db.update(
            "UPDATE growth_wallet SET balance=1,version=? WHERE account_id='alice'",
            Long.MAX_VALUE
        );
        assertEquals(0, wallets.tryDebit("alice", Long.MAX_VALUE, 1, NOW + 3));
        assertEquals(1, wallets.find("alice").balance());
    }

    /** 失败订单空值原样返回，同账号同请求不能覆盖，账号与大小写分别隔离。 */
    @Test
    void terminalFailuresAreImmutableAndAccountScoped() {
        definitions.insertMissing(definition("cat_paw"));
        for (var state : BadgeOrderState.values()) {
            if (state == BadgeOrderState.SUCCEEDED) continue;
            var row = failed("alice", id(), state);
            assertEquals(1, orders.insert(row));
            assertEquals(row, orders.findByRequest("alice", row.requestId()));
            assertEquals(row, orders.findById("alice", row.id()));
            assertNull(orders.findById("bob", row.id()));
            assertNull(orders.findByRequest("Alice", row.requestId()));
            assertNull(orders.findByRequest("alice' OR '1'='1", row.requestId()));
            assertEquals(
                row,
                transaction().execute(s -> orders.findByRequestForUpdate("alice", row.requestId()))
            );
            rejected(() ->
                orders.insert(failed("alice", row.requestId(), BadgeOrderState.UNAVAILABLE))
            );
            var other = failed("bob", row.requestId(), state);
            orders.insert(other);
            assertEquals(other, orders.findByRequest("bob", row.requestId()));
            assertNull(row.transactionId());
            assertNull(row.balanceAfter());
            assertNull(row.walletVersion());
        }
    }

    /** 非法状态、快照、请求标识和未知账号由真实约束拒绝。 */
    @Test
    void orderConstraintsRejectMalformedOrFalseSuccess() {
        definitions.insertMissing(definition("cat_paw"));
        var row = failed("alice", id(), BadgeOrderState.SOLD_OUT);
        orders.insert(row);
        for (String change : List.of(
            "status='UNKNOWN'",
            "status='SUCCEEDED'",
            "charged_coins=1",
            "balance_after=0",
            "wallet_version=1",
            "definition_version=0",
            "price_snapshot=0",
            "fingerprint='bad'",
            "request_id='not-uuid'",
            "completed_at=0",
            "icon_key_snapshot='javascript:bad'"
        ))
            rejected(() ->
                db.update("UPDATE growth_badge_order SET " + change + " WHERE id=?", row.id())
            );
        rejected(() -> orders.insert(failed("missing", id(), BadgeOrderState.SOLD_OUT)));
        assertEquals(row, orders.findById("alice", row.id()));
    }

    /** 成功订单、负数流水及唯一所有权完整映射，允许扣款后余额为零。 */
    @Test
    void successfulOrderAndOwnershipMapWithZeroBalance() {
        definitions.insertMissing(definition("cat_paw"));
        fund("alice", 1);
        var order = transaction().execute(s -> purchaseFixture("alice", "cat_paw", id()));
        assertEquals(0, order.balanceAfter());
        assertEquals(order, orders.findByRequest("alice", order.requestId()));
        var badge = ownerships.findOwned("alice", "cat_paw");
        assertEquals(
            new UserBadgeEntity(
                "cat_paw",
                "alice",
                order.id(),
                BadgeOrderState.SUCCEEDED,
                order.completedAt()
            ),
            badge
        );
        assertEquals(badge, ownerships.findByCode("cat_paw"));
        assertNull(ownerships.findOwned("Alice", "cat_paw"));
        assertEquals(
            -1,
            coins
                .findBySource(
                    "alice",
                    CoinSource.SHOP_PURCHASE,
                    "shop-purchase:" + order.requestId()
                )
                .delta()
        );
        rejected(() -> ownerships.insert(badge));
    }

    /** 全局所有权外键必须匹配成功状态、本人、商品与时间，失败或串号不能授予。 */
    @Test
    void ownershipMustMatchTheExactSuccessfulOrder() {
        for (String code : List.of("cat_paw", "little_star"))
            definitions.insertMissing(definition(code));
        var failure = failed("alice", id(), BadgeOrderState.SOLD_OUT);
        orders.insert(failure);
        rejected(() ->
            ownerships.insert(
                new UserBadgeEntity(
                    "cat_paw",
                    "alice",
                    failure.id(),
                    BadgeOrderState.SUCCEEDED,
                    NOW + 3
                )
            )
        );
        fund("alice", 1);
        var success = transaction().execute(s -> purchaseFixture("alice", "cat_paw", id()));
        rejected(() ->
            ownerships.insert(
                new UserBadgeEntity(
                    "little_star",
                    "alice",
                    success.id(),
                    BadgeOrderState.SUCCEEDED,
                    success.completedAt()
                )
            )
        );
        rejected(() ->
            ownerships.insert(
                new UserBadgeEntity(
                    "little_star",
                    "bob",
                    success.id(),
                    BadgeOrderState.SUCCEEDED,
                    success.completedAt()
                )
            )
        );
        rejected(() ->
            db.update(
                "UPDATE growth_user_badge SET acquired_at=acquired_at+1 WHERE badge_code='cat_paw'"
            )
        );
        rejected(() ->
            db.update(
                "UPDATE growth_user_badge SET order_status='SOLD_OUT' WHERE badge_code='cat_paw'"
            )
        );
        assertEquals(1, ownerships.listByAccount("alice", null, 20).size());
        assertTrue(ownerships.listByAccount("bob", null, 20).isEmpty());
    }

    /** 本人徽章分页有界，游标不能拼接 SQL 或读取其他账号所有权。 */
    @Test
    void ownershipPagingUsesOwnerAndStableCodeCursor() {
        fund("alice", 2);
        fund("alice", 1);
        for (String code : List.of("cat_paw", "four_leaf_clover", "little_star")) {
            definitions.insertMissing(definition(code));
            transaction().executeWithoutResult(s -> purchaseFixture("alice", code, id()));
        }
        assertEquals(
            List.of("cat_paw", "four_leaf_clover"),
            ownerships
                .listByAccount("alice", null, 2)
                .stream()
                .map(UserBadgeEntity::badgeCode)
                .toList()
        );
        assertEquals(
            "little_star",
            ownerships.listByAccount("alice", "four_leaf_clover", 2).get(0).badgeCode()
        );
        assertTrue(ownerships.listByAccount("alice' OR '1'='1", null, 20).isEmpty());
        assertTrue(ownerships.listByAccount("Alice", null, 20).isEmpty());
    }

    /** 展示只能选择本人徽章，取消保留递增版本，旧请求不能覆盖重新选择。 */
    @Test
    void displayOwnershipVersionsAndExplicitMissingInitialization() {
        for (String code : List.of("cat_paw", "little_star"))
            definitions.insertMissing(definition(code));
        fund("alice", 1);
        fund("bob", 1);
        transaction().executeWithoutResult(s -> purchaseFixture("alice", "cat_paw", id()));
        transaction().executeWithoutResult(s -> purchaseFixture("bob", "little_star", id()));
        displays.insertMissing("alice", NOW + 3);
        assertEquals(
            new BadgeDisplayEntity("alice", null, 0, NOW + 3, NOW + 3),
            displays.find("alice")
        );
        assertEquals(1, displays.updateSelection("alice", "cat_paw", 0, NOW + 4));
        var selected = displays.find("alice");
        displays.insertMissing("alice", NOW + 9);
        assertEquals(selected, displays.find("alice"));
        assertEquals(selected, transaction().execute(s -> displays.findForUpdate("alice")));
        rejected(() -> displays.updateSelection("alice", "little_star", 1, NOW + 5));
        assertEquals(selected, displays.find("alice"));
        assertEquals(1, displays.updateSelection("alice", null, 1, NOW + 5));
        assertNull(displays.find("alice").badgeCode());
        assertEquals(2, displays.find("alice").version());
        assertEquals(0, displays.updateSelection("alice", "cat_paw", 0, NOW + 6));
        assertEquals(1, displays.updateSelection("alice", "cat_paw", 2, NOW + 6));
        assertEquals(0, displays.updateSelection("missing", null, 0, NOW + 6));
        displays.insertMissing("Alice", NOW + 3);
        rejected(() -> displays.updateSelection("Alice", "cat_paw", 0, NOW + 6));
        db.update(
            "UPDATE growth_badge_display SET version=? WHERE account_id='alice'",
            Long.MAX_VALUE
        );
        assertEquals(0, displays.updateSelection("alice", null, Long.MAX_VALUE, NOW + 7));
    }

    /** 最后一步外键失败时，之前已执行的库存、余额、流水、订单和所有权必须全部回滚。 */
    @Test
    void transactionRollbackRestoresAllRelatedWrites() {
        definitions.insertMissing(definition("cat_paw"));
        fund("alice", 1);
        var wallet = wallets.find("alice");
        var definition = definitions.find("cat_paw");
        String request = id();
        rejected(() ->
            transaction().executeWithoutResult(s -> {
                purchaseFixture("alice", "cat_paw", request);
                displays.insertMissing("bob", NOW + 3);
                displays.updateSelection("bob", "cat_paw", 0, NOW + 4);
            })
        );
        assertEquals(wallet, wallets.find("alice"));
        assertEquals(definition, definitions.find("cat_paw"));
        assertNull(orders.findByRequest("alice", request));
        assertNull(ownerships.findByCode("cat_paw"));
        assertNull(displays.find("bob"));
        assertEquals(
            1,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 价格对应的负数商城来源允许持久化，正数商城或负数奖励均被拒绝。 */
    @Test
    void ledgerDeltaConstraintsKeepOldSourcesRestricted() {
        for (var row : List.of(
            new CoinTransactionEntity(
                id(),
                "alice",
                1,
                CoinSource.SHOP_PURCHASE,
                "shop-purchase:" + id(),
                1,
                1,
                NOW
            ),
            new CoinTransactionEntity(
                id(),
                "alice",
                1,
                CoinSource.SHOP_PURCHASE,
                "shop-purchase:" + id(),
                -1000001,
                0,
                NOW
            ),
            new CoinTransactionEntity(
                id(),
                "alice",
                1,
                CoinSource.ACHIEVEMENT,
                "achievement:first_plan",
                -1,
                0,
                NOW
            ),
            new CoinTransactionEntity(
                id(),
                "alice",
                1,
                CoinSource.POOL_CLAIM,
                "coin-claim:" + id(),
                -1,
                0,
                NOW
            )
        ))
            rejected(() -> coins.insert(row));
        assertEquals(
            0,
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_transaction", Integer.class)
        );
    }

    /** 一份合法初始商品配置，所有测试只使用虚构标识与文本。 */
    static BadgeDefinitionEntity definition(String code) {
        return new BadgeDefinitionEntity(
            code,
            "猫爪印",
            "测试配置",
            "cat-paw",
            1,
            true,
            1,
            1,
            0,
            NOW,
            NOW
        );
    }

    /** 构造失败终态，失败不虚构流水、余额或钱包版本。 */
    static BadgeOrderEntity failed(String account, String request, BadgeOrderState state) {
        return new BadgeOrderEntity(
            id(),
            account,
            request,
            "a".repeat(64),
            "cat_paw",
            1,
            "猫爪印",
            "cat-paw",
            1,
            state,
            null,
            0,
            null,
            null,
            NOW + 3
        );
    }

    /** 仅在隔离库中合成真实成就流水，为 DAO 测试提供足额钱包。 */
    void fund(String account, long amount) {
        assertTrue(amount == 1 || amount == 2);
        transaction().executeWithoutResult(s -> {
            var wallet = wallets.findForUpdate(account);
            long balance = wallet.balance() + amount;
            assertEquals(1, wallets.updateBalance(account, wallet.version(), balance, NOW + 1));
            coins.insert(
                new CoinTransactionEntity(
                    id(),
                    account,
                    wallet.version() + 1,
                    CoinSource.ACHIEVEMENT,
                    "achievement:" + id(),
                    amount,
                    balance,
                    NOW + 1
                )
            );
        });
    }

    /** 手工装配数据层一致性样本，调用方必须开启事务；不是生产购买业务。 */
    BadgeOrderEntity purchaseFixture(String account, String code, String request) {
        var wallet = wallets.findForUpdate(account);
        var badge = definitions.findForUpdate(code);
        assertEquals(1, definitions.trySell(code, badge.version(), badge.stockVersion(), NOW + 3));
        assertEquals(1, wallets.tryDebit(account, wallet.version(), badge.price(), NOW + 3));
        String ledger = id();
        long balance = wallet.balance() - badge.price(),
            version = wallet.version() + 1;
        coins.insert(
            new CoinTransactionEntity(
                ledger,
                account,
                version,
                CoinSource.SHOP_PURCHASE,
                "shop-purchase:" + request,
                -badge.price(),
                balance,
                NOW + 3
            )
        );
        var order = new BadgeOrderEntity(
            id(),
            account,
            request,
            "a".repeat(64),
            code,
            badge.version(),
            badge.name(),
            badge.iconKey(),
            badge.price(),
            BadgeOrderState.SUCCEEDED,
            ledger,
            badge.price(),
            balance,
            version,
            NOW + 3
        );
        orders.insert(order);
        ownerships.insert(
            new UserBadgeEntity(
                code,
                account,
                order.id(),
                BadgeOrderState.SUCCEEDED,
                order.completedAt()
            )
        );
        return order;
    }

    /** 返回明确 RC 的短事务，用于约束、行锁和原子回滚测试。 */
    TransactionTemplate transaction() {
        var template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    /** 只接受真实完整性约束异常，不能将 SQL 拼写错误当作保护生效。 */
    static void rejected(Executable work) {
        var failure = assertThrows(DataAccessException.class, work);
        Throwable cause = failure;
        while (cause != null && !(cause instanceof SQLException)) cause = cause.getCause();
        assertNotNull(cause);
        var sql = (SQLException) cause;
        assertTrue(
            sql.getSQLState().startsWith("23") ||
                ("HY000".equals(sql.getSQLState()) && sql.getErrorCode() == 3819),
            failure.toString()
        );
    }

    /** 为隔离测试生成标准小写 UUID。 */
    static String id() {
        return UUID.randomUUID().toString();
    }
}
