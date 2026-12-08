# 成长服务手动数据库脚本

这些脚本不在应用启动时运行。`spring.sql.init.mode=never` 保持不变，未引入 Flyway。先备份并审核目标库，生产迁移仍需单独发布；本轮仅在临时库验收。

| 文件                    | 用途                                                                    | 使用条件                                                                             |
| ----------------------- | ----------------------------------------------------------------------- | ------------------------------------------------------------------------------------ |
| 000_create_database.sql | 创建 miji_growth                                                        | 仅全新环境；已有库不要执行，不包含密码或用户配置                                     |
| 001_growth_base.sql     | 成就定义/解锁、钱包和流水四张基础表                                     | 仅空库，普通 CREATE 遇到已有表会失败，不能用于更新旧库                               |
| 002_coin_pool.sql       | 增加发行池、日期凭据、领取终态；放开受限 POOL_CLAIM +1 与流水所有权外键 | 已有基础表的增量，不重置余额、版本或历史；要求旧约束名 valid_coin_achievement_reward |
| 003_initialize_pool.sql | 显式保存首次启用当天的北京时间日期，创建零库存池                        | 仅首次启用；重复执行必须失败，不预先发行当天币                                       |
| 004_badge_shop.sql | 增加商品、订单、所有权、展示四张表；允许受限商城负流水 | 完成 001、002 后的手动增量，不依赖 003；不重置既有钱包和历史 |
| 005_seed_badges.sql | 补缺猫爪印、小星星、四叶草，各售 1 币、全服各一枚 | 完成 004 后显式执行；可重复执行，不覆盖已售库存或人工配置 |

001 和 002 不硬编码 USE，让调用方明确选择目标库；000 才创建固定业务库。MySQL DDL 有隐式提交，整份脚本不是事务迁移。002 先添加新 CHECK 和引用索引，成功后才移除旧 CHECK，避免迁移中间出现无金额约束的窗口。若任何步骤失败，检查已生效的 DDL 再继续，不能盲目重跑、删表或关闭约束。

新增约束包括：池内 available = total_issued - total_claimed、每日累计发行数与连续截止日期一致、版本和时间有效；发行日期联合主键、固定一枚、池外键；领取按账号/请求 ID 唯一、标准 UUID 和摘要格式、固定操作、终态金额与空值组合、所属钱包及成功流水账号一致、同一流水不允许关联两个请求。数据库没有 UNKNOWN/PROCESSING 终态。

SQL 外键保证存在性和所有权，不代替未来 Service 对来源、指纹、流水金额/快照及时间的完整核对；也不能在纯 SQL CHECK 中跨表证明所有发行日期凭据连续。调用方必须将日期凭据与池更新放进同一事务，并按钱包→请求→池的顺序锁定。DAO 单独扣库存不代表完整领取成功。

## DAO 与 XML

- CoinPoolDao：显式 insertInitial、find、findForUpdate、recordIssues、tryClaim、currentTime。批次连续日数必须与 amount 相符，范围 1～31；条件更新检查版本与溢出，返回 0 时不能继续发币。
- CoinIssueDao：insert、findByDate、listBetween；不能覆盖/删除日期凭据。
- CoinRequestDao：insert、find、findForUpdate；查询同时绑定账号与请求 ID，无记录返回 null，未来接口将其表达为 UNKNOWN。
- 普通读 useCache=false，锁定读额外 flushCache=true。事务由业务调用方负责，SQL 层不创建事务；MyBatis 已通过现有 MapperScan 和 classpath mapper 路径装配。
- currentTime 返回 Instant，JDBC 连接要求 UTC，例如 connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true；在 Java 中再转 Asia/Shanghai，禁止按本机默认时区推断发行日。

实体枚举已增加 POOL_CLAIM，数据库只允许 +1；现有 WalletService 仍只接受成就来源。后续领取 Service 接入时，再明确扩展其业务校验和完整事务，不能直接开放通用入账 API。

