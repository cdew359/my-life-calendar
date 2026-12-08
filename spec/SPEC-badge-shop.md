# 规格：徽章商城 — V1

模块 ID：badge-shop。2026-12-07 用户确认分两步完成：S1 数据结构及 DAO，S2 Service 和五个 HTTP 接口；用户随后授权先提交推送 S1，再实现 S2。沿用 [成长模块边界](capability-map.md) 和 [白白币钱包](SPEC-baibai-coin.md)，不新增 JVM、数据库进程或中间件。

实施状态：S1 已提交推送（f815884）；S2 五接口已完成本地实现和验证。当前 common 20 项与 growth-service 259 项共 279 项普通回归及 Maven verify 通过；完整购买的 20 项实际 MySQL 8.4.13 专项、6 项 Redis 7.4 专项通过。S1 的 13 项 H2/19 项 MySQL 数据层专项仍保留；没有生产表、线上商城路由或前端页面。

## 目标与范围

- 首批“猫爪印”“小星星”“四叶草”，初始价格各 1 枚白白币，每种全服只有一枚；售出不补货。商品、订单、所有权和展示设置都保存在 miji_growth。
- 用户可购买不同徽章，选择一个已购买徽章在自己的日历展示，也可取消展示。V1 不做转赠、退款、二级交易、批量购买、购物车或管理后台。
- 账号来自现有服务端鉴权。家庭账本等其他模块与本功能无关；徽章与白白币不进入可上传覆盖的日历 JSON。
- MySQL 保存最终余额、库存、流水、订单和所有权。购买接口沿用抢币的 Redis 入口限流和同库事务模式，不引入 Redis 库存预占及跨存储回补。跨实例一致性依靠数据库条件更新、行锁、唯一约束和事务，不依赖本地锁。

## 两步交付

S1：手动增量迁移、幂等初始目录、四类实体和明确状态枚举、DAO/MyBatis、钱包条件扣减 SQL、持久化与真实 MySQL 并发验证。不会创建生产表或开放购买业务；现有 WalletService.post 仍拒绝商城扣款。

S2：事务编排、库存/扣款/流水/订单/所有权原子提交、参数与历史一致性校验、Redis 限流、公开 DTO 和五个接口。现有钱包读取和流水展示届时增加明确的商城支出规则；S1 不因此宣称已经支持购买。

## 数据结构

### growth_badge_definition

稳定 code 主键；name、description、icon_key 为展示配置；price 为正整数白白币（1～1000000），enabled 控制上架；version 为商品配置版本；remaining_stock 为 0 或 1，stock_version 与库存配套（1/0 或 0/1），只能通过条件更新从一枚扣至零。created_at/updated_at 使用服务端 Unix 毫秒。

价格可配置是为后续商品预留，首批仍为 1。图标是固定资源键，不存任意 URL/HTML/脚本。已有 code 不删除、不复用；名称/价格/上下架修改时必须递增配置 version，不能重置库存。目录补齐仅插入缺失定义，不覆盖既有配置或已售库存。

### growth_badge_order

id 为服务端 UUID；(account_id,request_id) 唯一，fingerprint 为规范请求摘要，badge_code 引用商品。保存 definition_version、名称/图标/价格快照；status 为 SUCCEEDED、SOLD_OUT、INSUFFICIENT_BALANCE、UNAVAILABLE、PRODUCT_CHANGED 之一。只有最终成功/确定业务失败才插入，不持久化 UNKNOWN 或伪成功的 PROCESSING。

成功记录 charged_coins=price_snapshot，transaction_id 非空，balance_after>=0，wallet_version>0；失败 charged_coins=0，流水/余额/版本快照为 NULL。transaction_id 全局唯一且复合外键限定为本人流水；历史订单不可覆盖或删除。快照与扣款来源/金额关系由第二步业务层再复核，外键不替代全部业务核对。

### growth_user_badge

badge_code 为主键，因此全服同一徽章最多一个所有者。account_id、order_id、order_status、acquired_at 通过复合外键匹配本人该徽章的 SUCCEEDED 订单及完成时间；order_id 唯一，同一订单只能产生一个所有权。失败订单、他人订单不能授予徽章。所有权永久保留，不提供修改/删除 DAO。

### growth_badge_display

account_id 主键，badge_code 可空；复合外键 (badge_code,account_id) 指向本人所有权，不能佩戴他人徽章。version 初始 0、每次变更递增，取消展示保留行而非删除，避免版本重置造成旧请求覆盖；时间使用 Unix 毫秒。查询不会初始化记录，写入口显式补缺且不覆盖已有设置。

### 钱包及流水扩展

增加 SHOP_PURCHASE 来源，数据库只允许 -1～-1000000 的商城扣款，原 ACHIEVEMENT +1/+2、POOL_CLAIM +1 不变。S1 仅开放持久化表达能力，不改 WalletService 的业务入账白名单。WalletDao.tryDebit 按账号、版本、正金额、余额与版本上限条件扣减；必须与对应流水及商城写入放入同一事务，不能直接当成公开扣款功能。

## DAO 边界

- 商品：普通查单品/已上架有界目录、锁定当前读、只插缺失定义、条件售出。
- 订单：按本人请求或订单身份普通查询、持有钱包锁后的请求当前读、首次终态插入；重复键直接失败，不忽略或 upsert 历史。
- 所有权：查全局单品所有者供事务核对、查本人单品及有界列表、首次插入；全局查询不直接作为公开他人信息接口。
- 展示：普通/锁定读取、显式初始化缺失行、按预期版本设置或清空徽章。
- 所有 SQL 使用绑定参数；锁定读禁用缓存并刷新 MyBatis 本地缓存。S2 校验分页参数后才能传入 limit，不允许无界扫描。

