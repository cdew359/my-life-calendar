# 规格：可配置成就 — V1

模块 ID：achievements。状态：用户已于 2026-12-01 确认，包括两张表的数据模型、永久解锁及不追回已发奖励；已完成服务骨架、实体、隔离测试表约束、配置读取与补缺、共享凭据、日历/日记内部进度接口、成长端 Feign、用户成就快照 DAO、配置锁定复核及单项解锁发奖事务。A8.4 已通过 MySQL 8.4.13 两独立应用上下文的成就并发与回滚验收；A8.5 已实现事务外刷新编排及部分完成/待确认结果，A9.1/A9.2 接入公共登录鉴权和只读列表，A9.3 接入公共刷新及 Redis 冷却；前端页面与生产部署尚未完成。

依据：[已确认的成长能力边界与产品规则](capability-map.md)。本规格把已确认规则落实为数据模型和可验证行为，按已确认计划实施，不直接创建线上表。奖励依赖 baibai-coin 已确认并实现的钱包、流水和幂等入账契约；A8.3/A8.4 已实现并验收单项同库发奖，A8.5 已接刷新编排；公共查询、显式刷新、鉴权与频率限制已实现，后续再接页面和发布材料。

## 目标与范围

A9.3 本地验收（2026-12-05）：成就 HTTP 测试由 10 项扩展至 20 项；首次四枚、重复零枚、账号隔离、严格请求、限流和依赖失败、真实第二项写入失败后的部分提交及恢复均通过。common/growth-service 共 154 项普通回归与 Maven verify 通过。独立运行器在 Redis 7.4.12 上的 4 项 IT 通过，两独立连接工厂的 32 个同时请求只获得一次同账号刷新资格；验证账号大小写隔离、冷却不续期、过期恢复和异常键拒绝。普通 HTTP 测试替换 Redis 及远程提供方边界，DAO、业务和 JDBC 事务真实；Redis IT 实际执行生产 Lua。未改动底层 MySQL 发奖 SQL 或隔离策略，MySQL 单项并发验收沿用 A8.4；无生产部署或前端联调。

- 使用数据库配置成就名称、说明、规则类型、门槛、等级和启用状态。同一规则类型下新增成就不需要新增 Java 判断分支、接口或重启服务。
- 后端根据当前账号已经保存的可信数据核对进度，达标后永久解锁；同一账号同一成就只解锁并发奖一次。
- 小成就奖励 1 枚白白币，大成就奖励 2 枚；额外发行，不扣每日抢币池。奖励与成就解锁在 growth-service 的同一个 MySQL 事务内完成。
- 第一版初始成就：first_plan（初次行动，完成计划数 1，SMALL）、ten_plans（行动达人，完成计划数 10，LARGE）、first_diary（初次落笔，有效日记数 1，SMALL）。初始化只能补缺，不能覆盖 DBX 已修改的配置或重新发奖。

## 技术、结构与代码风格

- 沿用仓库 Java 17、Spring Boot、Spring Cloud、Nacos、OpenFeign、MyBatis、MySQL 8.4；不新增 JVM 或中间件来单独承载成就，它位于计划中的 cloud/growth-service。
- 后端目录：cloud/growth-service/src/main/java/cn/imlaomi/cloud/growth 下的 controller、service、dao、dto、entity、util；Mapper、schema 位于 src/main/resources，测试位于 src/test。前端由 growth-ui 消费强类型 DTO。
- 所有接口和业务方法保留简要功能注释；DTO、实体和枚举使用明确业务类型，避免 Object/Map 作为业务传输模型。数据库边界使用 MyBatis，Controller 不执行 SQL 或计算奖励。
- 规则类型使用受支持的枚举，不执行数据库提供的 SQL、SpEL 或任意脚本。示意实体风格如下，最终文件在实现阶段创建：

```java
/** 一条成就配置；奖励由等级按业务规则确定。 */
public record AchievementDefinitionEntity(
  String code,
  String name,
  AchievementMetric metricType,
  long targetValue,
  AchievementLevel level,
  boolean enabled,
  long version
) {}
```

## 表一：growth_achievement_definition（成就定义）

建议位于新业务 schema miji_growth，供运维通过 DBX 配置。文本采用 utf8mb4，业务编码采用区分大小写的 ASCII 字符集/排序规则；时间沿用仓库的毫秒时间戳约定。

