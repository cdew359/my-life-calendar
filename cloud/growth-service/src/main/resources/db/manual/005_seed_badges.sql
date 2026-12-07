-- 仅补缺首批商品；重复执行不重置库存、价格、上下架、配置版本或已售状态。
-- 先执行 004；这是显式手动目录初始化，不是应用启动脚本。
SET @growth_badge_seed_time = FLOOR(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000);
INSERT INTO growth_badge_definition
    (code,name,description,icon_key,price,enabled,version,remaining_stock,stock_version,created_at,updated_at)
VALUES
    ('cat_paw','猫爪印','给认真记录生活的你，一枚独一无二的小爪印。','cat-paw',1,TRUE,1,1,0,@growth_badge_seed_time,@growth_badge_seed_time),
    ('little_star','小星星','把平凡的一天，点成闪亮的小星星。','little-star',1,TRUE,1,1,0,@growth_badge_seed_time,@growth_badge_seed_time),
    ('four_leaf_clover','四叶草','愿你记录的每一天，都藏着一点小幸运。','four-leaf-clover',1,TRUE,1,1,0,@growth_badge_seed_time,@growth_badge_seed_time)
ON DUPLICATE KEY UPDATE code=growth_badge_definition.code;
