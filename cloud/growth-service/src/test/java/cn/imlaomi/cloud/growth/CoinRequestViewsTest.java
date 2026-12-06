package cn.imlaomi.cloud.growth;

import static org.junit.jupiter.api.Assertions.*;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dto.CoinRequestResponse.Status;
import cn.imlaomi.cloud.growth.entity.CoinRequestEntity;
import cn.imlaomi.cloud.growth.entity.CoinRequestOperation;
import cn.imlaomi.cloud.growth.entity.CoinRequestState;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import cn.imlaomi.cloud.growth.entity.WalletEntity;
import cn.imlaomi.cloud.growth.util.CoinClaimIdentity;
import cn.imlaomi.cloud.growth.util.CoinRequestViews;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** 请求身份及终态展示协议，不调用数据库、Redis 或入账业务。 */
class CoinRequestViewsTest {

    private static final String REQUEST = "6a872274-79c0-4d06-81ae-87db7bfb039e";
    private static final String TRANSACTION = "29370ec1-0e4b-4bc6-a78b-bb3d99652491";
    private static final long NOW = 1700000000000L;

    /** 固定指纹使用独立计算的已知 SHA-256 样本，稳定来源始终复用原请求 ID。 */
    @Test
    void fixesProtocolFingerprintAndStableSource() {
        assertEquals(
            "2a64d3b24ebf0f3f919cae156265a355e130aa602c0002ad6c6549931963e1f9",
            CoinClaimIdentity.fingerprint()
        );
        assertEquals("coin-claim:" + REQUEST, CoinClaimIdentity.reference(REQUEST));
        assertEquals(CoinClaimIdentity.fingerprint(), CoinClaimIdentity.fingerprint());
    }

    /** 严格接受标准小写 UUID，不接受短写法、空白、大小写变体或恶意路径参数。 */
    @Test
    void rejectsNonCanonicalRequestIds() {
        assertDoesNotThrow(() -> CoinClaimIdentity.validateRequestId(REQUEST));
        for (String value : Arrays.asList(
            null,
            "",
            REQUEST.toUpperCase(),
            " " + REQUEST,
            REQUEST + " ",
            "1-1-1-1-1",
            "not-a-uuid",
            "' OR 1=1 --",
            "a".repeat(1024)
        )) {
            assertFalse(CoinClaimIdentity.isUuid(value));
            assertEquals(
                400,
                assertThrows(ApiException.class, () ->
                    CoinClaimIdentity.validateRequestId(value)
                ).status
            );
        }
    }

    /** 未读到记录只返回 UNKNOWN，不虚构零金额或失败终态。 */
    @Test
    void unknownHasNoInventedResult() {
        var response = CoinRequestViews.unknown(REQUEST);
        assertEquals(REQUEST, response.requestId());
        assertEquals(CoinRequestOperation.COIN_CLAIM, response.operation());
        assertEquals(Status.UNKNOWN, response.status());
        assertNull(response.result());
    }

    /** 成功结果金额和版本用字符串保留精度，钱包变动后仍返回原历史快照。 */
    @Test
    void returnsHistoricalSnapshotWithDecimalPrecision() {
        long balance = 9007199254740993L;
        long version = 9007199254740994L;
        var row = success(balance, version);
        var ledger = ledger(balance, version);
        var response = CoinRequestViews.snapshot(
            "alice",
            REQUEST,
            row,
            ledger,
            wallet(balance + 2, version + 1)
        );
        assertEquals(Status.SUCCEEDED, response.status());
        assertEquals("1", response.result().amount());
        assertEquals(TRANSACTION, response.result().transactionId());
        assertEquals("9007199254740993", response.result().balanceAfter());
        assertEquals("9007199254740994", response.result().walletVersion());
        assertEquals(NOW, response.result().completedAt());
    }

    /** 无库存终态保留确定的零领取量，不包含流水或成功钱包快照。 */
    @Test
    void soldOutHasNoSuccessSnapshot() {
        var response = CoinRequestViews.snapshot("alice", REQUEST, soldOut(), null, wallet(0, 0));
        assertEquals(Status.SOLD_OUT, response.status());
        assertEquals("0", response.result().amount());
        assertNull(response.result().transactionId());
        assertNull(response.result().balanceAfter());
        assertNull(response.result().walletVersion());
        assertEquals(NOW, response.result().completedAt());
    }

    /** 已有记录的不同合法指纹为协议冲突，格式损坏则明确不可用。 */
    @Test
    void separatesProtocolConflictFromCorruptIdentity() {
        var original = soldOut();
        for (String fingerprint : Arrays.asList(null, "broken", "A".repeat(64))) {
            var row = new CoinRequestEntity(
                "alice",
                REQUEST,
                original.operation(),
                fingerprint,
                original.status(),
                null,
                0,
                null,
                null,
                NOW
            );
            assertEquals(
                503,
                assertThrows(ApiException.class, () ->
                    CoinRequestViews.validateRequest("alice", REQUEST, row)
                ).status
            );
        }
        var conflict = new CoinRequestEntity(
            "alice",
            REQUEST,
            original.operation(),
            "a".repeat(64),
            original.status(),
            null,
            0,
            null,
            null,
            NOW
        );
        assertEquals(
            409,
            assertThrows(ApiException.class, () ->
                CoinRequestViews.validateRequest("alice", REQUEST, conflict)
            ).status
        );
        assertEquals(
            503,
            assertThrows(ApiException.class, () ->
                CoinRequestViews.validateRequest("bob", REQUEST, original)
            ).status
        );
    }

