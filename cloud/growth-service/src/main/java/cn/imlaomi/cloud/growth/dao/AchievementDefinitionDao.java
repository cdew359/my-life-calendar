package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.AchievementDefinitionEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/** 成就定义的数据库访问，不接收客户端提供的任意 SQL。 */
@Mapper
public interface AchievementDefinitionDao {
    /** 仅插入不存在的成就编码，已有配置保持原样。 */
    int insertMissing(AchievementDefinitionEntity definition);

    /** 按稳定编码顺序读取当前启用的定义，不使用二级缓存。 */
    List<AchievementDefinitionEntity> listEnabled();
}
