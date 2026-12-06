package cn.imlaomi.cloud.growth.util;

import cn.imlaomi.cloud.common.exception.ApiException;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 发行与领取核对实际连接，避免 REQUIRED 悄悄继承只读、RR 或其他数据源事务。 */
public final class GrowthTransactions {

    /** 工具类不创建实例。 */
    private GrowthTransactions() {}

    /** 必须绑定当前数据源的可写 RC 事务，不接受自动提交连接。 */
    public static void requireWritableReadCommitted(DataSource source) {
        if (
            !TransactionSynchronizationManager.isActualTransactionActive() ||
            TransactionSynchronizationManager.isCurrentTransactionReadOnly()
        ) throw new IllegalTransactionStateException("白白币操作需要可写 RC 事务");
        var connection = DataSourceUtils.getConnection(source);
        try {
            if (
                !DataSourceUtils.isConnectionTransactional(connection, source) ||
                connection.getAutoCommit() ||
                connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED
            ) throw new IllegalTransactionStateException(
                "白白币操作需要同一数据源的 READ_COMMITTED 事务"
            );
        } catch (SQLException failure) {
            throw new ApiException(503, "白白币事务状态暂不可用");
        } finally {
            DataSourceUtils.releaseConnection(connection, source);
        }
    }
}
