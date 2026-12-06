package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.*;
import cn.imlaomi.cloud.growth.dto.CoinClaimResponse;
import cn.imlaomi.cloud.growth.entity.CoinIssueEntity;
import cn.imlaomi.cloud.growth.service.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** H2 与 MySQL 共用业务验收；所有发行/领取 SQL 和事务真实执行。 */
abstract class CoinClaimContract {

    static final LocalDate START = LocalDate.of(2026, 12, 6);
    static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");

    @Autowired
    JdbcTemplate db;

    @Autowired
    CoinPoolDao pools;

    @Autowired
    CoinIssueDao issues;

    @Autowired
    WalletDao walletRows;

    @Autowired
    CoinIssuanceService issuance;

    @Autowired
    CoinClaimTransactionService claims;

    @Autowired
    CoinRequestQueryService queries;

    @Autowired
    CoinClaimFixture.TestClock clock;

    @Autowired
    PlatformTransactionManager transactions;

    /** 只清理隔离测试库，显式建起点，不通过业务调用自动重建。 */
    @BeforeEach
    void resetData() {
        clock.fixed = NOW;
        clock.readings.clear();
        for (String table : List.of(
            "growth_coin_request",
            "growth_user_achievement",
            "growth_coin_transaction",
            "growth_wallet",
            "growth_coin_issue",
            "growth_coin_pool"
        ))
            db.update("DELETE FROM " + table);
        pools.insertInitial(START, NOW.minusSeconds(3600).toEpochMilli());
    }

    /** 首日 07:00 前不发，边界发一枚，重复与跨日补偿不重复发行。 */
    @Test
    void issuesExactlyOncePerDueDate() {
        clock.fixed = Instant.parse("2026-12-05T22:59:59Z");
        assertTrue(issuance.issueBatch());
        assertNull(pools.find().issuedThrough());
        clock.fixed = Instant.parse("2026-12-05T23:00:00Z");
        assertTrue(issuance.issueBatch());
        assertTrue(issuance.issueBatch());
        assertEquals(1, pools.find().available());
        clock.fixed = NOW.plusSeconds(2 * 86400);
        assertTrue(issuance.issueBatch());
        assertEquals(3, pools.find().totalIssued());
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM growth_coin_issue", Integer.class));
    }

    /** 长期停机分批补齐，每次最多 31 天，不把未补完当作库存耗尽。 */
    @Test
    void catchesUpInBoundedBatches() {
        clock.fixed = NOW.plusSeconds(64 * 86400L);
        assertFalse(issuance.issueBatch());
        assertEquals(31, pools.find().totalIssued());
        assertFalse(issuance.issueBatch());
        assertEquals(62, pools.find().totalIssued());
        assertTrue(issuance.issueBatch());
        assertEquals(65, pools.find().available());
    }

    /** 同请求不重复领，原 SOLD_OUT 永久保留，同人可用新 ID 连续领取。 */
    @Test
    void replaysBothTerminalStatesWithoutReclaiming() {
        issuance.issueBatch();
        String first = id(),
            empty = id();
        var won = claims.claim("alice", first);
        assertEquals("SUCCEEDED", won.status().name());
        assertFalse(won.replayed());
        assertTrue(claims.claim("alice", first).replayed());
        assertEquals("SOLD_OUT", claims.claim("alice", empty).status().name());
        clock.fixed = NOW.plusSeconds(86400);
        issuance.issueBatch();
        assertEquals("SOLD_OUT", claims.claim("alice", empty).status().name());
        assertEquals(1, pools.find().available());
        assertEquals("SUCCEEDED", claims.claim("alice", id()).status().name());
        assertEquals(2, walletRows.find("alice").balance());
        assertEquals(2, walletRows.find("alice").version());
        assertConserved();
    }

    /** 相同 UUID 在不同账号下是不同请求，各自只能扣一枚。 */
    @Test
    void isolatesSameUuidAcrossAccounts() {
        clock.fixed = NOW.plusSeconds(86400);
        issuance.issueBatch();
        String request = id();
        assertFalse(claims.claim("alice", request).replayed());
        assertFalse(claims.claim("bob", request).replayed());
        assertEquals(1, walletRows.find("alice").balance());
        assertEquals(1, walletRows.find("bob").balance());
        assertConserved();
    }

