package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.BadgeDisplayEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 商城持久化契约，写入须由调用方组织同库事务。 */
@Mapper
public interface BadgeDisplayDao {
    /** 普通读取展示选择，缺失不初始化，null 徽章表示主动取消展示。 */
    BadgeDisplayEntity find(@Param("accountId") String accountId);
    /** 调用方先锁本人钱包，再在现有事务中锁定展示选择。 */
    BadgeDisplayEntity findForUpdate(@Param("accountId") String accountId);
    /** 显式补缺空展示设置，已有徽章、版本和时间均保持不变。 */
    int insertMissing(@Param("accountId") String accountId, @Param("now") long now);
    /** 按本人及预期版本设置或清空，外键禁止使用别人的徽章；取消不删除版本。 */
    int updateSelection(
        @Param("accountId") String accountId,
        @Param("badgeCode") String badgeCode,
        @Param("expectedVersion") long expectedVersion,
        @Param("now") long now
    );
}
