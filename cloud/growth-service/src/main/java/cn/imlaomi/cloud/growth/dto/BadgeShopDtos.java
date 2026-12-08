package cn.imlaomi.cloud.growth.dto;

import java.util.List;

/** 商城公开协议；金额与版本为十进制字符串，不公开账号、指纹或内部来源键。 */
public final class BadgeShopDtos {

    /** 仅容纳明确的商城类型。 */
    private BadgeShopDtos() {}

    /** 购买结果多出 UNKNOWN，数据库只保存其余确定终态。 */
    public enum Status {
        UNKNOWN,
        SUCCEEDED,
        SOLD_OUT,
        INSUFFICIENT_BALANCE,
        UNAVAILABLE,
        PRODUCT_CHANGED,
    }

    /** 客户端确认的商品配置，不接受价格或购买数量。 */
    public record PurchaseCommand(
        /** 同一购买意图在超时重试时保持不变的 UUID。 */
        String requestId,
        /** 本次购买的稳定商品编码。 */
        String badgeCode,
        /** 用户在目录中确认过的商品配置版本。 */
        long expectedDefinitionVersion
    ) {}

    /** 展示选择与并发覆盖保护版本。 */
    public record DisplayCommand(
        /** 本人的目标徽章，null 表示取消展示。 */
        String badgeCode,
        /** 当前设置版本，用于阻止旧请求覆盖。 */
        long expectedVersion
    ) {}

    /** 当前上架商品与全服剩余库存。 */
    public record Product(
        /** 稳定商品编码。 */
        String code,
        /** 当前名称。 */
        String name,
        /** 当前商品介绍。 */
        String description,
        /** 固定图标资源键。 */
        String iconKey,
        /** 正整数白白币售价。 */
        String price,
        /** 购买时必须确认的配置版本。 */
        String definitionVersion,
        /** 全服唯一库存，零或一。 */
        String remainingStock,
        /** 售罄仍显示在上架目录中。 */
        boolean soldOut
    ) {}

    /** 稳定编码游标目录，售罄商品仍在目录中。 */
    public record Catalog(
        /** 当前页的上架商品。 */
        List<Product> items,
        /** 是否还有后续商品。 */
        boolean hasMore,
        /** 下一页编码游标，尾页为空。 */
        String nextAfterCode
    ) {
        /** 复制返回列表，调用方不能改变公开结果。 */
        public Catalog {
            items = List.copyOf(items);
        }
    }

    /** 购买时的商品及扣款快照，失败时三个资金关联字段为空。 */
    public record PurchaseResult(
        /** 服务端永久订单编号。 */
        String orderId,
        /** 原请求商品编码。 */
        String badgeCode,
        /** 作出决定时的名称快照。 */
        String name,
        /** 当时的图标快照。 */
        String iconKey,
        /** 当时的服务端报价，失败也保留报价。 */
        String price,
        /** 当时的商品配置版本快照。 */
        String definitionVersion,
        /** 实际扣币正数，失败为零。 */
        String chargedCoins,
        /** 本次成功扣款流水，失败为空。 */
        String transactionId,
        /** 扣款后的历史余额，失败为空。 */
        String balanceAfter,
        /** 扣款后的历史钱包版本，失败为空。 */
        String walletVersion,
        /** 确定终态的 Unix 毫秒时间。 */
        long completedAt
    ) {}

    /** POST 重放标志与 GET 未知状态明确区分。 */
    public record PurchaseResponse(
        /** 用于后续查询和重放的原请求 UUID。 */
        String requestId,
        /** 永久业务结果或尚未观察到记录的 UNKNOWN。 */
        Status status,
        /** 确定结果的快照，UNKNOWN 时为空。 */
        PurchaseResult result,
        /** 仅重复 POST 命中原结果时为真。 */
        boolean replayed
    ) {
        /** 只有已核对的原终态才能标记为重复 POST 的重放。 */
        public PurchaseResponse asReplay() {
            return new PurchaseResponse(requestId, status, result, true);
        }
    }

    /** 当前展示选择，尚无设置时为 null/0。 */
    public record Display(
        /** 当前展示的本人徽章，空表示不展示。 */
        String badgeCode,
        /** 下次修改需要携带的设置版本。 */
        String version
    ) {}

    /** 用户永久拥有的徽章，名称和图标取购买快照。 */
    public record OwnedBadge(
        /** 永久拥有的稳定徽章编码。 */
        String badgeCode,
        /** 购买时的名称快照。 */
        String name,
        /** 购买时的固定图标快照。 */
        String iconKey,
        /** 获得所有权的 Unix 毫秒时间。 */
        long acquiredAt
    ) {}

    /** 本人徽章有界列表与当前展示设置，不公开任何其他用户。 */
    public record Mine(
        /** 本人的当前页徽章。 */
        List<OwnedBadge> items,
        /** 是否有下一页。 */
        boolean hasMore,
        /** 下一页编码游标，尾页为空。 */
        String nextAfterCode,
        /** 当前设置，即使选中的徽章不在本页也返回。 */
        Display display
    ) {
        /** 防止调用方修改已返回的列表。 */
        public Mine {
            items = List.copyOf(items);
        }
    }
}
