package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.BadgeDefinitionEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 商城持久化契约，写入须由调用方组织同库事务。 */
@Mapper
public interface BadgeDefinitionDao {
    /** 已上架目录包含售罄商品，游标和上限由业务层校验。 */
    List<BadgeDefinitionEntity> listVisible(
        @Param("afterCode") String afterCode,
        @Param("limit") int limit
    );
    /** 普通查询单品，缺失返回 null，不创建或补库存。 */
    BadgeDefinitionEntity find(@Param("code") String code);
    /** 已锁本人钱包及请求后，在现有事务中锁定商品当前版本与库存。 */
    BadgeDefinitionEntity findForUpdate(@Param("code") String code);
    /** 只插入缺失商品，重复编码不覆盖已有配置、库存、版本或时间。 */
    int insertMissing(BadgeDefinitionEntity definition);
    /** 按配置和库存版本售出唯一一枚，未上架、售罄或旧版本返回零。 */
    int trySell(
        @Param("code") String code,
        @Param("expectedDefinitionVersion") long expectedDefinitionVersion,
        @Param("expectedStockVersion") long expectedStockVersion,
        @Param("now") long now
    );
}
