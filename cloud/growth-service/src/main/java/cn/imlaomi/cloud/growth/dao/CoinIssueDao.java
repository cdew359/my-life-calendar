package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.CoinIssueEntity;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 日期凭据只插入或读取，由外层事务与池计数一起提交。 */
@Mapper
public interface CoinIssueDao {
    /** 插入固定一枚的凭据，重复日期及非法金额直接由约束拒绝。 */
    int insert(CoinIssueEntity issue);
    /** 精确查询 daily 池某个日期的凭据，缺失返回 null。 */
    CoinIssueEntity findByDate(@Param("issueDate") LocalDate issueDate);
    /** 按包含边界的日期范围读取并排序，调用方负责限定范围。 */
    List<CoinIssueEntity> listBetween(
        @Param("from") LocalDate from,
        @Param("through") LocalDate through
    );
}
