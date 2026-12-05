package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.CoinSource;

/**
 * 可信业务提交的一次入账命令，仅供同服务调用，由钱包业务层校验后执行。
 *
 * @param accountId 外层业务经服务端鉴权取得的账号，不由客户端指定领奖账号
 * @param sourceType 固定业务来源，当前只接受 ACHIEVEMENT
 * @param sourceReference 稳定来源键，同一成就重试时保留原值，不包含配置版本
 * @param delta 本次入账枚数，由服务端奖励快照决定，当前只允许 1 或 2
 */
public record WalletPostingCommand(
    String accountId,
    CoinSource sourceType,
    String sourceReference,
    long delta
) {}