## 第二步五个接口的契约

2026-12-07 用户要求先提交并推送 S1，再一次完成这五个接口，S2 已授权实施。目录及本人列表使用 afterCode 稳定编码游标，pageSize 默认 20、范围 1～100；响应含 items、hasMore、nextAfterCode，本人列表另含 display。GET 不初始化数据、访问 Redis 或锁行。

POST 严格接受最多 1KB 的三个字段，expectedDefinitionVersion 为正整数字符串；PUT 严格接受 badgeCode（可为 null）和 expectedVersion（非负整数字符串）。拒绝多余、重复字段、尾随 JSON、数字冒充版本及客户端账号/价格。购买返回 requestId、status、result、replayed；未知 result=null，确定结果包含商品快照、chargedCoins、transactionId、balanceAfter、walletVersion、completedAt。GET 的 replayed=false，只有重复 POST 为 true。

商品不存在返回 404、不保存失败订单；配置变化、停用、售罄、余额不足按此优先顺序保存永久业务终态。相同请求改商品或预期配置版本返回 409。POST 首先只读查原结果，命中绕过 Redis；新请求每账号 5 次/秒、全局 20 次/秒，使用独立 badge-shop-rate 命名空间、共享 Lua 实现，故障 503、限流 429/Retry-After。没有自动重试数据库写事务。

PUT 在钱包→展示记录的 RC 事务中进行版本比较，只能选择本人已购徽章；取消同样递增版本，旧版本返回 409（即使目标值相同），客户端应 GET 核对而非覆盖。第一次显式设置会初始化设置，普通 GET 返回未创建的 null/0。所有成功响应 no-store，不新增生产路由。能力列表增加已实现的 shop-badges、badge-purchases、badge-purchase-results、owned-badges、badge-display；钱包只读协议开放 SHOP_PURCHASE 负流水，WalletService.post 仍是奖励入账白名单。

| 接口 | 用途 |
| --- | --- |
| GET /api/growth/shop/badges | 读取已上架目录，已售商品仍展示售罄 |
| POST /api/growth/shop/purchases | requestId、badgeCode、expectedDefinitionVersion，数量固定一枚，客户端不能指定价格/账号 |
| GET /api/growth/shop/purchases/{requestId} | 查询本人的永久购买结果，缺失返回 UNKNOWN，不证明失败 |
| GET /api/growth/badges/mine | 查询本人拥有的徽章及当前展示选择 |
| PUT /api/growth/badges/display | badgeCode 或 null、expectedVersion；只允许佩戴本人徽章 |

数量、价格、余额及版本的公开协议采用十进制字符串。购买请求身份标准小写 UUID，同一请求的商品/预期配置版本参与指纹；重复请求复用原终态，价格变化不能静默按新价格扣款。DTO、严格解析、HTTP 错误和限流均由 S2 实现。

## 事务与故障边界

购买锁顺序：本人钱包 → 本人订单请求 → 单个商品 → 流水/所有权，整笔同库事务。仅购买一件，不锁第二个钱包；展示更新同样先锁本人钱包再锁展示记录。商品被他人买走、余额不足或配置变化会保存确定失败结果；新尝试使用新请求 ID。

未知提交、超时、连接中断必须以原请求 ID 查询；不能根据 UNKNOWN、Redis TTL 或断网回补库存/退币/重复扣款。Redis 不持有最终库存，也不靠 Redis 重启重置库存。

## 项目结构、风格与命令

数据层在 cloud/growth-service 的 entity、dao、resources/mapper、resources/db/manual；测试在 src/test/java 和 src/test/resources。实体每个字段注明用途，DAO 每个方法有简要功能说明，沿用明确 record、构造注入、MyBatis XML、参数绑定和统一格式。DDL 不加入应用启动自动执行。

```java
/** 在已有事务中，按配置及库存版本仅售出尚未出售的一枚徽章。 */
int trySell(String code, long expectedDefinitionVersion, long expectedStockVersion, long now);
```

```powershell
mvn --batch-mode --no-transfer-progress -f cloud/pom.xml -pl growth-service -am verify
$env:GROWTH_MYSQL_IT_SUITE='badge-shop'
node cloud/tests/growth-wallet-mysql.mjs
npm run format:check
npm run comments:check
npm run public:check
```

## 验证与成功条件

S1：H2/真实 Mapper 验证空值映射、绑定参数、大小写/账号隔离、条件库存和余额扣减、订单幂等、失败快照、全局唯一所有权、禁止失败/跨用户订单授予徽章、展示所有权和版本，以及完整事务回滚。

专用本机 MySQL 8.4 实际执行原始迁移及商城增量，核对旧钱包/奖励不变。两个独立应用上下文并发争一枚只允许一次扣减，重复订单只允许一份终态，同账号并发扣款不产生负余额；行锁释放后可继续。测试库存/扣款直接 DAO 操作仅验证数据库层，不能据此宣称购买事务接口完成。

S2 验证真实 HTTP/事务/Redis 和完整并发扣款、所有权与订单守恒。网页/客户端和生产发布属于后续步骤。

边界：不改生产、不新增依赖；按用户要求先提交推送 S1，S2 新文件加入 Git 暂存。永不覆盖钱包、订单、所有权或已售库存；数据库配置变更不能重发奖励或复用已出售商品。
