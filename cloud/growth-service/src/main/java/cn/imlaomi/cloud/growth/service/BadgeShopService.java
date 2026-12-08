package cn.imlaomi.cloud.growth.service;

import cn.imlaomi.cloud.growth.dto.BadgeShopDtos.*;
import cn.imlaomi.cloud.growth.util.BadgeShopRequests;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 商城 HTTP 编排，外层不持有数据库事务，读写都调用独立 Spring 代理。 */
@Service
@Transactional(propagation = Propagation.NEVER)
public class BadgeShopService {

    private final BadgeShopReadService reads;
    private final BadgePurchaseTransactionService purchases;
    private final BadgeDisplayTransactionService displays;
    private final BadgePurchaseRateLimiter limits;

    /** 注入独立代理，确保网络准入和真实提交边界生效。 */
    public BadgeShopService(
        BadgeShopReadService reads,
        BadgePurchaseTransactionService purchases,
        BadgeDisplayTransactionService displays,
        BadgePurchaseRateLimiter limits
    ) {
        this.reads = reads;
        this.purchases = purchases;
        this.displays = displays;
        this.limits = limits;
    }

    /** 目录查询只验证账号和分页，不创建钱包或限流键。 */
    public Catalog catalog(String account, String after, int size) {
        BadgeShopRequests.account(account);
        BadgeShopRequests.page(after, size);
        return reads.catalog(after, size);
    }

    /** 稳定请求先重放，只有新请求才占流量窗口；未知提交不自动再次写入。 */
    public PurchaseResponse purchase(String account, byte[] body) {
        BadgeShopRequests.account(account);
        var command = BadgeShopRequests.purchase(body);
        var previous = reads.replay(account, command);
        if (previous != null) return previous;
        limits.check(account);
        return purchases.purchase(account, command);
    }

    /** 查询本人原请求，不补单、退币、修库存或访问 Redis。 */
    public PurchaseResponse result(String account, String request) {
        BadgeShopRequests.account(account);
        BadgeShopRequests.requestId(request);
        return reads.result(account, request);
    }

    /** 本人拥有列表与当前展示在同一只读快照中取得。 */
    public Mine mine(String account, String after, int size) {
        BadgeShopRequests.account(account);
        BadgeShopRequests.page(after, size);
        return reads.mine(account, after, size);
    }

    /** 明确设置或取消，旧版本返回冲突，由调用方重新查询核对。 */
    public Display display(String account, byte[] body) {
        BadgeShopRequests.account(account);
        return displays.select(account, BadgeShopRequests.display(body));
    }
}