    /** 四个真实写入点任一被数据库拒绝，库存、钱包、流水及结果全部回滚。 */
    @Test
    void rollsBackEveryBusinessWriteFailure() {
        issuance.issueBatch();
        for (var fault : List.of(
            List.of("growth_coin_pool", "available>=1"),
            List.of("growth_wallet", "balance=0"),
            List.of("growth_coin_transaction", "source_type<>'POOL_CLAIM'"),
            List.of("growth_coin_request", "amount=0")
        )) {
            String request = id();
            var before = rows();
            db.execute(
                "ALTER TABLE " +
                    fault.get(0) +
                    " ADD CONSTRAINT reject_claim_write CHECK (" +
                    fault.get(1) +
                    ")"
            );
            try {
                assertThrows(DataAccessException.class, () -> claims.claim("alice", request));
            } finally {
                dropCheck(fault.get(0), "reject_claim_write");
            }
            assertEquals(before, rows());
            assertEquals("UNKNOWN", queries.get("alice", request).status().name());
        }
        assertEquals("SUCCEEDED", claims.claim("alice", id()).status().name());
        assertConserved();
    }

    /** 日期凭据写入后池更新失败时整批回滚，不留已发日期或半份库存。 */
    @Test
    void rollsBackIssuanceTogetherWithDateReceipts() {
        db.execute(
            "ALTER TABLE growth_coin_pool ADD CONSTRAINT reject_issue_write CHECK (total_issued=0)"
        );
        try {
            assertThrows(DataAccessException.class, () -> issuance.issueBatch());
        } finally {
            dropCheck("growth_coin_pool", "reject_issue_write");
        }
        assertEquals(0, pools.find().available());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM growth_coin_issue", Integer.class));
        assertTrue(issuance.issueBatch());
        assertEquals(1, pools.find().available());
    }

    /** 不忽略重复日期、不重置起点；发现孤立日期凭据明确失败保留现场。 */
    @Test
    void refusesExistingReceiptWithoutResettingPool() {
        issues.insert(new CoinIssueEntity("daily", START, 1, NOW.toEpochMilli()));
        assertThrows(DataAccessException.class, () -> issuance.issueBatch());
        assertEquals(0, pools.find().available());
        assertEquals(START, pools.find().issuanceStartDate());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM growth_coin_issue", Integer.class));
    }

