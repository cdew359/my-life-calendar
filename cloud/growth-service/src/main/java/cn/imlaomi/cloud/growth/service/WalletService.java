package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.growth.dao.CoinTransactionDao;
import cn.imlaomi.cloud.growth.dao.WalletDao;
import cn.imlaomi.cloud.growth.dto.WalletPostingCommand;
import cn.imlaomi.cloud.growth.dto.WalletPostingResult;
import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import cn.imlaomi.cloud.growth.entity.WalletEntity;
import cn.imlaomi.cloud.growth.util.CoinClaimIdentity;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 同库钱包业务入口，写方法必须参加调用方已经开启的事务。 */
@Service
public class WalletService {

    private final WalletDao wallets;
    private final CoinTransactionDao coins;

    /** 注入使用同一 DataSource 的两个真实 MyBatis DAO。 */
    public WalletService(WalletDao wallets, CoinTransactionDao coins) {
        this.wallets = wallets;
        this.coins = coins;
    }

    /** 只读余额，合法账号尚无钱包时为零，不在查询时创建钱包。 */
    @Transactional(readOnly = true)
    public long balance(String account) {
        validateAccount(account);
        var wallet = wallets.find(account);
        if (wallet == null) return 0;
        validateWallet(account, wallet);
        return wallet.balance();
    }

    /** 在调用方事务中只补缺并锁定钱包，供后续成就业务统一遵守锁顺序。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public WalletEntity lock(String account) {
        requireWritableTransaction();
        validateAccount(account);
        return lockWallet(account);
    }

    /** 在已有可写事务中入账或返回原流水，返回结果仍须等待外层事务最终提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public WalletPostingResult post(WalletPostingCommand command) {
        //检查事务
        requireWritableTransaction();
        //参数校验
        validateCommand(command);
        //锁住钱包，并校验
        var wallet = lockWallet(command.accountId());
        //获取该奖励流水并锁住
        var previous = coins.findBySourceForUpdate(
            command.accountId(),
            command.sourceType(),
            command.sourceReference()
        );
        //如果该流水已存在，说明是重复执行
        if (previous != null) {
            //对象校验
            validateStoredReward(command, wallet, previous);
            //检查当前请求的金额与数据库中的是否一致
            if (previous.delta() != command.delta()) throw new ApiException(
                409,
                "同一奖励来源的白白币金额不一致"
            );
            return result(previous, true);
        }

        long balance;
        long version;
        try {
            //更新当前余额与版本号
            balance = Math.addExact(wallet.balance(), command.delta());
            version = Math.addExact(wallet.version(), 1);
        } catch (ArithmeticException failure) {
            throw new ApiException(409, "白白币余额或版本已达上限");
        }
        long now = System.currentTimeMillis();
        if (
            //更新
            wallets.updateBalance(command.accountId(), wallet.version(), balance, now) != 1
        ) throw new ApiException(409, "白白币钱包已变化，请使用原奖励来源重试");
        //创建流水记录
        var row = new CoinTransactionEntity(
            UUID.randomUUID().toString(),
            command.accountId(),
            version,
            command.sourceType(),
            command.sourceReference(),
            command.delta(),
            balance,
            now
        );
        if (coins.insert(row) != 1) throw new ApiException(503, "白白币流水写入失败");
        return result(row, false);
    }

    /** 两个写入口都已通过事务代理，此处复用补缺和行锁逻辑，不依赖同类方法上的注解。 */
    private WalletEntity lockWallet(String account) {
        //没有钱包的话创建钱包，有钱包复用原来的
        wallets.insertMissing(account, System.currentTimeMillis());
        //查钱包并锁住
        var wallet = wallets.findForUpdate(account);
        //钱包校验
        validateWallet(account, wallet);
        return wallet;
    }

    /** 进一步拒绝只读或非 Spring 事务，避免把写入落在自动提交连接上。 */
    private void requireWritableTransaction() {
        if (
            !TransactionSynchronizationManager.isActualTransactionActive() ||
            TransactionSynchronizationManager.isCurrentTransactionReadOnly()
        ) throw new IllegalTransactionStateException("白白币写入需要已有的可写事务");
    }

    /** 只检查账号格式；账号存在性和登录有效性由外层可信调用方确认。 */
    private void validateAccount(String account) {
        if (account == null || !account.matches("[A-Za-z0-9_-]{1,48}")) throw new ApiException(
            400,
            "白白币账号无效"
        );
    }

    /** 拒绝未知来源、可变请求键及非固定奖励金额，在任何钱包写入前完成校验。 */
    private void validateCommand(WalletPostingCommand command) {
        if (command == null) throw new ApiException(400, "白白币入账参数无效");
        validateAccount(command.accountId());
        boolean achievement =
            command.sourceType() == CoinSource.ACHIEVEMENT &&
            command.sourceReference() != null &&
            command.sourceReference().matches("achievement:[A-Za-z0-9_-]{1,48}") &&
            (command.delta() == 1 || command.delta() == 2);
        boolean claim =
            command.sourceType() == CoinSource.POOL_CLAIM &&
            command.sourceReference() != null &&
            command.sourceReference().startsWith("coin-claim:") &&
            CoinClaimIdentity.isUuid(command.sourceReference().substring("coin-claim:".length())) &&
            command.delta() == 1;
        if (!achievement && !claim) throw new ApiException(400, "白白币入账来源或金额无效");
    }

    /** 发现异常钱包时明确失败，不修正、清零或继续生成流水。 */
    private void validateWallet(String account, WalletEntity wallet) {
        if (
            wallet == null ||
            !account.equals(wallet.accountId()) ||
            wallet.balance() < 0 ||
            wallet.version() < 0 ||
            wallet.createdAt() <= 0 ||
            wallet.updatedAt() <= 0
        ) throw new ApiException(503, "白白币钱包数据异常");
    }

    /** 返回旧结果前核对来源及基本快照关系，避免把损坏记录当作成功入账。 */
    private void validateStoredReward(
        WalletPostingCommand command,
        WalletEntity wallet,
        CoinTransactionEntity row
    ) {
        if (
            row.id() == null ||
            row.id().length() != 36 ||
            !command.accountId().equals(row.accountId()) ||
            row.sourceType() != command.sourceType() ||
            !command.sourceReference().equals(row.sourceReference()) ||
            (row.sourceType() == CoinSource.POOL_CLAIM
                ? row.delta() != 1
                : row.delta() != 1 && row.delta() != 2) ||
            row.balanceAfter() < row.delta() ||
            row.walletVersion() < 1 ||
            row.walletVersion() > wallet.version() ||
            row.createdAt() <= 0 ||
            (row.walletVersion() == wallet.version() && row.balanceAfter() != wallet.balance())
        ) throw new ApiException(503, "白白币奖励流水数据异常");
        try {
            if (!UUID.fromString(row.id()).toString().equals(row.id())) throw new ApiException(
                503,
                "白白币奖励流水数据异常"
            );
        } catch (IllegalArgumentException failure) {
            throw new ApiException(503, "白白币奖励流水数据异常");
        }
    }

    /** 保留原流水快照；此结果本身不代表外层事务已经提交。 */
    private WalletPostingResult result(CoinTransactionEntity row, boolean replayed) {
        return new WalletPostingResult(
            row.id(),
            row.sourceType(),
            row.sourceReference(),
            row.delta(),
            row.balanceAfter(),
            row.walletVersion(),
            row.createdAt(),
            replayed
        );
    }
}
