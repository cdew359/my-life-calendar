package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.CoinRequestEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 按账号和请求键隔离终态，没有修改或删除历史的入口。 */
@Mapper
public interface CoinRequestDao {
    /** 普通读取本人终态，缺失返回 null，调用方不能将缺失解释为失败。 */
    CoinRequestEntity find(
        @Param("accountId") String accountId,
        @Param("requestId") String requestId
    );
    /** 已锁本人钱包后在事务中当前读，核对并发请求是否已提交。 */
    CoinRequestEntity findForUpdate(
        @Param("accountId") String accountId,
        @Param("requestId") String requestId
    );
    /** 首次插入完整终态，重复键或引用约束失败直接抛出，不覆盖或忽略。 */
    int insert(CoinRequestEntity request);
}
