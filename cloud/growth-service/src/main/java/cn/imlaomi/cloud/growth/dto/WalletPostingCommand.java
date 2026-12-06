package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.CoinSource;

/**
 * 可信业务提交的一次入账命令，仅供同服务调用，由钱包业务层校验后执行。
 *
 * @param accountId 外层业务经服务端鉴权取得的账号，不由客户端指定领奖账号
 * @param sourceType 固定业务来源，只接受 ACHIEVEMENT 或 POOL_CLAIM
 * @param sourceReference 稳定来源键，成就用 achievement:编码，领取用 coin-claim:标准小写UUID
 * @param delta 服务端决定的入账枚数，成就只允许 1 或 2，领取只允许 1
 */
public record WalletPostingCommand(
    String accountId,
    CoinSource sourceType,
    String sourceReference,
    long delta
) {}