P4 已完成该有限扩展：WalletService 允许固定 coin-claim:标准小写UUID 来源的 POOL_CLAIM +1，仍拒绝 +2、负数或任意来源；由领取 Service 在同库 RC 事务中编排库存、钱包、流水与结果。上段记录的是 P1 阶段状态。没有通用入账 HTTP API。

## 本机验证

普通 H2 映射和约束：

```powershell
mvn --batch-mode --no-transfer-progress -f cloud/pom.xml -pl growth-service -am -Dtest=CoinPoolDaoTest -Dsurefire.failIfNoSpecifiedTests=false test
```

真实 MySQL 8.4：先启动本机 Docker，配置 JAVA_HOME、MAVEN_HOME；Windows 可配置 DOCKER_EXE。运行器仅允许本机专用测试库和随机密码，结束按本次标签清理容器与卷。

```powershell
$env:GROWTH_MYSQL_IT_SUITE='coin-pool'
node cloud/tests/growth-wallet-mysql.mjs
```

默认 suite=wallet 仍运行原有 17 项钱包/成就专项，不被新套件替换。新套件实际执行 001 和 002，迁移前保存旧成就奖励并核对迁移后原样保留；共用 H2 契约并增加双实例竞争/等待测试。它不执行 000 创建生产库，也不把 003 的当天日期写进任何已有业务库。

本阶段没有调度、补发业务、领取 Service 或 HTTP 入口，未创建生产表。测试中的库存条件更新和手工合成流水仅验证持久化层，不代表完整资金流程已实现或上线。

后续 P2 增量已接入只读 GET /api/growth/coin-pool：复用本页已有 find/currentTime 查询，不新增 DDL，不隐式执行 003。正式启用时仍需显式初始化发行起点；开发测试中的首次日期不应复制到生产。调度、补发和领取逻辑未因此开放。

后续 P3 接入 GET /api/growth/requests/{requestId}：只读请求终态、本人的来源流水和钱包；CoinTransactionDao 新增非锁定 findBySource，全部参数绑定且禁用二级缓存。不新增 DDL、不写 UNKNOWN 记录；读取缺失返回 UNKNOWN，损坏关系返回 503，不重建钱包或补发。查询测试中的终态/流水是合成样本，不能据此认为完整领取事务或发行调度已经实现。

P4 领取 POST 与发行 Service 复用已有四份 SQL，不新增迁移；新增 MySQL coin-claim 专项实际运行完整领取与发行事务。首次上线仍先运行适用的 DDL 与 003 显式保存当天起点，之后再开启调度；开发测试日期不能复制到生产。GROWTH_COIN_ISSUANCE_SCHEDULER_ENABLED 默认关闭，POST 自身仍检查到期补发。每个实例可以调度，数据库池锁及日期唯一键保证不会因实例数增加发行量。

P5 三个只读基础接口不新增 DDL：CoinTransactionDao 增加 listByAccount（签名账号过滤、版本游标、可选固定来源、绑定 LIMIT、降序普通 SELECT），UserAchievementDao 增加 countByAccount（仅本人永久解锁计数）。复用账号/钱包版本唯一索引进行有界流水读取，禁止前端选择其他账号，不增加隐式初始化、发奖或自动补发。

2026-12-05 本地验收：11 项 H2 持久化契约、15 项真实 MySQL 8.4.13 专项全部通过；common/growth-service 普通回归共 165 项及 Maven verify 通过。真实迁移保留旧奖励，003 的首次日期与数据库北京时间一致且重复执行被拒绝。专项涵盖两个独立上下文的 100 次条件扣减竞争、重复日期竞争、行锁回滚等待和旧 RR 快照下的请求当前读；临时资源已清理，没有连接生产库。

## 商城 S1：数据结构与 DAO

用户于 2026-12-07 确认分两步开发；本次仅完成 [商城规格](../../../../../../../spec/SPEC-badge-shop.md) 的 S1。004 先添加 valid_coin_business_delta 再移除 valid_coin_reward，ACHIEVEMENT 仍只允许 +1/+2，POOL_CLAIM 仍只允许 +1，新增 SHOP_PURCHASE 仅允许 -1～-1000000。原 WalletService.post 仍拒绝商城来源，不存在公开通用扣款入口。

