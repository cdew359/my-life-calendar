# Spring Cloud Java 后端

Java 业务实现，保留网页、Electron 和 Node 兼容入口的同步协议。使用 Java 17、Boot 4.0.9、Cloud 2025.1.4、Alibaba 2025.1.0.0、MyBatis Starter 4.0.1、Spring AI 2.0.2。数据服务使用 MySQL、Redis、Elasticsearch；注册和配置由 Nacos 提供。

## 模块与职责

| 模块                | 职责                                           | 内部端口           |
| ------------------- | ---------------------------------------------- | ------------------ |
| gateway             | 显式公开 API 路由、服务发现与转发              | 8789               |
| user-service        | 账号、bcrypt、令牌、昵称、Redis 登录限流       | 8801               |
| calendar-service    | 快照合并、分享、计划草稿、日记 RAG、AI 治理    | 8802               |
| diary-service       | 日记版本、事务 outbox、有界线程池、ES 检索     | 8803               |
| bookkeeping-service | 独立个人账本、收支、版本与幂等、月度统计       | 8804               |
| growth-service      | 成就、白白币发行/抢领、钱包流水、唯一徽章商城与展示 | 8805               |
| common              | 跨服务协议、令牌、鉴权、异常与输入上限         | 无独立进程         |
| Nacos               | 注册与配置，Docker 容器，非 Maven 模块         | 8848 / 9848 / 8080 |

`registry/` 是历史 Eureka 源码，不在当前构建与运行模块中。业务服务采用 [Controller → Service → DAO](../docs/java-project-structure.md)，Mapper XML 随 JAR 打包。

生产部署使用现有 Nginx 替代 Java Gateway，原日历功能常驻三个业务 JVM；启用独立记账后增加第四个业务 JVM。Nacos 注册配置和内部 Feign 调用继续保留。健康协议接口由 user-service 提供。可选 Compose 覆盖文件为 `deploy/compose.nginx.yml` 与 `deploy/compose.bookkeeping.yml`，路由、令牌兼容与回退说明见 [Nginx Cloud 部署](../docs/nginx-cloud-deployment.md)。

## 构建和测试

从根目录执行，确保 Maven 使用 JDK 17：

```sh
mvn -f cloud/pom.xml clean verify
```

得到六个可执行 JAR（包括可选 Gateway、记账及成长服务），common 为普通依赖。测试覆盖真实 MyBatis XML/H2、事务、同步协议和模拟服务，无需个人服务器、Nacos 或模型密钥。同步对照用例由 TypeScript 生成，包含旧端字段、跨天时间线和生日规则。

成长服务与共用界面已实现；正式部署后触发2GB主机内存保护，现按用户决定停机保留数据，先在本机 Docker 体验。已接入 GET /api/growth/achievements 和 POST /api/growth/achievements/refresh：前者只读，后者核对可信进度并发放尚未领取的成就奖励。界面已接入0.8.0成长小屋。内部解锁与钱包同库事务已完成隔离 MySQL 8.4 验证，刷新冷却已通过隔离 Redis 7.4 双客户端并发验证。正常启动需准备独立表结构和 GROWTH_MYSQL_URL、GROWTH_MYSQL_USER、GROWTH_MYSQL_PASSWORD；TOKEN_SECRET、INTERNAL_KEY 必填，须与现有登录及用户服务一致。可选 LEGACY_TOKEN_SECRET 仅用于兼容旧登录会话。用户存在性每次通过固定 user-service 内部接口确认，不存在返回 401，依赖故障返回 503；不转发客户端令牌，不跟随重定向。远程统计另需三个服务配置一致的 GROWTH_BRIDGE_SECRET。刷新还需要 REDIS_HOST、REDIS_PORT、REDIS_PASSWORD 指向已有 Redis；连接与读取超时均为两秒，Redis 故障返回 503，GET 不调用刷新限流。GROWTH_DISCOVERY_ENABLED 默认 false，正式联调才显式启用 Nacos；自动化 HTTP 联调使用临时提供方与 SimpleDiscoveryClient；发布另已验证真实 Nacos/Feign，当前服务器停机状态另见发布说明。详见 [成就规格](../spec/SPEC-achievements.md)。

