package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.BadgeOrderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 商城持久化契约，写入须由调用方组织同库事务。 */
@Mapper
public interface BadgeOrderDao {
    /** 普通读取本人指定购买请求的永久终态，缺失不代表失败。 */
    BadgeOrderEntity findByRequest(
        @Param("accountId") String accountId,
        @Param("requestId") String requestId
    );
    /** 普通读取本人订单，不泄露其他账号同一订单身份。 */
    BadgeOrderEntity findById(@Param("accountId") String accountId, @Param("id") String id);
    /** 调用方先锁本人钱包，在现有事务中核对原请求是否已经提交。 */
    BadgeOrderEntity findByRequestForUpdate(
        @Param("accountId") String accountId,
        @Param("requestId") String requestId
    );
    /** 首次插入完整终态；重复键和约束错误直接抛出，不忽略或覆盖。 */
    int insert(BadgeOrderEntity order);
}
