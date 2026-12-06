package cn.imlaomi.cloud.growth.dto;

import cn.imlaomi.cloud.growth.entity.CoinSource;
import java.util.List;

/** 成长只读接口的明确业务类型，金额和版本不使用前端浮点数。 */
public final class GrowthReadDtos {

    /** 仅容纳命名 DTO，不需要实例。 */
    private GrowthReadDtos() {}

    /** 协议能力说明，不表示数据库、Redis 或每个业务依赖当前健康。 */
    public record Capabilities(
        /** 当前成长接口的协议版本。 */
        String protocol,
        /** 白白币标识，与记账模块人民币区分。 */
        String currency,
        /** 已实现功能，不包含尚未开发的徽章商城。 */
        List<String> features
    ) {
        /** 固化能力列表，避免调用方改变共享响应。 */
        public Capabilities {
            features = List.copyOf(features);
        }
    }

    /** 本人钱包及持久化成就概况，不触发远程达标检查或发奖。 */
    public record Overview(
        /** 当前余额的十进制字符串。 */
        String balance,
        /** 当前钱包版本字符串，未创建时为 0。 */
        String walletVersion,
        /** 是否已经存在钱包记录，查询本身不会创建。 */
        boolean walletInitialized,
        /** 钱包最近变更的 Unix 毫秒时间，无钱包时为空。 */
        Long walletUpdatedAt,
        /** 本人已解锁成就条数，包含停用后的历史。 */
        String unlockedAchievementCount
    ) {}

    /** 已验证的内部查询参数，不直接绑定客户端账号。 */
    public record TransactionQuery(
        /** 仅取严格小于该版本的记录，首页为空。 */
        Long beforeVersion,
        /** 每页 1～100 条，DAO 多取一条判断后续页。 */
        int pageSize,
        /** 可选固定来源枚举，为空查询所有来源。 */
        CoinSource sourceType
    ) {}

    /** 流水游标页，不返回他人账号、内部来源键或全表总数。 */
    public record TransactionPage(
        /** 按钱包版本从新到旧排列的历史流水。 */
        List<Transaction> items,
        /** 是否还存在下一页。 */
        boolean hasMore,
        /** 下一页应使用的版本字符串，没有下一页时为空。 */
        String nextBeforeVersion
    ) {
        /** 固化返回列表，保留本次读取的历史快照。 */
        public TransactionPage {
            items = List.copyOf(items);
        }
    }

    /** 一笔本人历史流水的公开展示模型。 */
    public record Transaction(
        /** 流水 UUID。 */
        String id,
        /** 成就奖励或发行池领取。 */
        CoinSource sourceType,
        /** 本笔白白币变动数的字符串。 */
        String delta,
        /** 本笔完成后的历史余额字符串，不代表当前余额。 */
        String balanceAfter,
        /** 本笔完成后的历史钱包版本字符串。 */
        String walletVersion,
        /** 本笔入账的 Unix 毫秒时间。 */
        long createdAt
    ) {}
}
