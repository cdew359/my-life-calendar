package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.UserAchievementDao;
import cn.imlaomi.cloud.growth.dto.AchievementProgress;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult;
import cn.imlaomi.cloud.growth.dto.AchievementUnlockResult.Status;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.entity.AchievementLevel;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 单项成就的本地事务编排；进度须由可信调用方在事务外取得，不接受客户端自报数量。 */
@Service
public class AchievementUnlockService {

    private final AchievementDefinitionService definitions;
    private final UserAchievementDao achievements;
    private final WalletService wallets;
    private final CoinTransactionDao coins;
    private final DataSource dataSource;

    /** 注入同库成就与钱包依赖，不进行远程统计或 HTTP 奖励转账。 */
    public AchievementUnlockService(
        AchievementDefinitionService definitions,
        UserAchievementDao achievements,
        WalletService wallets,
        CoinTransactionDao coins,
        DataSource dataSource
    ) {
        this.definitions = definitions;
        this.achievements = achievements;
        this.wallets = wallets;
        this.coins = coins;
        this.dataSource = dataSource;
    }

    /** 原子解锁一项并奖励；若加入调用方事务，结果仍须等待外层最终提交。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AchievementUnlockResult unlock(
        String account,
        String code,
        long expectedVersion,
        AchievementProgress progress
    ) {
        requireWritableTransaction();
        validateArguments(account, code, expectedVersion, progress);

        // 同账号的所有奖励先锁同一钱包，既保护余额，也统一重复解锁的串行顺序。
        wallets.lock(account);
        var previous = achievements.findForUpdate(account, code);
        if (previous != null) return replay(account, code, previous);

        // 只有新解锁使用当前规则；历史奖励不受改门槛、改等级或停用影响。
        var definition = definitions.lockForAward(code, expectedVersion);
        String reference = "achievement:" + code;
        // 未达标也不能把已存在的孤立奖励流水当成正常状态返回。
        if (
            coins.findBySourceForUpdate(account, CoinSource.ACHIEVEMENT, reference) != null
        ) throw inconsistent();
        long metricValue = switch (definition.metricType()) {
            case PLAN_COMPLETED_COUNT -> progress.completedPlanCount();
            case DIARY_ENTRY_COUNT -> progress.diaryEntryCount();
        };
        if (metricValue < definition.targetValue()) return new AchievementUnlockResult(
            Status.NOT_REACHED,
            null
        );

        long reward = rewardFor(definition.level());
        var posting = wallets.post(
            new WalletPostingCommand(account, CoinSource.ACHIEVEMENT, reference, reward)
        );
        if (posting.replayed()) throw inconsistent();

        var unlocked = new UserAchievementEntity(
            account,
            code,
            definition.version(),
            definition.name(),
            definition.metricType(),
            definition.targetValue(),
            metricValue,
            definition.level(),
            reward,
            reference,
            posting.createdAt()
        );
        // 此处失败会将同事务中已写入的钱包和流水一并回滚，不能吞掉约束异常。
        if (achievements.insert(unlocked) != 1) throw inconsistent();
        return new AchievementUnlockResult(Status.UNLOCKED, unlocked);
    }

    /** 拒绝只读、错误数据源或隔离级别；REQUIRED 加入外层时不会自动覆盖其事务设置。 */
    private void requireWritableTransaction() {
        if (
            !TransactionSynchronizationManager.isActualTransactionActive() ||
            TransactionSynchronizationManager.isCurrentTransactionReadOnly()
        ) throw new IllegalTransactionStateException("成就解锁需要可写事务");
        var connection = DataSourceUtils.getConnection(dataSource);
        try {
            // RR 下不存在记录的锁定查询可能锁住插入间隙，导致不同账号互相等待。
            if (
                !DataSourceUtils.isConnectionTransactional(connection, dataSource) ||
                connection.getAutoCommit() ||
                connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED
            ) throw new IllegalTransactionStateException(
                "成就解锁需要同一数据源的 READ_COMMITTED 事务"
            );
        } catch (SQLException failure) {
            throw new ApiException(503, "成就事务状态暂不可用");
        } finally {
            // 已绑定事务的连接不会在此关闭，仍由外层事务管理器负责提交、回滚和释放。
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    /** 参数检查不替代登录或进度鉴权；账号和进度须由外层同一次可信查询绑定。 */
    private void validateArguments(
        String account,
        String code,
        long expectedVersion,
        AchievementProgress progress
    ) {
        if (
            account == null ||
            !account.matches("[A-Za-z0-9_-]{1,48}") ||
            code == null ||
            !code.matches("[A-Za-z0-9_-]{1,48}") ||
            expectedVersion < 1
        ) throw new ApiException(400, "成就解锁参数无效");
        if (
            progress == null ||
            progress.completedPlanCount() < 0 ||
            progress.diaryEntryCount() < 0 ||
            progress.calendarObservedAt() <= 0 ||
            progress.diaryObservedAt() <= 0
        ) throw new ApiException(503, "成长进度无效，请重新核对");
    }

    /** 复用已提交快照，并核对原奖励确实存在；异常历史不能被当作补发依据。 */
    private AchievementUnlockResult replay(
        String account,
        String code,
        UserAchievementEntity previous
    ) {
        String reference = "achievement:" + code;
        if (
            !account.equals(previous.accountId()) ||
            !code.equals(previous.achievementCode()) ||
            previous.definitionVersion() < 1 ||
            previous.nameSnapshot() == null ||
            previous.nameSnapshot().isBlank() ||
            previous.nameSnapshot().length() > 40 ||
            previous.metricTypeSnapshot() == null ||
            previous.targetValueSnapshot() < 1 ||
            previous.targetValueSnapshot() > 1000000000L ||
            previous.metricValueSnapshot() < previous.targetValueSnapshot() ||
            previous.levelSnapshot() == null ||
            previous.rewardCoins() != rewardFor(previous.levelSnapshot()) ||
            !reference.equals(previous.rewardReference()) ||
            previous.unlockedAt() <= 0
        ) throw inconsistent();
        var ledger = coins.findBySourceForUpdate(account, CoinSource.ACHIEVEMENT, reference);
        if (
            ledger == null ||
            ledger.delta() != previous.rewardCoins() ||
            ledger.createdAt() != previous.unlockedAt()
        ) throw inconsistent();

        // 已锁定并确认流水存在，钱包层再核对版本、历史余额和 UUID；只允许返回旧流水。
        var posting = wallets.post(
            new WalletPostingCommand(
                account,
                CoinSource.ACHIEVEMENT,
                reference,
                previous.rewardCoins()
            )
        );
        if (!posting.replayed()) throw inconsistent();
        return new AchievementUnlockResult(Status.ALREADY_UNLOCKED, previous);
    }

    /** 等级决定固定奖励，不允许数据库配置任意金额或客户端指定发放数量。 */
    private long rewardFor(AchievementLevel level) {
        return switch (level) {
            case SMALL -> 1;
            case LARGE -> 2;
        };
    }

    /** 返回稳定业务错误，不自动修复成就和奖励之间的不一致历史。 */
    private ApiException inconsistent() {
        return new ApiException(503, "成就与奖励记录不一致，请稍后重试");
    }
}
