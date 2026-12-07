package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.WalletEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 按账号访问钱包；写事务由调用方开启并经钱包 Service 加入，不直接对外开放。 */
@Mapper
public interface WalletDao {
    /** 只补缺零余额钱包，已有余额、版本和时间不变，不用影响行数判断是否重复。 */
    int insertMissing(@Param("accountId") String accountId, @Param("now") long now);

    /** 普通查询不创建钱包，缺失返回 null，数据库错误交由上层处理。 */
    WalletEntity find(@Param("accountId") String accountId);

    /** 调用方须持有数据库事务，锁定当前账号钱包直到该事务提交或回滚。 */
    WalletEntity findForUpdate(@Param("accountId") String accountId);

    /** 调用方先锁钱包并计算余额；按预期版本更新并递增版本，未匹配或版本已到上限返回 0。 */
    int updateBalance(
        @Param("accountId") String accountId,
        @Param("expectedVersion") long expectedVersion,
        @Param("newBalance") long newBalance,
        @Param("now") long now
    );

    /** 在已有事务中按本人钱包版本和足额余额扣款；调用方必须同事务写流水及订单。 */
    int tryDebit(
        @Param("accountId") String accountId,
        @Param("expectedVersion") long expectedVersion,
        @Param("amount") long amount,
        @Param("now") long now
    );
}
