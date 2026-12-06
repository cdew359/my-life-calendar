package cn.imlaomi.cloud.growth.dao;

import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/** Redis 只保护刷新频率，不保存永久发奖状态；所有实例使用同一账号键。 */
@Repository
public class AchievementRefreshLimitDao {

    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>(
        "if redis.call('SET',KEYS[1],'1','PX',ARGV[1],'NX') then return 0 end; " +
            "local ttl=redis.call('PTTL',KEYS[1]); if ttl<0 then return -1 end; return math.max(1,ttl)",
        Long.class
    );
    private final StringRedisTemplate redis;

    /** 注入共享 Redis 连接，脚本执行在任何数据库发奖事务之前。 */
    public AchievementRefreshLimitDao(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 原子取得五秒刷新资格；0 表示允许，正数为剩余毫秒，-1 表示键损坏。 */
    public Long acquire(String account) {
        return redis.execute(
            ACQUIRE,
            List.of("miji:growth:achievement-refresh:" + account),
            "5000"
        );
    }
}