发行池的数据层已补齐三个实体、DAO/XML 与手动数据库/基础表/增量/首发初始化脚本，发行及领取业务见下文。入口说明见 [手动数据库与 DAO 指引](growth-service/src/main/resources/db/manual/README.md)。新脚本不在启动时执行，自动化迁移在本机临时 MySQL 验收；实际生产建表已显式执行，当前停机保留生产数据。MySQL 运行器支持 GROWTH_MYSQL_IT_SUITE=coin-pool（数据层）及 coin-claim（完整领取事务），默认 wallet 行为保持不变。

GET /api/growth/coin-pool 提供登录后的只读池状态：available、totalIssued、totalClaimed 为字符串，issuedThrough 为日期或 null；nextReleaseAt、observedAt 为 Unix 毫秒，issuanceCaughtUp 表示是否补齐全部到期日期。下一次发行时间指未来北京时间 07:00，漏发状态单独显示。池缺失返回 503，不自动初始化或补发；该 GET 不调用 Redis、日历或日记统计，仍通过用户服务确认账号。读取使用普通 SELECT 和独立短只读事务，不加库存行锁。

GET /api/growth/requests/{requestId} 已接入本人请求结果查询。路径只接受标准小写 UUID；响应含 requestId、operation、status、result，状态为 SUCCEEDED/SOLD_OUT/UNKNOWN。UNKNOWN 的 result 为 null，只表示尚未读到已提交记录，不证明失败。确定终态会在同一只读 RR 快照核对本人来源流水和钱包，金额/历史余额/版本为字符串；不匹配返回 503，不补发或修改历史。只读流水使用新增 findBySource，不复用 FOR UPDATE；该接口不要求池、Redis、日历或日记统计可用，仍需用户服务确认登录。

POST /api/growth/coin-claims 只接受 1KB 内的标准小写 requestId UUID JSON（拒绝未知/重复字段）。先查询本人终态重放，再以 Redis Lua 取得短窗口准入，补一批最多 31 天发行后，进入钱包→请求→池→流水的独立 RC 事务。成功时库存扣一、钱包加一、流水和结果一起提交；SOLD_OUT 持久化后不改变，同人可用新 ID 连续领取。返回扁平终态及 replayed，金额/余额/版本为字符串；超时保留原 ID 查询，不根据 UNKNOWN 补币。Redis 故障 503、限流 429/Retry-After；已提交重放可绕过 Redis。只有明确未写入的跨 07:00 补发异常允许事务外补发并有限重试，不自动重试未知提交或死锁。

GROWTH_COIN_CLAIM_ACCOUNT_PER_SECOND / GROWTH_COIN_CLAIM_GLOBAL_PER_SECOND 默认 5/20，范围 1～20000，是流量阈值而非每日领取资格。GROWTH_COIN_ISSUANCE_SCHEDULER_ENABLED 默认 false；正式首次初始化池后显式开启，启用启动补偿、每分钟检查及北京时间 07:00 唤醒，每次一批。POST 即使调度关闭也先检查补发；长时间积压每次推进一批后返回 503，后续继续，不记假 SOLD_OUT。JDBC 需使用 UTC 映射（见数据库指引）。本地验证不代表已打开生产路由或启用调度。

真实专项分别用 GROWTH_MYSQL_IT_SUITE=coin-claim 与 GROWTH_REDIS_IT_SUITE=coin-claim 运行已有 MySQL/Redis 运行器。两者均为本机临时资源，不连接服务器；默认套件仍保持原行为。

成长基础只读接口已补齐，随0.8.0界面交付；当前正式环境因容量保护停机。三个接口都要求现有签名登录，正常响应 no-store；账号只取登录上下文，不接受 accountId 覆盖。