    /** 成功缺流水、错所有权或错来源不能被包装成有效成功。 */
    @Test
    void refusesMissingWrongOwnerAndWrongSourceLedger() {
        var request = success(1, 1);
        for (var ledger : Arrays.asList(
            null,
            new CoinTransactionEntity(
                TRANSACTION,
                "bob",
                1,
                CoinSource.POOL_CLAIM,
                CoinClaimIdentity.reference(REQUEST),
                1,
                1,
                NOW
            ),
            new CoinTransactionEntity(
                TRANSACTION,
                "alice",
                1,
                CoinSource.ACHIEVEMENT,
                CoinClaimIdentity.reference(REQUEST),
                1,
                1,
                NOW
            ),
            new CoinTransactionEntity(
                TRANSACTION,
                "alice",
                1,
                CoinSource.POOL_CLAIM,
                "coin-claim:other",
                1,
                1,
                NOW
            )
        ))
            assertUnavailable(() ->
                CoinRequestViews.snapshot("alice", REQUEST, request, ledger, wallet(1, 1))
            );
    }

    /** 流水的 ID、数量、余额、版本或时间与终态不符时拒绝返回。 */
    @Test
    void refusesMismatchingLedgerSnapshot() {
        var request = success(1, 1);
        for (var ledger : Arrays.asList(
            new CoinTransactionEntity(
                REQUEST,
                "alice",
                1,
                CoinSource.POOL_CLAIM,
                CoinClaimIdentity.reference(REQUEST),
                1,
                1,
                NOW
            ),
            new CoinTransactionEntity(
                TRANSACTION,
                "alice",
                1,
                CoinSource.POOL_CLAIM,
                CoinClaimIdentity.reference(REQUEST),
                2,
                1,
                NOW
            ),
            ledger(2, 1),
            ledger(1, 2),
            new CoinTransactionEntity(
                TRANSACTION,
                "alice",
                1,
                CoinSource.POOL_CLAIM,
                CoinClaimIdentity.reference(REQUEST),
                1,
                1,
                NOW + 1
            )
        ))
            assertUnavailable(() ->
                CoinRequestViews.snapshot("alice", REQUEST, request, ledger, wallet(1, 1))
            );
    }

    /** 丢失钱包、钱包版本倒退或相同版本余额不符时不可确认成功。 */
    @Test
    void refusesInconsistentWalletAndOrphanSoldOutLedger() {
        for (var wallet : Arrays.asList(
            null,
            wallet(0, 0),
            wallet(2, 1),
            new WalletEntity("bob", 1, 1, NOW - 1, NOW)
        ))
            assertUnavailable(() ->
                CoinRequestViews.snapshot("alice", REQUEST, success(1, 1), ledger(1, 1), wallet)
            );
        assertUnavailable(() ->
            CoinRequestViews.snapshot("alice", REQUEST, soldOut(), ledger(1, 1), wallet(1, 1))
        );
    }

    /** 构造待转换的成功快照，纯展示测试不代表实际领取事务已实现。 */
    private CoinRequestEntity success(long balance, long version) {
        return new CoinRequestEntity(
            "alice",
            REQUEST,
            CoinRequestOperation.COIN_CLAIM,
            CoinClaimIdentity.fingerprint(),
            CoinRequestState.SUCCEEDED,
            TRANSACTION,
            1,
            balance,
            version,
            NOW
        );
    }

    /** 构造确定无库存终态。 */
    private CoinRequestEntity soldOut() {
        return new CoinRequestEntity(
            "alice",
            REQUEST,
            CoinRequestOperation.COIN_CLAIM,
            CoinClaimIdentity.fingerprint(),
            CoinRequestState.SOLD_OUT,
            null,
            0,
            null,
            null,
            NOW
        );
    }

    /** 构造与原领取来源绑定的历史流水。 */
    private CoinTransactionEntity ledger(long balance, long version) {
        return new CoinTransactionEntity(
            TRANSACTION,
            "alice",
            version,
            CoinSource.POOL_CLAIM,
            CoinClaimIdentity.reference(REQUEST),
            1,
            balance,
            NOW
        );
    }

    /** 构造供历史快照核对的当前钱包。 */
    private WalletEntity wallet(long balance, long version) {
        return new WalletEntity("alice", balance, version, NOW - 1, NOW + 1);
    }

    /** 损坏关系应明确 503，不允许悄悄返回 UNKNOWN 或成功。 */
    private void assertUnavailable(org.junit.jupiter.api.function.Executable operation) {
        assertEquals(503, assertThrows(ApiException.class, operation).status);
    }
}