| 字段         | 建议类型     | 含义与约束                                              |
| ------------ | ------------ | ------------------------------------------------------- |
| code         | VARCHAR(48)  | 主键，稳定业务编码，例如 first_plan；创建后不修改或复用 |
| name         | VARCHAR(40)  | 非空显示名称                                            |
| description  | VARCHAR(200) | 展示说明                                                |
| metric_type  | VARCHAR(32)  | 仅 PLAN_COMPLETED_COUNT 或 DIARY_ENTRY_COUNT            |
| target_value | BIGINT       | 达标数量，正整数，V1 上限 1,000,000,000                 |
| level        | VARCHAR(5)   | 仅 SMALL 或 LARGE；分别奖励 1、2 枚                     |
| enabled      | BOOLEAN      | 是否允许后续解锁；关闭不删除既有用户记录                |
| version      | BIGINT       | 正整数配置版本，修改配置时递增                          |
| created_at   | BIGINT       | 创建时间                                                |
| updated_at   | BIGINT       | 最后修改时间                                            |

SQL CHECK 约束覆盖规则、等级、门槛和版本范围；业务层同时校验。数据库权限与外键约束不允许随意改变已经被用户解锁记录引用的 code。新成就用新 code，停用成就用 enabled=false。

不重复存储可随意修改的 reward_coins 配置：用户已经确认 SMALL=1、LARGE=2，后端根据 level 决定金额。更改此对应关系属于后续版本规则调整。

DBX 新增“完成 100 个计划”时填写一个新 code、PLAN_COMPLETED_COUNT、100、LARGE 和启用状态。下一次刷新按历史有效数据核对，不要求重新部署，也不要求后台推送立即更新当前页面。

## 表二：growth_user_achievement（用户成就）

这张表记录已经完成的解锁和奖励，不保存客户端可以自行更改的进度；没有记录表示尚未解锁。

| 字段                  | 建议类型    | 含义与约束                                  |
| --------------------- | ----------- | ------------------------------------------- |
| account_id            | VARCHAR(48) | 服务端鉴权取得的账号 ID                     |
| achievement_code      | VARCHAR(48) | 外键关联定义表 code                         |
| definition_version    | BIGINT      | 解锁时的配置版本快照                        |
| name_snapshot         | VARCHAR(40) | 解锁时的成就名称快照                        |
| metric_type_snapshot  | VARCHAR(32) | 解锁时的规则类型                            |
| target_value_snapshot | BIGINT      | 解锁时的门槛                                |
| metric_value_snapshot | BIGINT      | 本次可信统计的实际数量                      |
| level_snapshot        | VARCHAR(5)  | 解锁时等级                                  |
| reward_coins          | BIGINT      | 实际发放枚数快照，只能与等级对应为 1 或 2   |
| reward_reference      | VARCHAR(80) | 稳定奖励来源键，例如 achievement:first_plan |
| unlocked_at           | BIGINT      | 成功解锁时间                                |

联合主键：PRIMARY KEY(account_id, achievement_code)。这意味着 A 和 B 可以各自解锁 first_plan，但 A 不能为同一成就插入第二条解锁记录。

持久化小步 A8.1：UserAchievementDao.insert 使用普通 INSERT 写入十一字段快照，重复键和约束失败直接抛出，不忽略、不覆盖；findForUpdate 按账号和编码进行参数绑定的 FOR UPDATE 查询，缺失返回 null，不关联当前启用定义来过滤历史。查询禁用二级缓存并刷新本地缓存，须加入调用方事务，后续发奖流程先锁钱包。DAO 不自行判断门槛、创建事务或发币，也不提供修改、删除历史的方法；定义加锁与版本复核由后续小步补齐。

钱包流水另以“账号 + 来源类型 ACHIEVEMENT + 成就编码”唯一约束作为入账防重；仅靠本表唯一约束、Redis 标记或前端按钮禁用都不能单独保证奖励正确。钱包和流水属于 baibai-coin，本规格不另造第二套余额表。

配置或有效业务数据后续变化不修改已发奖励：调整门槛/等级不重复发奖；撤销完成、删除日记或停用成就不撤回已解锁成就及白白币。历史快照保留原门槛、等级和发放数额。关闭的成就对未解锁用户隐藏，已解锁用户仍能查看自己原有记录。

## 可信统计与接口契约

