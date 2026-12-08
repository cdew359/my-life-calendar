package cn.imlaomi.cloud.growth.dao;

import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/** 抢币与商城共用的一秒流量算法，命名空间独立，不保存库存、钱包或永久结果。 */
@Repository
public class CoinClaimLimitDao {

    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>(
        "local a=tonumber(ARGV[1]); local g=tonumber(ARGV[2]); " +
            "if not a or not g or a<1 or g<1 or a>20000 or g>20000 or a%1~=0 or g%1~=0 then return -1 end; " +
            "local n={0,0}; local t={1000,1000}; local limits={a,g}; local wait=0; " +
            "for i=1,2 do local v=redis.call('GET',KEYS[i]); if v then " +
            "if not string.match(v,'^%d+$') or string.len(v)>5 then return -1 end; " +
            "n[i]=tonumber(v); t[i]=redis.call('PTTL',KEYS[i]); " +
            "if n[i]>20000 or t[i]<1 or t[i]>1000 then return -1 end end; " +
            "if n[i]>=limits[i] then wait=math.max(wait,t[i]) end end; " +
            "if wait>0 then return wait end; " +
            "for i=1,2 do if n[i]==0 and redis.call('EXISTS',KEYS[i])==0 then " +
            "redis.call('SET',KEYS[i],'1','PX',1000) else redis.call('INCR',KEYS[i]) end end; return 0",
        Long.class
    );
    private final StringRedisTemplate redis;

    /** 注入已有 Redis 连接，两键保留相同 hash tag，便于集群同槽执行。 */
    public CoinClaimLimitDao(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 0 为允许，正数为等待毫秒，-1 或脚本异常为损坏/不可用；拒绝不扣业务库存。 */
    public Long acquire(String account, int accountLimit, int globalLimit) {
        return execute("coin-claim-rate", account, accountLimit, globalLimit);
    }

    /** 商城复用同一原子窗口算法，键空间独立，不挤占抢币流量名额。 */
    public Long acquireShop(String account, int accountLimit, int globalLimit) {
        return execute("badge-shop-rate", account, accountLimit, globalLimit);
    }

    /** 命名空间只能由本类固定入口选择，不接受来自 HTTP 的任意键名。 */
    private Long execute(String namespace, String account, int accountLimit, int globalLimit) {
        return redis.execute(
            ACQUIRE,
            List.of(
                "miji:growth:{" + namespace + "}:account:" + account,
                "miji:growth:{" + namespace + "}:global"
            ),
            Integer.toString(accountLimit),
            Integer.toString(globalLimit)
        );
    }
}
