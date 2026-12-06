# 成长服务手动数据库脚本

这些脚本不在应用启动时运行。`spring.sql.init.mode=never` 保持不变，未引入 Flyway。先备份并审核目标库，生产迁移仍需单独发布；本轮仅在临时库验收。

| 文件                    | 用途                                                                    | 使用条件                                                                             |
| ----------------------- | ----------------------------------------------------------------------- | ------------------------------------------------------------------------------------ |
| 000_create_database.sql | 创建 miji_growth                                                        | 仅全新环境；已有库不要执行，不包含密码或用户配置                                     |
| 001_growth_base.sql     | 成就定义/解锁、钱包和流水四张基础表                                     | 仅空库，普通 CREATE 遇到已有表会失败，不能用于更新旧库                               |
| 002_coin_pool.sql       | 增加发行池、日期凭据、领取终态；放开受限 POOL_CLAIM +1 与流水所有权外键 | 已有基础表的增量，不重置余额、版本或历史；要求旧约束名 valid_coin_achievement_reward |
| 003_initialize_pool.sql | 显式保存首次启用当天的北京时间日期，创建零库存池                        | 仅首次启用；重复执行必须失败，不预先发行当天币                                       |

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
