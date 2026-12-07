package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.UserBadgeEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 商城持久化契约，写入须由调用方组织同库事务。 */
@Mapper
public interface UserBadgeDao {
    /** 全局查单品所有权，仅供可信库存一致性核对，不直接作为公开他人信息接口。 */
    UserBadgeEntity findByCode(@Param("badgeCode") String badgeCode);
    /** 普通读取本人的指定徽章。 */
    UserBadgeEntity findOwned(
        @Param("accountId") String accountId,
        @Param("badgeCode") String badgeCode
    );
    /** 按本人及稳定商品编码游标有界查询，不读取其他人的徽章。 */
    List<UserBadgeEntity> listByAccount(
        @Param("accountId") String accountId,
        @Param("afterCode") String afterCode,
        @Param("limit") int limit
    );
    /** 由成功订单授予唯一所有权，失败订单或重复商品由约束拒绝。 */
    int insert(UserBadgeEntity badge);
}
