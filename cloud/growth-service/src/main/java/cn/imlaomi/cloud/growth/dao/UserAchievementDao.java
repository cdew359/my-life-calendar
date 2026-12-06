package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.UserAchievementEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 已解锁成就的持久化，不提供修改或删除历史快照的方法。 */
@Mapper
public interface UserAchievementDao {
    /** 只计本人已持久化解锁条数，包含后来停用的历史，不查询远程进度。 */
    long countByAccount(@Param("accountId") String accountId);
    /** 普通只读查询本人全部解锁快照，停用成就仍保留，按编码稳定排序且不锁行。 */
    List<UserAchievementEntity> listByAccount(@Param("accountId") String accountId);

    /** 首次写入完整解锁快照，重复键或约束失败直接抛出，不覆盖历史。 */
    int insert(UserAchievementEntity achievement);

    /** 调用方须先在事务中锁钱包，再按账号和成就编码当前读；不存在返回 null。 */
    UserAchievementEntity findForUpdate(
        @Param("accountId") String accountId,
        @Param("achievementCode") String achievementCode
    );
}
