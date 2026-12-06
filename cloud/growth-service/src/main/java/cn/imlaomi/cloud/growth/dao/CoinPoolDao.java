package cn.imlaomi.cloud.growth.dao;

import cn.imlaomi.cloud.growth.entity.CoinPoolEntity;
import java.time.Instant;
import java.time.LocalDate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 单池持久化，不自动初始化，不调用网络或安排每日发行。 */
@Mapper
public interface CoinPoolDao {
    /** 显式首次创建零库存池；已有记录报重复，不覆盖日期或计数。 */
    int insertInitial(@Param("startDate") LocalDate startDate, @Param("now") long now);
    /** 普通读取单池，缺失返回 null，不重建或补发。 */
    CoinPoolEntity find();
    /** 在事务内锁池，领取路径必须先锁钱包；缺失返回 null。 */
    CoinPoolEntity findForUpdate();
    /** 同事务已插日期凭据后，按版本连续推进一至三十一天并增加相等数量。 */
    int recordIssues(
        @Param("expectedVersion") long expectedVersion,
        @Param("through") LocalDate through,
        @Param("amount") long amount,
        @Param("now") long now
    );
    /** 条件领取一枚并递增版本，库存不足、版本过期或溢出返回零。 */
    int tryClaim(@Param("expectedVersion") long expectedVersion, @Param("now") long now);
    /** 读取数据库当前时刻；JDBC 连接统一 UTC，业务再转为北京时间。 */
    Instant currentTime();
}
