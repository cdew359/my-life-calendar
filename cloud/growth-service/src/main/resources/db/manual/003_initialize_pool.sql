-- 仅在首次正式启用发行池时显式执行，采用数据库当天北京时间，不预发币。
-- 已存在池时普通 INSERT 必须失败，禁止覆盖历史日期、库存或发行量。
INSERT INTO growth_coin_pool
    (pool_id,issuance_start_date,issued_through,total_issued,total_claimed,available,version,created_at,updated_at)
VALUES ('daily',DATE(CONVERT_TZ(UTC_TIMESTAMP(3),'+00:00','+08:00')),NULL,0,0,0,0,
    CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS SIGNED),CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS SIGNED));
