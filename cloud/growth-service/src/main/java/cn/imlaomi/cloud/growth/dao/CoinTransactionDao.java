package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 白白币流水持久化，不提供覆盖或删除历史流水的方法。 */
@Mapper
public interface CoinTransactionDao {
    /** 插入一笔流水，唯一键或金额约束冲突直接抛出，不忽略失败或覆盖原记录。 */
    int insert(CoinTransactionEntity transaction);

    /** 调用方须先在事务中锁定钱包，再按完整来源键执行当前读，缺失返回 null。 */
    CoinTransactionEntity findBySourceForUpdate(
        @Param("accountId") String accountId,
        @Param("sourceType") CoinSource sourceType,
        @Param("sourceReference") String sourceReference
    );
}