- PLAN_COMPLETED_COUNT：统计当前账号自己创建、未删除且 done=true 的不同计划 ID；不包含收到的分享副本、已删除记录或同一计划反复勾选产生的“次数”。历史有效计划计入。
- DIARY_ENTRY_COUNT：统计当前账号未删除、正文去除首尾空白后非空的云端日记，按其已有日期主键计数。历史有效日记计入；本机草稿和 DayNote 普通每日记录不计入。
- growth-service 使用 Feign 调用既有服务提供的 POST /internal/growth/calendar-progress、POST /internal/growth/diary-progress。账号必须绑定可信内部凭据；请求体不接受任意脚本或 SQL，响应只返回必要的数量和统计时间，不返回日记正文或其他用户信息。
- GET /api/growth/achievements：读取配置、当前可信进度和当前账号解锁记录，不发放奖励。
- A9.2 查询响应为 AchievementListResponse：progress 保留两个当前计数及各自观测时间；definitions 是当前启用规则，含 code、name、description、metricType、targetValue、level、由等级推导的 rewardCoins 及 version；unlocked 是当前账号全部历史快照，含 code、definitionVersion、name、metricType、targetValue、metricValue、level、rewardCoins、unlockedAt，不受停用过滤。两个列表分别按 code 排序且不暴露 accountId、内部 rewardReference 或数据库创建时间；页面按 code 关联，已解锁展示以历史快照为准，不能用当前规则改写旧奖励。达到门槛但 unlocked 中无该编码仅表示可供显式刷新评估，不代表奖励已经到账。
- 查询账号仅取 ApiSecurity.ACCOUNT 请求属性；客户端 query/Header 不能覆盖账号、进度或奖励。AchievementQueryService.list 使用 NEVER，先取两个可信统计，再调用独立 AchievementReadService 的只读 REPEATABLE_READ 事务，在同一本地一致性快照中读规则和本人历史。网络统计及本地快照不构成跨服务全局快照；查询不锁钱包、不开写事务、不初始化钱包、不调用发奖，响应 Cache-Control: no-store。任一统计、配置或存储故障返回明确 503，不返回伪造零值、半份列表或缓存的旧响应；无效登录为 401。
- POST /api/growth/achievements/refresh：重新核对达标情况并解锁发奖。请求不接受用户指定 accountId、完成数量、等级或奖励金额；账号由既有登录鉴权取得。客户端进入成就页或点击刷新时可调用，刷新接口需限制频率。
- A9.3 刷新协议：Content-Type 为 application/json，正文必须是 1KB 内的空 JSON 对象 `{}`；未知字段、数组、null、多段 JSON 等返回 400，超过该上限返回 413，媒体类型错误返回 415。登录先于业务校验，账号只取登录请求属性；query/Header 中的账号或奖励不参与计算。格式错误不消耗冷却，不接受客户端指定评估数量、等级或金额。
- 频率限制使用固定键 miji:growth:achievement-refresh:<account>，Redis Lua 原子 SET NX PX 5000 + PTTL，所有实例共享同一 Redis。五秒内同账号只有一次开始刷新；被拒绝请求不续期，429 响应含向上取整的 Retry-After 秒数及 no-store。网络或业务失败不提前删除冷却，Redis 故障、无效返回或无 TTL 异常键明确返回 503；不降级放行，不自动重发。不持有数据库事务访问 Redis。Redis 重启可能丢失短期冷却，不影响 MySQL 永久发奖防重，冷却也不等于全过程互斥锁。
- 公共 AchievementRefreshResponse 显式包含 progress、evaluated、pendingCodes、awardedCoins（十进制字符串）、complete。evaluated 含 achievementCode、status（NOT_REACHED、ALREADY_UNLOCKED、UNLOCKED）和展示快照 achievement；未达标快照为 null，快照不含 accountId 或内部 rewardReference，rewardCoins 也使用十进制字符串。奖励合计只表示本次确认新增数，不是余额，不包含待确认项可能已经提交的金额。
- 完整或部分评估均返回 200 和 Cache-Control: no-store；部分结果 complete=false，客户端必须保留并提示 pendingCodes，不能把 200 直接解释成全部成功。冷却后可以显式重试，重新读取配置及可信进度并复用已提交记录。配置或统计在评估前失败返回 503，不发奖；限流 429 不查询进度或发奖。请求本身不设永久请求 ID，防重按账号和稳定成就来源保证，不能改用新来源重发未知结果。
- 前端不根据本机上传快照直接领奖；统计依赖超时/失败时返回明确的暂不可用状态，不用零值冒充进度，不基于不完整统计发奖。
- 先完成有限超时的服务间读取，再开始解锁事务，不在持有数据库锁时等待远程统计。入账时检查定义仍启用且版本未变；版本变化时终止该次评估并重新核对，不能按旧门槛给新配置发奖。
- A8.2 的 AchievementDefinitionService.lockForAward(code, expectedVersion) 使用 MANDATORY 加入已有可写事务，调用方须先锁钱包。DAO 按编码 FOR UPDATE 读取当前行（包含停用项），禁用缓存；编码或版本参数非法为 400，配置缺失、停用或版本不符为 409“成就配置已变化，请重新核对进度”，版本一致后仍执行既有严格配置校验。方法只返回锁定后的当前配置，不创建解锁记录或入账；定义锁随外层事务结束释放。DBX 编辑配置仍须递增 version。本复核用于新的解锁，已有解锁应复用历史结果，不因当前配置停用或修改而追回奖励。
- 解锁、用户成就快照、钱包增加和奖励流水在同一 MySQL 事务内提交；任何一步失败全部回滚。并发冲突必须返回/复查已有成功结果，不能捕获唯一键异常后继续使用已回滚事务入账。超时先核对持久化结果，不能猜测失败后重复发奖。
- 每个成就单独保持解锁与奖励的原子性；一次刷新可能解锁多项。已有成功项重试时返回既有记录，未完成项可再次评估，响应明确是否仍有未完成评估。
- A8.5 的 AchievementRefreshService.refresh(account) 是内部编排入口，使用 NEVER 拒绝外层数据库事务。先校验账号格式并通过只读 Service 获取/严格校验启用定义，再从 GrowthProgressService 获取该账号本次完整进度；任一统计失败不发奖，配置获取或校验失败明确 503。随后按稳定编码顺序逐项调用独立 AchievementUnlockService 代理，每项 RC 事务提交后才计入已确认结果，不在数据库事务内调用远程提供方。
- 内部 AchievementRefreshResult 包含本次 progress、evaluated（编码及单项结果）、pendingCodes 和 awardedCoins；complete() 根据 pendingCodes 是否为空计算。奖励数只累计本次已确认的新解锁，不表示钱包余额或待确认项的实际提交结果。首项预期业务冲突、存储/事务失败或配置异常后立即停止，将该项及后续未处理编码列为待确认，不自动重试，不把未知提交状态改成未达标。后续刷新重新读取配置和可信进度；已提交的稳定来源返回历史，未提交项才可新发奖。此前已成功项不回滚，已停用成就仍保留历史记录供后续只读 API 展示。
- A8.3 的 AchievementUnlockService.unlock(account, code, expectedVersion, progress) 是可信内部业务入口，以 REQUIRED 新建或加入可写事务；同一事务使用钱包、成就和流水 DAO。调用方先完成身份验证及与账号绑定的本次远程统计，再调用本地 Service，不能直接把客户端数量作为 progress 传入；这里仅检查格式、非负数量和完整时间字段，提供方时效仍由 GrowthProgressService 校验。后续批量刷新须在事务外逐项调用此独立 Bean，不能在一个大事务里等待 Feign。
- 单项流程先锁钱包，再按账号与编码当前读解锁记录。已解锁时保留旧快照，核对原奖励流水和钱包的历史结果；新解锁才锁定复核配置，检查无孤立奖励，再按固定 metricType 判断达标。SMALL=1、LARGE=2；钱包入账后以同一奖励时间写入解锁快照，任一步失败全部回滚。没有解锁但已有来源流水、有解锁却缺少流水或奖励金额不符时返回 503，不自动修复、补发或覆盖历史。
- AchievementUnlockResult 是内部强类型结果：NOT_REACHED 不含快照且不新增奖励，ALREADY_UNLOCKED 返回历史快照且不新增奖励，UNLOCKED 表示本次新解锁；若加入外层事务，仍须等最终提交。未达标的显式写调用允许补建零钱包，不写成就或流水；公共 GET 的只读边界保持不变。
- A8.4 根据实测收紧隔离契约：unlock 使用 REQUIRED + READ_COMMITTED，钱包行锁、配置锁和来源/解锁唯一约束仍保留。入口核对同一 DataSource 上实际绑定的 JDBC 连接必须处于非自动提交的 RC 事务；显式 RR、连接池默认 RR 或只读外层均在写钱包前拒绝，不临时修改已开始事务的隔离级别，不用 REQUIRES_NEW 破坏外层回滚。MySQL 首轮不同账号/规则并发在插入流水时出现死锁，结合 SQL 与隔离规则判断与 RR 的空记录间隙锁竞争有关，改为 RC 后原用例复验通过。[MySQL RC 锁规则](https://dev.mysql.com/doc/refman/8.4/en/innodb-transaction-isolation-levels.html)说明 RC 的锁定查询通常不锁插入间隙（外键和重复键检查仍有例外）；[Spring REQUIRED 规则](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html)说明加入已有事务时不会自动覆盖其隔离级别。此变更只限定成就入口，不改变钱包提供方已验收的 RR 契约。
- 该草案落实原 15 个接口中的成就接口和两条内部统计接口，不新增对外配置 CRUD；DBX 管理操作属于运维入口。

## 可信进度协议细化（A5.1）

共享类型放在 common 的 GrowthProgressDtos 中，供提供方和调用方使用；本小步只定义协议与 DTO，不代表接口已经开放。

| 提供方服务       | POST 路径                          | 签名 audience            | 响应字段                       |
| ---------------- | ---------------------------------- | ------------------------ | ------------------------------ |
| calendar-service | /internal/growth/calendar-progress | growth-calendar-progress | completedPlanCount、observedAt |
| diary-service    | /internal/growth/diary-progress    | growth-diary-progress    | diaryEntryCount、observedAt    |

- 请求：Content-Type 为 application/json，正文为序列化后的空 Request，通常为 `{}`；不接收 accountId、数量、奖励或筛选条件，未知字段、非对象及多余 JSON 内容应拒绝。Feign 签名和发送使用同一份原始字符串，不能签名后重新排版正文。
- 身份：使用 X-Growth-Bridge-Token，凭据绑定 account、上述固定 audience、原始正文 SHA-256 摘要与过期时间；采用 HMAC-SHA256 和专属 GROWTH_BRIDGE_SECRET（至少 32 字符且不能纯空白），不复用登录或 AI 桥接密钥。工具签发 30 秒有效凭据，验证拒绝过期及剩余有效期超过 60 秒的凭据。A5.2 已实现独立 GrowthBridgeTokens；A5.3/A5.4/A5.5 分别在日历、日记、成长服务通过 Spring Bean 可选注入同一成长专属密钥，工具自身不读取环境变量。缺失配置不阻止旧功能启动，内部入口或成长远程查询明确返回 503；A9.1 已在成长公共入口接入登录鉴权和账号存在性检查，不能用签发前的账号格式校验代替。
- 调用方仅从已验证的当前登录身份取得账号；提供方必须先验签，再按验证后的账号读取本服务权威数据，不用请求体或任意 Header 的账号覆盖它。公共入口不放行 /internal/，服务间凭据不发送给网页或客户端。公共登录过滤器只保护 /api/，不能代替内部接口自身鉴权。
- 日历口径：读取当前账号云端日历快照，只统计本人、未删除、done=true 的不同计划 ID；收到的共享副本有非空白 sharedBy，必须排除。DayNote、打卡及时间线步骤不直接当作已完成计划；自己创建并分享给别人的原计划仍可计入。账号没有已保存快照时可返回 0，读取或解析失败不得返回 0。统计专用解码器要求已有快照为对象且 plans 为数组，计划 id 为非空文本、done 为布尔值，deletedAt 缺失/空或有限数值，sharedBy 缺失/空或文本；不丢弃错误行、不补随机 ID。缺少 plans 的旧快照会明确报错，不通过修改既有同步清洗行为来掩盖错误。
- 日记口径：MySQL 日记表按账号、未删除、revision>0 及去除首尾空白后正文非空统计，按既有账号与日期主键计数。不能使用 ES 计数代替权威库，不计本机草稿、空白占位行及普通每日记录。正文判断与现有保存接口的 Java trim() 一致，即存在 U+0000～U+0020 范围外字符；不擅自改成更宽的 Unicode 空白定义。通过参数绑定向 REGEXP_LIKE 传入固定表达式 `[^\x{0}-\x{20}]`，避免 SQL 字符串反斜杠转义差异，不接受客户端传递正则，查询只返回篇数而不载入正文。[MySQL 8.4 正则说明](https://dev.mysql.com/doc/refman/8.4/en/regexp.html)与[ICU 转义语法](https://unicode-org.github.io/icu/userguide/strings/regexp.html)支持该方言设计；H2 测试不代表已完成真实 MySQL 验收。
- 响应：数量为非负 Long，observedAt 为提供方完成本次读取后产生的正数 Unix 毫秒时间戳；两字段都必填，DTO 使用可空包装类型来发现缺失，并在构造时拒绝缺失、负数量或无效时间。0 是成功统计的合法结果，不是依赖失败的兜底值；不传计划或日记正文、金额、其他用户资料。
- 响应只表示各自服务本次读取的快照，不承诺两服务在同一全局事务时刻。成长端对每次调用校验观测时间在请求发起至收到响应的窗口内，前后各允许 5 秒时钟偏差；缺失、不合法、过旧或超前时间拒绝。不缓存进度，两个接口全部成功才返回 AchievementProgress，分别保留观测时间；不使用缺失统计发奖。成就解锁永久有效，后续撤销或删除不追回已经提交的奖励。
- 错误：提供方签名缺失、伪造、过期、用途或正文不匹配为 403；通过身份验证后的非法正文为 400；密钥未配置、数据库读取或已保存数据解析失败为 503。成长端统一把依赖错误、超时和解析失败转换为稳定 503，不返回半份结果或补零。局部 Feign 配置使用 2 秒连接、3 秒读取超时（不是整体调用严格 3 秒截止时间），禁止重试、重定向和 Feign 凭据日志；成功响应最多读取 8KB，仅接受两个强类型 DTO，拒绝未知字段、字符串或小数数量和多段 JSON，不读取或传播错误响应正文。GrowthProgressService 使用 Propagation.NEVER，禁止在已有数据库事务中调用远程统计。
- 发现：两个客户端固定使用 calendar-service、diary-service 及上表路径；不从用户输入构造 URL。成长服务仅接入 Nacos 发现，GROWTH_DISCOVERY_ENABLED 默认 false，后续联调时显式配置 Nacos 地址、命名空间、CALENDAR 分组与私有凭据后再启用。当前本机验证通过测试专用 SimpleDiscoveryClient 将相同服务名解析为临时回环地址，不代表真实 Nacos 注册发现已验收；本阶段没有增加 Nacos 配置中心导入或生产部署配置。
- 这两条接口只读，可在有效期内重复查询；短期签名不代表一次性消费或防重放账本。奖励防重仍由后续成就、钱包和流水的数据库事务约束完成。

## 命令与验证环境

以下命令用于相应范围的验证。growth-service 已创建，Maven verify 使用隔离 H2 测试配置；正常启动应用则需提供 GROWTH_MYSQL_URL、GROWTH_MYSQL_USER、GROWTH_MYSQL_PASSWORD，连接已经准备好表结构的数据库，生产自动建表默认关闭。下方前端命令在实际修改前端时执行，不因后端通过就声称已完成前端验收：

```powershell
$env:JAVA_HOME = 'E:\jdk17'
& 'E:\maven\apache-maven-3.9.11-bin\apache-maven-3.9.11\bin\mvn.cmd' -o '-Dmaven.repo.local=E:\my_life\.m2\repository' -f cloud/pom.xml -pl growth-service -am verify
& 'E:\nodejs\node.exe' 'E:\nodejs\node_modules\npm\bin\npm-cli.js' run build
& 'E:\nodejs\node.exe' 'E:\nodejs\node_modules\npm\bin\npm-cli.js' test
& 'E:\nodejs\node.exe' 'E:\nodejs\node_modules\npm\bin\npm-cli.js' run format:check
& 'E:\nodejs\node.exe' 'E:\nodejs\node_modules\npm\bin\npm-cli.js' run comments:check
& 'E:\nodejs\node.exe' 'E:\nodejs\node_modules\npm\bin\npm-cli.js' run public:check
```

Java 测试沿用 JUnit、Spring Boot 测试与真实 Mapper。H2 可用于简单映射测试；唯一键竞争、事务回滚及并发入账必须在隔离的 MySQL 8.4 环境验证。多实例测试使用两套服务进程连接同一测试库，不在真实用户上造数据或压测。部署、容量和双端整体验收由成长体系相应模块规格承接，不因本表设计通过就直接上线。

## 验收条件

1. 初始 10 个有效本人完成计划、1 篇有效日记，首次完整刷新解锁三项、合计奖励 4 枚，第二次奖励 0 枚。其他用户独立评估。
2. 同一成就 100 个并发刷新、两个服务实例竞争，最终只有一条解锁记录和一条该来源奖励流水；余额只增加规定金额。
3. 在新增解锁、写流水或更新余额阶段模拟失败，不能出现有解锁无奖励或有奖励无解锁的部分提交。提交成功但响应丢失后重试不重复发奖。
4. 新增 PLAN_COMPLETED_COUNT、门槛 100 的配置后，下次刷新即可评估；不新增 Controller、规则 Java 分支或重新部署。未知规则、非法等级、非正门槛或过大门槛被拒绝。
5. 调低已解锁成就门槛、更换等级、反复刷新或重启不会再次奖励；历史奖励快照不变。新 code 是独立新成就。
6. 停用定义阻止新解锁，但不删已获记录或历史奖励；有用户记录的定义不能直接删除或改 code。
7. 分享副本、重复勾选、草稿、DayNote、已删除数据不会抬高进度；统计失败不发奖；前端提交账号或奖励数额不能改变归属及金额。
8. 实际入账前配置被修改或停用时，旧评估不能继续发奖，必须重新核对。

## 边界与后续

- 始终：账号隔离、可信统计、受约束配置、奖励幂等、事务一致性、历史快照保留、方法功能注释和必要测试。
- 进入执行前确认：本规格及提供方钱包契约；上线需准备实际可评审的迁移、备份、资源验证和回退结果。确认整体功能不等于授权直接手工改真实余额或删除旧库。
- 禁止：动态执行配置里的 SQL/脚本、信任客户端达标数量、通过更改已有 code 重复领币、把 Redis 当永久领奖账本、用本地锁代替数据库一致性。
- 后续版本：连续打卡、新统计类型、周期性重复成就、可视化配置后台、配置批量导入、成就取消或奖励追回。第一版只提供两种固定统计能力及上述三个初始定义，允许同类规则通过 DBX 扩展。
- 用户已随数据模型确认永久解锁、配置快照和修改时的奖励处理；当前实现范围见下方进度，尚未创建生产迁移或线上表。

## 实现进度

2026-12-05，A8.5 新增 AchievementRefreshService、内部结果 DTO 和 10 项真实 Spring/MyBatis/H2 集成测试，未实现阶段 10 项失败，完成后全部通过；common 20 项与 growth-service 104 项共 124 项及 Maven verify 通过，格式、方法注释、公开内容和 diff 检查通过。测试仅将两提供方替换为验签并检查无数据库事务的合成实现，生产进度、解锁、钱包、Mapper 和 JDBC 事务保持真实；覆盖首次四枚、重试零枚、账号切换/未达标、统计与配置失败、外层事务拒绝、真实解锁约束失败后部分提交、配置版本变化和恢复。回执故障包装在真实 JDBC commit 成功后抛一次异常：本次待确认但数据库已入一枚，下次仅补发另外三枚，未模拟 DAO 或伪造成功。此轮没有重跑未变更的 MySQL SQL/锁逻辑，MySQL 单项验收沿用 A8.4；尚无公共 API、前端联调或生产改动。

2026-12-05，A8.4 在本机独立临时 MySQL 8.4.13 中扩展 WalletMySqlIT 与测试 schema，沿用 node cloud/tests/growth-wallet-mysql.mjs 执行，17 项专项全部通过（原钱包 8 项、成就 9 项）。同成就 100 个工作线程同时发起请求，两个上下文各自最多 2 连接，最终 1 次新解锁与 99 次历史返回；同账号三种成就共四枚，不同账号和规则交错全部成功。另验证 RC 可见性、显式/默认 RR 外层拒绝、配置版本和编辑等待、持锁事务回滚后等待者继续，以及余额、流水、解锁三个真实 CHECK 失败点的整体回滚和原键重试。查询直接核对流水版本与累计余额，并双向关联成就和奖励验证无孤立记录。没有隐藏自动重试、远程进度调用、生产表或服务器变更；本次是两套应用上下文而非两台主机或容量测试，测试容器及匿名卷已清理。

2026-12-01，用户确认实施计划并授权先完成最小服务骨架。已新增 growth-service Maven 子模块、GrowthApplication 和本机 application.yml，离线构建与可执行 JAR 实际启动检查通过，测试进程已关闭。该阶段只有 Spring Boot WebMVC 与 Actuator 依赖，暂未接入 common 鉴权、MyBatis、Nacos、Redis 或数据库；不存在任何成长业务接口。此结果只证明骨架可构建运行，不代表成就规则、奖励事务或并发验收已完成，历史评审记录中的“仅完成规格确认”为该评审时点的状态。

同日，用户要求将新文件加入 Git 并继续下一步。已补充 AchievementDefinitionEntity 的十个配置字段，以及 AchievementMetric、AchievementLevel 枚举；离线 Maven verify 与格式、方法注释、公开内容检查通过。此阶段仅定义数据结构，业务校验、数据库约束和枚举映射尚待后续步骤验证，没有实现查询或发奖。

随后按用户要求继续 A3，补充十一字段的 UserAchievementEntity，以及仅位于 src/test/resources 的 H2 约束 schema。6 项 JDBC 测试验证联合主键、账号区分、规则及奖励检查、外键保护、大小写和配置变更后的历史快照保留；Maven verify 与格式、注释、公开内容检查通过。测试数据库在连接关闭后销毁，未连接线上数据库。H2/JUnit 仅在测试范围使用，此结果不代表正式 MySQL 迁移、MyBatis 映射或事务发奖并发验收通过。

A4 已接入 MyBatis Starter、MySQL 驱动及最多 2 个连接的小连接池，新增 AchievementDefinitionDao/XML、Service 和 ApplicationRunner 补缺入口。查询直接读库并校验配置，默认定义冲突时保持原值；三项补缺在同一 Spring 事务中执行。真实 Spring Boot/MyBatis/H2 集成验证 record/枚举映射、重复补缺不覆盖、停用与新增配置即时生效、非法名称拒绝和失败整批回滚，新增 6 项测试，连同 A3 共 12 项全部通过，离线 Maven verify、格式、注释及公开内容检查通过。未连接真实服务器，尚未验证正式 MySQL 方言或多实例竞争，也没有对外成就接口和奖励入账。

A5.1 已新增 common/GrowthProgressDtos，定义空 Request、CalendarProgressResponse 和 DiaryProgressResponse，约定分离的内部签名用途及账号、数量和错误边界。新增 5 项 DTO 协议测试；common 11 项、growth-service 12 项共 23 项通过，离线 Maven verify、格式、注释及公开内容检查通过。这一步不包含内部签名工具、Controller、统计 SQL 或 Feign，也未配置真实密钥、连接服务器或操作生产数据。

A5.2 已新增 common/GrowthBridgeTokens，提供固定用途的 issue/verify、独立成长密钥约束和可注入 Clock；凭据同时绑定账号、用途、正文摘要及有效期，非法外部凭据为 403、缺失配置为 503。9 项测试使用固定时钟及独立 HMAC 样本验证篡改、到期瞬间、过长有效期、极端时间溢出、非法声明、错误密钥和配置边界；common 20 项与 growth-service 12 项共 32 项测试全部通过，Maven verify、格式、注释及公开内容检查通过。未接入 Controller/Feign 或真实密钥；工具只验证签名及账号格式，不查询账号是否存在，不执行统计或发奖。

2026-12-02，A5.3 已新增日历 POST /internal/growth/calendar-progress：Controller 先验签再严格解析空请求，签名账号传入只读 CalendarProgressService，复用 CalendarStateDao 按账号读取 JSON；CalendarProgressJson 仅提取最小强类型状态，过滤本人有效完成项并按 ID 去重，不经过会修复 ID 或丢弃异常行的同步清洗。Spring Bean 从可选 GROWTH_BRIDGE_SECRET 创建验签工具；未配置时普通日历仍可启动，内部入口返回 503。7 项完整 HTTP/MyBatis/H2 测试及 1 项缺密钥兼容测试通过；common 20 项、calendar-service 25 项、growth-service 12 项共 57 项测试、Maven verify、格式、注释及公开内容检查通过。使用隔离虚构数据，未连接真实服务器、配置真实密钥、发布路由或改动原数据库表，也未接入日记统计、Feign、成就解锁或奖励。

同日 A5.4 已新增日记 POST /internal/growth/diary-progress、DiaryProgressService 与 DiaryGrowthConfig；沿用先验成长凭据、严格解析空请求及签名账号归属的链路。DiaryEntryDao/XML 的 countValid 在数据库内按当前账号、未删除、已保存版本和有效正文计数；响应仅含篇数及观测时间，未使用 ES 或载入正文。6 项完整 HTTP/MyBatis/H2 测试覆盖账号隔离、同日唯一篇数、所有 ASCII trim 控制字符、Unicode 边界、修改/删除/恢复即时读取、签名用途及正文绑定和数据库失败；另有 1 项缺密钥完整启动测试。common 20 项、diary-service 21 项、growth-service 12 项共 53 项及 Maven verify、格式、注释和公开内容检查通过；测试只模拟 ES 与后台索引，DAO 真实执行。尚未连接服务器或生产数据，未改表结构或发布新版本，MySQL 8.4 方言实测和成长端 Feign 仍待后续步骤。

2026-12-04，A5.5 已新增 CalendarProgressClient、DiaryProgressClient、局部 GrowthFeignConfig、GrowthProgressConfig 与 GrowthProgressService，通过固定服务名和路径查询并签发绑定同一原始正文的凭据。响应成功后严格解码、限制 8KB 并核对观测时间，保留两个独立时间；禁止数据库事务内网络调用，任一依赖失败整批 503，不缓存、不补零、不发奖。9 项真实 Feign/Spring LoadBalancer/本机 HTTP 测试验证签名、路径、账号切换与重查、零值、故障、非法/过大响应、旧或未来观测时间、禁止重定向、实际读取超时不重试及事务边界；common 20 项与 growth-service 21 项共 41 项、Maven verify、格式、注释和公开内容检查通过。测试提供方是临时回环 HTTP 服务，服务名通过 SimpleDiscoveryClient 解析，临时端口及线程已关闭。Nacos 默认未启用，未注册线上实例、连接个人服务器或改生产数据；后续先确认钱包/流水提供方契约再实现成就解锁与奖励，公共入口、真实 Nacos/MySQL 联调和容量发布验收尚未完成。