- BadgeDefinitionDao：目录及单品读取、事务内锁定商品、只补缺插入、按配置/库存版本将库存 1 扣至 0。售出不重置；配置 version 与库存 stock_version 分开。
- BadgeOrderDao：按本人请求/订单读取，锁定请求当前读及首次终态插入；账号和请求 ID 唯一，同键不能覆盖历史。失败不伪造流水、余额或版本；数据库不保存 UNKNOWN。
- UserBadgeDao：全局单品所有权及本人有界列表，只有精确匹配本人成功订单才能插入。badge_code 主键保证每种徽章全服最多一个所有者。
- BadgeDisplayDao：展示设置普通/锁定读、显式补缺、按预期版本设置或清空；复合外键要求本人所有权，取消后保留行与递增版本。
- WalletDao.tryDebit：按账号、版本、合法正金额和足额余额条件更新，拒绝负余额和版本溢出；SQL 返回 1 只证明该行更新成功，未来必须与流水、订单、库存和所有权在同一事务提交。

这些 DAO 不创建事务、不处理网络鉴权或业务限流。跨表完整关系还要由 S2 Service 校验和同库事务保证，外键不证明流水来源/金额等所有业务关系。四类普通读取无写入，不自动初始化；MyBatis 使用现有 MapperScan 和 mapper-locations。

本机 H2 契约运行 BadgeShopDaoTest。真实 MySQL 使用相同隔离运行器，执行实际 001、002、004 和 005，不接生产：

```powershell
$env:GROWTH_MYSQL_IT_SUITE='badge-shop'
node cloud/tests/growth-wallet-mysql.mjs
```

S2 再增加购买事务、限流、公共 DTO 和五个 HTTP 接口。应用仍保持 spring.sql.init.mode=never；本次没有创建服务器上的表或上架线上商品。

2026-12-07 S1 验收：13 项 H2 契约与 19 项真实 MySQL 8.4.13 专项通过；实际 004 保留旧钱包与奖励，005 使用 UTF-8 读取并验证三枚中文商品及重复执行保留已售配置。MySQL 用两个独立上下文完成库存、条件扣款、同请求各 100 次竞争，另验证行锁回滚等待、RR 当前读、所有权与展示约束及事务回滚。common/growth-service 共 252 项普通回归和 Maven verify 通过；XML 排版后 42 项相关测试与打包通过。测试容器及卷已清理，Docker 恢复停止。

后续 S2 已使用这些 DAO 接入五个接口，不新增 DDL。购买独立 RC 事务按钱包→请求→商品→流水/所有权顺序处理，设置展示按钱包→展示记录顺序处理；两者拒绝继承 RR 或只读写事务。购买在事务内核对钱包最新流水、商品版本/唯一库存、历史订单摘要与本人扣款、成功所有权，并把所有变更原子提交；WalletService.post 奖励白名单不变。GET 使用短只读 RR 普通查询，不锁行/初始化或调用 Redis。实际部署仍先备份、审核并执行适用脚本，不要根据代码完成情况盲目运行 001 或重置 003。

完整业务 MySQL 专项选择 GROWTH_MYSQL_IT_SUITE=badge-purchase，数据层专项 badge-shop 仍保留，默认 wallet 不变。完整专项通过实际数据库时钟和 UTC JDBC 会话验证；四组百次竞争验证最后一枚、同请求重放、同钱包不同商品、同版本展示更新，并核对资金与所有权守恒。库存/资金测试运行在临时库，不代表前端或生产已发布。

S2 验收：15 项 H2 完整业务与 12 项 HTTP 测试通过；共 279 项普通回归、Maven verify 通过。真实 MySQL 完整业务共 20 项、Redis 双客户端共 6 项通过。测试环境已清理；本轮没有新增 DDL 或执行生产脚本。