    /** 原 RR 外层及只读事务在任何钱包写入前被实际连接检查拒绝。 */
    @Test
    void rejectsInheritedRepeatableReadAndReadOnlyTransactions() {
        var rr = new TransactionTemplate(transactions);
        rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(IllegalTransactionStateException.class, () ->
            rr.execute(status -> claims.claim("alice", id()))
        );
        assertThrows(IllegalTransactionStateException.class, () ->
            rr.execute(status -> issuance.issueBatch())
        );
        var readOnly = new TransactionTemplate(transactions);
        readOnly.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class, () ->
            readOnly.execute(status -> claims.claim("alice", id()))
        );
        assertNull(walletRows.find("alice"));
    }

    /** 没有初始化池时不自动重建，事务中补建的钱包也随失败回滚。 */
    @Test
    void missingPoolDoesNotInventInventoryOrWallet() {
        db.update("DELETE FROM growth_coin_pool");
        assertThrows(ApiException.class, () -> issuance.issueBatch());
        assertThrows(ApiException.class, () -> claims.claim("alice", id()));
        assertNull(pools.find());
        assertNull(walletRows.find("alice"));
    }

    /** 到期未补齐不落 SOLD_OUT，长批次编排先补一批后明确返回待补发。 */
    @Test
    void pendingIssuanceNeverBecomesFalseSoldOut() {
        assertThrows(cn.imlaomi.cloud.growth.exception.CoinIssuancePending.class, () ->
            claims.claim("alice", id())
        );
        assertNull(walletRows.find("alice"));
        clock.fixed = NOW.plusSeconds(64 * 86400L);
        var limits = mock(CoinClaimLimitDao.class);
        when(limits.acquire("alice", 5, 20)).thenReturn(0L);
        var endpoint = endpoint(limits, claims);
        String request = id();
        assertThrows(cn.imlaomi.cloud.growth.exception.CoinIssuancePending.class, () ->
            endpoint.claim("alice", body(request))
        );
        assertEquals(31, pools.find().totalIssued());
        assertEquals("UNKNOWN", queries.get("alice", request).status().name());
        assertNull(walletRows.find("alice"));
    }

    /** 领取恰好跨过 07:00，第一次事务回滚，事务外补发后同 ID 有限重试。 */
    @Test
    void handlesReleaseBoundaryWithoutHoldingWalletDuringIssuance() {
        var before = Instant.parse("2026-12-05T22:59:59Z");
        var boundary = Instant.parse("2026-12-05T23:00:00Z");
        clock.fixed = boundary;
        clock.readings.add(before);
        clock.readings.add(boundary);
        var limits = mock(CoinClaimLimitDao.class);
        when(limits.acquire("alice", 5, 20)).thenReturn(0L);
        assertEquals(
            "SUCCEEDED",
            endpoint(limits, claims).claim("alice", body(id())).status().name()
        );
        assertEquals(1, pools.find().totalIssued());
        assertConserved();
        verify(limits, times(1)).acquire("alice", 5, 20);
    }

    /** 真实事务提交后外层丢回执，不自动再次领取；原请求通过 MySQL 先重放且绕过 Redis。 */
    @Test
    void resolvesLostReceiptAfterActualCommitWithoutIssuingAgain() {
        var factory = new ProxyFactory(claims);
        factory.setProxyTargetClass(true);
        factory.addAdvice(
            (MethodInterceptor) invocation -> {
                invocation.proceed();
                throw new IllegalStateException("test receipt lost after real commit");
            }
        );
        var lostReceipt = (CoinClaimTransactionService) factory.getProxy();
        var limits = mock(CoinClaimLimitDao.class);
        when(limits.acquire("alice", 5, 20)).thenReturn(0L);
        String request = id();
        assertThrows(IllegalStateException.class, () ->
            endpoint(limits, lostReceipt).claim("alice", body(request))
        );
        assertEquals("SUCCEEDED", queries.get("alice", request).status().name());
        when(limits.acquire("alice", 5, 20)).thenThrow(
            new IllegalStateException("redis unavailable")
        );
        assertTrue(endpoint(limits, claims).claim("alice", body(request)).replayed());
        verify(limits, times(1)).acquire("alice", 5, 20);
        assertConserved();
    }

    /** 构造仅替换 Redis 边界的编排，发行、领取及查询均保留实际 Spring 事务代理。 */
    CoinClaimEndpointService endpoint(
        CoinClaimLimitDao limits,
        CoinClaimTransactionService transactions
    ) {
        return new CoinClaimEndpointService(
            queries,
            new CoinClaimRateLimiter(limits, 5, 20),
            issuance,
            transactions
        );
    }

    /** 核对库存、日期、流水、请求与钱包金额守恒，不只统计 HTTP 成功数量。 */
    void assertConserved() {
        var pool = pools.find();
        assertEquals(
            pool.totalIssued(),
            db.queryForObject("SELECT COUNT(*) FROM growth_coin_issue", Long.class)
        );
        assertEquals(
            pool.totalClaimed(),
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_coin_request WHERE status='SUCCEEDED'",
                Long.class
            )
        );
        assertEquals(
            pool.totalClaimed(),
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_coin_transaction WHERE source_type='POOL_CLAIM'",
                Long.class
            )
        );
        assertEquals(pool.totalIssued() - pool.totalClaimed(), pool.available());
        assertEquals(
            pool.totalClaimed(),
            db.queryForObject("SELECT COALESCE(SUM(balance),0) FROM growth_wallet", Long.class)
        );
        assertEquals(
            0,
            db.queryForObject(
                "SELECT COUNT(*) FROM growth_wallet w WHERE w.balance<>(SELECT COALESCE(SUM(t.delta),0) FROM growth_coin_transaction t WHERE t.account_id=w.account_id) OR w.version<>(SELECT COUNT(*) FROM growth_coin_transaction t WHERE t.account_id=w.account_id)",
                Integer.class
            )
        );
    }

    /** 完整行比较用于实际失败前后的数据保留核对。 */
    List<List<Map<String, Object>>> rows() {
        return List.of(
            "growth_coin_pool",
            "growth_coin_issue",
            "growth_wallet",
            "growth_coin_transaction",
            "growth_coin_request"
        )
            .stream()
            .map(table -> db.queryForList("SELECT * FROM " + table + " ORDER BY 1"))
            .toList();
    }

    /** 按实际数据库方言移除本测试创建的 CHECK，不修改业务约束。 */
    void dropCheck(String table, String name) {
        boolean mysql = db.execute(
            (org.springframework.jdbc.core.ConnectionCallback<Boolean>) connection ->
                connection.getMetaData().getDatabaseProductName().equals("MySQL")
        );
        db.execute("ALTER TABLE " + table + (mysql ? " DROP CHECK " : " DROP CONSTRAINT ") + name);
    }

    /** 每次主动意图生成不同 UUID，重复请求由用例显式复用。 */
    String id() {
        return UUID.randomUUID().toString();
    }

    /** 生成协议内单请求 ID 正文，不传账号或金额。 */
    byte[] body(String id) {
        return ("{\"requestId\":\"" + id + "\"}").getBytes(StandardCharsets.UTF_8);
    }
}
