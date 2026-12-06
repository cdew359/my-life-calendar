package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.CoinSource;
import cn.imlaomi.cloud.growth.entity.CoinTransactionEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 白白币流水持久化，不提供覆盖或删除历史流水的方法。 */
@Mapper
public interface CoinTransactionDao {
    /** 本人普通流水查询，按钱包版本倒序，游标和来源可空；调用方限制最多 101 行。 */
    List<CoinTransactionEntity> listByAccount(
        @Param("accountId") String accountId,
        @Param("beforeVersion") Long beforeVersion,
        @Param("sourceType") CoinSource sourceType,
        @Param("limit") int limit
    );
    /** 插入一笔流水，唯一键或金额约束冲突直接抛出，不忽略失败或覆盖原记录。 */
    int insert(CoinTransactionEntity transaction);

    /** 普通读取本人的完整业务来源流水，不锁行、不创建钱包，供只读结果核对。 */
    CoinTransactionEntity findBySource(
        @Param("accountId") String accountId,
        @Param("sourceType") CoinSource sourceType,
        @Param("sourceReference") String sourceReference
    );

    /** 调用方须先在事务中锁定钱包，再按完整来源键执行当前读，缺失返回 null。 */
    CoinTransactionEntity findBySourceForUpdate(
        @Param("accountId") String accountId,
        @Param("sourceType") CoinSource sourceType,
        @Param("sourceReference") String sourceReference
    );
}