| GET 路径 | 返回及边界 |
| --- | --- |
| /api/growth/capabilities | growth-v1、BAIBAI_COIN 和已支持 features；不查本地业务库或 Redis，不代表依赖实时健康，包含已实现的徽章商城能力 |
| /api/growth/overview | 本人 balance、walletVersion、walletInitialized、walletUpdatedAt、unlockedAchievementCount；数量和版本是字符串；只计已解锁历史，不刷新成就或查询远程进度 |
| /api/growth/wallet/transactions | 本人历史流水，支持 pageSize（默认20、1～100）、beforeVersion（正 long 字符串，严格小于）、sourceType（ACHIEVEMENT/POOL_CLAIM/SHOP_PURCHASE）；items、hasMore、nextBeforeVersion |

流水按钱包版本降序，最多多取一条判断下一页，不使用 OFFSET。首页示例 `/api/growth/wallet/transactions?pageSize=20`，下一页将返回的 nextBeforeVersion 原样作为 beforeVersion 传回；没有下一页时游标为 null。同账号新增流水由重新查询首页获取，不在后续旧页重复。金额、余额和版本以字符串输出，历史 balanceAfter 不被当前余额覆盖，不输出账号和内部 sourceReference。

能力检测没有业务 SQL；总览和流水使用独立短只读 RR 事务与普通 SELECT，核对钱包及最新流水的版本/余额，合法空钱包为零且不初始化，损坏或查询失败明确 503，不清洗或修账。不合并币池或徽章库存，也不访问 Redis、远程成就统计或奖励/领取服务。协议细节见 [钱包只读接口](../spec/SPEC-baibai-coin.md#2026-12-06已确认计划中的三个只读公开接口)。

成就刷新调用示例（已配置的成长服务，令牌从现有登录流程取得）：

```http
POST /api/growth/achievements/refresh
Authorization: Bearer <登录令牌>
Content-Type: application/json

{}
```

正文只能是 1KB 内的空对象，不传账号、进度或奖励。五秒内同账号只有一次可以开始刷新；429 响应的 Retry-After 指示剩余等待秒数。响应中 awardedCoins 和快照 rewardCoins 是十进制字符串，complete=false 时必须提示 pendingCodes 为待确认，不能把 HTTP 200 当作全部成功。后续显式刷新会核对历史，不重复发奖；Redis 仅保护频率，永久防重依靠 MySQL 事务和唯一约束。接口未接生产路由，也不会在启动时自动创建生产表。

普通 Maven verify 使用隔离 H2 和合成远程/Redis 边界，不要求运行 Docker。显式运行 `node cloud/tests/growth-refresh-redis.mjs` 可创建本机随机端口的 Redis 7.4 临时容器，使用两套独立连接工厂验证 Lua 并发、账号隔离和 TTL；需配置 JAVA_HOME、MAVEN_HOME，可选 MAVEN_REPO_LOCAL、DOCKER_EXE，离线依赖使用 GROWTH_REDIS_IT_OFFLINE=1。运行器只允许本机 Docker，上下文可由 GROWTH_REDIS_DOCKER_CONTEXT 指定；结束按本次标签清理容器和卷，不连接个人服务器，不清空已有 Redis。

记账单独使用 `miji_bookkeeping` schema 和受限账号，不依赖 calendar-service、ES、Redis 或 Spring AI。规格见 [记账 V1](../spec/SPEC-bookkeeping.md)，启动、回退和容量验证见 [开发与发布说明](../docs/development.md#独立记账服务)。`deploy/compose.bookkeeping.yml` 使用显式 profile，只在单独启动时增加第四个业务 JVM；不会随现有部署自动启用。

0.7.3 新增每笔收支归属 `scope=FAMILY|PERSONAL`（新增/编辑必填）。列表、月度和当日统计支持可选 `scope`，`UNCLASSIFIED` 查询历史空值；不改变账号隔离。升级前执行 [可空字段迁移](bookkeeping-service/src/main/resources/db/manual/README.md)，历史内容由用户自行分类，不自动回填。共用前端的归属筛选会同时刷新流水和整月统计。

## 启动完整业务

成长商城按 [两步规格](../spec/SPEC-badge-shop.md) 开发。表及种子脚本见 [数据库说明](growth-service/src/main/resources/db/manual/README.md)；已接入以下五个登录接口，账号仅来自服务端鉴权，成功响应均 no-store。0.8.0 增加共用成长界面、Nginx/可选 Gateway 路由及独立服务部署配置；手动建库、私有密钥、资源保护和备份见 [成长发布说明](../docs/growth-deployment.md)。不会在应用启动时自动创建生产表。

| 接口 | 用途 |
| --- | --- |
| GET /api/growth/shop/badges | 上架目录，含售罄商品；afterCode、pageSize（默认20，最多100） |
| POST /api/growth/shop/purchases | 购买一件；稳定 requestId 防重复扣款 |
| GET /api/growth/shop/purchases/{requestId} | 本人永久结果；未见记录为 UNKNOWN，不证明失败 |
| GET /api/growth/badges/mine | 本人徽章游标页和当前展示设置 |
| PUT /api/growth/badges/display | 设置/取消本人徽章展示，expectedVersion 防覆盖 |

购买正文只有三个字段，版本为字符串，价格从数据库读取：

```json
{"requestId":"00000000-0000-4000-8000-000000000001","badgeCode":"cat_paw","expectedDefinitionVersion":"1"}
```

每次新的购买意图生成新的标准小写 UUID，超时重试及结果核对保留原 ID。同编号改商品/版本返回 409。确定失败状态包括 PRODUCT_CHANGED、UNAVAILABLE、SOLD_OUT、INSUFFICIENT_BALANCE；这些结果不会在充值、重新上架或配置变更后自动变成成功。查询成功结果保留购买时的名称、价格和余额快照。

设置展示正文为 `{"badgeCode":"cat_paw","expectedVersion":"0"}`；取消为 `{"badgeCode":null,"expectedVersion":"1"}`。版本冲突返回 409，先 GET 本人列表核对，不能用旧版本覆盖。GET 没有设置时返回 null/0，不创建钱包。

购买准入使用独立 Redis 窗口，每账号默认 5 次/秒、全局 20 次/秒；可配置 GROWTH_SHOP_PURCHASE_ACCOUNT_PER_SECOND、GROWTH_SHOP_PURCHASE_GLOBAL_PER_SECOND（1～20000）。限流 429/Retry-After，Redis 故障 503；原终态重放不需要 Redis。最终库存、扣款、流水、订单、所有权在同一 MySQL RC 事务提交；没有 Redis 库存预占或自动回补。展示更新不扣币，永久防重不依赖 Redis TTL。

钱包读取新增 SHOP_PURCHASE 来源，delta 为负数字符串；WalletService.post 仍只接受已有两种奖励入账，扣款只在明确的购买事务内部执行。GROWTH_MYSQL_URL 必须沿用 UTC 连接要求：connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true，数据库时钟用于购买/展示时间，不能使用未确认的本机时区解释时间。

验收入口：GROWTH_MYSQL_IT_SUITE=badge-purchase 运行 `node cloud/tests/growth-wallet-mysql.mjs`；GROWTH_REDIS_IT_SUITE=coin-claim 运行 `node cloud/tests/growth-refresh-redis.mjs`，含商城独立窗口。两者仅使用自动清理的本机临时容器，JAVA_HOME、MAVEN_HOME 等设置与现有专项一致，不连接个人服务器。

完整运行依赖 MySQL、Redis、Nacos 和 ES，并在 Nacos `CALENDAR` 分组发布 `deploy/nacos-config/` 的非私密配置。密码、数据库连接和签名密钥只通过环境变量注入，见 [本地运行说明](../docs/development.md)。

`deploy/compose.yml` 是带小内存参数的部署参考，包含外部网络名称和必填环境项，需要适配自己的网络与连接，并非无需配置的一键演示。公开仓库保留可复用的示例、资源保护和备份脚本；个人服务器的一次性导入、归并和发布脚本留在本机，不作为学习环境的初始化命令。

日历按账号保存 JSON 快照；日记按账号和日期保存独立行及版本。Node 与 Java 的共享模式使用同一 MySQL 和 ES 索引。历史双入口模式的令牌签名独立；正式切换至 Nginx 时统一签名密钥，并可配置旧密钥兼容过渡会话。并未将所有 Plan 拆成关系表。

## 每周报告

[周报规格](../spec/SPEC-weekly-report.md)覆盖网页和 Windows 客户端。calendar-service 启动时按顺序加载 schema.sql 与 weekly.sql。已有库上线前先备份，按需由维护账号提前执行幂等建表脚本。三项业务服务 calendar-service、diary-service 和 bookkeeping-service 需通过私有环境设置同一个独立的 WEEKLY_BRIDGE_SECRET（至少 32 字符）。先升级两个只读提供方，再升级日历服务并更新 Nginx 路由与前端。缺少密钥时统计提供方拒绝请求，不能用空金额代替。无需成长服务。

公开的 /api/weekly/ 路径复用登录过滤器。GET reports 读取当前授权状态和历史摘要，PUT settings 提交 enabled 和 version。GET 或 PUT reports/{week}/{kind} 读取或编辑正文，子路径 seen 和 refresh 使用 POST。week 为周一日期，kind 可选 LIFE、WORK、FINANCE。两个 /internal/weekly/ 统计接口仅限私网签名调用。

开启需要用户单独同意，AI 沿用现有 DeepSeek 总开关、密钥、Redis 名额及每日配额。后台每 15 秒检查到期任务，单线程分批生成，周日北京时间 21:00 开始，周一 00:10 补算。任务表持久化游标、执行租约和重试状态。可通过 WEEKLY_SCHEDULER_ENABLED=false 暂停自动处理。关闭账号授权不删除历史。启用前用隔离账号确认内存余量，不用真实私人资料测试模型。

## AI 与 RAG

AI 默认关闭，承载在 calendar-service 中，不新增 JVM。事件提取只生成 DTO 草稿，不直接写入日历；问答先进行当前账号范围内的 ES 召回和 MySQL 版本回查，再由 Spring AI `RetrievalAugmentationAdvisor` 传递少量材料。全文检索一期不使用向量数据库。

Node 与 diary-service 使用绑定账号、用途、有效期和完整请求体的专用 HMAC，不复用另一入口的登录 token。模型密钥只提供给 Java 后端。配额、幂等、短缓存和元数据审计见 [AI 实现说明](../docs/ai-rag-implementation.md)。

本地测试不等于真实 Nacos/数据库/模型联调，也不保证 2GB 服务器容量。源码不附带个人部署配置、业务数据和密钥。

## 日志归档

`deploy/compose.logging.yml` 是可选日志覆盖配置：三个基础业务服务使用外部 Logback 配置，独立记账在 `deploy/compose.bookkeeping.yml` 中沿用相同配置；Nacos 使用从目标镜像原配置转换的 XML，保留原有日志分类。日志写入 `/opt/my-life/calendar-logs/<服务名>/`，应用当前日志为 `application.log`，Nacos 仍使用原分类文件名。按北京时间每天滚动，历史文件压缩为 `.gz`；超过 20MB 时同一天可以有多个分卷。

保留范围为今天和前 6 个日历日，Logback 的 `maxHistory=6` 对应 6 个历史日期；归档另有容量上限，超限时可能提前清理。Docker 控制台保留最近的有限日志作为排障缓冲，不承担完整的 7 天归档。

部署前需要创建日志目录，业务服务目录归 UID/GID `10001:10001` 所有。用 `deploy/logging/nacos_logback.py 原配置.xml nacos-logback.xml` 从实际 Nacos 镜像生成配置，再把生成文件放入部署目录的 `logging/`；不要覆盖 Nacos 的数据卷。将日志覆盖文件与既有生产配置一起合并校验后，逐个重建相关容器。

`deploy/logging/retain_logs.py --dry-run` 可预览过期清理。配套 systemd service/timer 每小时第 15 分钟执行一次，按文件名日期删除第 8 天及更早的归档，并压缩未压缩的历史日志；通过打开文件的 inode 跳过仍在写入的日志，避免长期空闲时历史文件一直不清理。定时单元中的部署路径需要按实际目录调整。

查看当前日志示例：

```sh
sudo tail -f /opt/my-life/calendar-logs/calendar-service/application.log
sudo ls -lh /opt/my-life/calendar-logs/nacos/
sudo systemctl status calendar-log-retention.timer
```
