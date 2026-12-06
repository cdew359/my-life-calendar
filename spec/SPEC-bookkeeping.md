# 规格：咪记独立记账服务 — V1

模块 ID：bookkeeping

状态：已于 2026-11-29 获用户确认并授权上线；V1 以 0.7.0 发布，部署联调、双端验证、备份恢复和 30 分钟容量观察通过。

2026-12-06 的 0.7.3 增量已上线：[家庭/个人收支归属](SPEC-bookkeeping-scope.md)。以下 V1 基础协议增加每笔 `scope=FAMILY|PERSONAL`，新建和编辑必填；历史 NULL 显示待分类，由用户自行 SQL 回填。流水、月度及当日统计新增可选 scope 筛选（UNCLASSIFIED 表示历史 NULL），默认全部。顶部归属筛选同时作用于流水和整月统计；原有收支类型、分类和分页筛选仍仅作用于列表。新增指纹使用包含 scope 的 v2 格式，既有原始指纹保留。

范围依据：用户确认每个用户自己的个人账本，第一版只做收入、支出和统计；全部记账功能放在同一个模块，并作为独立服务运行。模块边界见 [能力地图](capability-map.md)。

## 目标

登录用户可以在网页和 Windows 客户端记录、查看、修改和删除自己的收支，并查看月度收支统计。不同用户完全隔离；网络重试不重复入账，多设备编辑不静默覆盖。

每个用户只提供一个人民币个人账本。不引入资金账户、余额、转账、借贷、报销或完整会计科目体系。

## 技术与部署

- 沿用 Java 17、Spring Boot 4.0.9、MyBatis Starter 4.0.1、MySQL 8.4、React 19、TypeScript 和 Electron。
- 新增 cloud/bookkeeping-service Maven 子模块，父模块管理依赖版本。服务有自己的 BookkeepingApplication、application.yml、schema.sql、可执行 JAR、JVM 和 Docker 容器，可独立构建、启动和发布。
- 收支、分类和统计全部放在 bookkeeping-service 中，使用一份规格和同一组关系表；模块内部按 controller → service → dao 分层。calendar-service 不持有记账实现，也不作为记账流量的中转。
- Nginx 和保留的可选 Gateway 为 `/api/bookkeeping/` 增加明确路由，目标为 bookkeeping-service；内网端口建议 8804，不直接发布到公网。兼容的 `/cloud-api/` 前缀沿用现有重写规则。
- 服务以 bookkeeping-service 向现有 Nacos 注册，使用当前环境的命名空间和 CALENDAR 分组；非私密配置使用 bookkeeping-service.yml。签名密钥、数据库口令和内部凭据仅通过后端私有环境变量注入。
- 复用 common 中的 ApiSecurity 和 Tokens 校验登录签名；通过 OpenFeign 按服务名访问 user-service 的既有账号存在性接口，提供本服务的 AccountResolver。请求体不允许指定归属用户；账号服务失败时返回 503，不把依赖故障当作登录过期。
- 对外新增 `/api/bookkeeping/capabilities` 作为本模块的登录后能力接口，返回 bookkeeping-v1 等能力。现有 `/api/health` 的日历协议保持不变；新入口能区分未登录、尚未部署、服务暂不可用和网络失败。
- 数据使用现有 MySQL 实例中的独立 schema `miji_bookkeeping`，由本服务管理表结构，配置独立数据库账号及最小权限。不新增数据库进程、Redis 实例、ES 索引或其他中间件。
- 正式支持当前 Cloud 部署；历史 Node 兼容入口的一期记账能力暂不扩展。

### 服务依赖与资源边界

```text
网页 / Windows 客户端
          ↓
        Nginx
          ↓ /api/bookkeeping/*
   bookkeeping-service
      ├── Nacos：注册、配置和内部服务寻址
      ├── user-service：校验账号仍存在
      └── 现有 MySQL 实例 / miji_bookkeeping：账本、分类、流水
```

- 新服务沿用现有 Boot Web MVC、MyBatis、Nacos、OpenFeign、LoadBalancer 和 Actuator 组件；不加载 Spring AI、日记 ES 客户端或日历快照合并逻辑。
- 数据库连接池从小配置起步，例如 maximum-pool-size=2，minimum-idle=0；实际参数由集成和压力验证确定。不能只限制 Java 堆而忽略元空间、线程栈和原生内存。
- 新增常驻 JVM 会增加内存占用，独立服务不等于资源更省。当前 2GB 主机是否能稳定容纳第四个业务 JVM，需要在已有 AI、搜索和同步均可用的情况下验证，不预先宣称足够。
- 发布先备份并创建记账库与受限账号，再单独启动服务和检查资源；通过后配置路由、发布入口。不在同一次操作中重建或替换现有数据库、Nacos、Redis 和三个业务服务。
- 使用现有保护阈值观察至少 30 分钟，并覆盖并发记账、统计、原 AI、日记搜索和同步。持续触发保护、OOM、反复重启或原功能延迟明显恶化时，停止本次上线并评估扩容；短时验证不等于长期容量保证。
- 回退本功能时先隐藏新入口或禁用能力，再撤销新增路由并停止 bookkeeping-service；保留新库及新增数据，不还原旧 SQL。已有生产保护若需要调整，必须同时验证它与新容器的独立生命周期，避免错误停掉其他服务。

## 产品行为

1. 主界面增加「记账」入口；网页和客户端使用同一套页面。
2. 进入后显示月度概览、流水列表、月份切换和「记一笔」。统计细节见本规格的[月度统计](#月度统计)。
3. 新建字段为收支类型、金额、分类、日期、备注。类型默认为支出，日期默认为北京时间今天；日期由用户确认，允许选择有效的其他日期，记录计入所选月份。
4. 收入预置工资、奖金、其他收入；支出预置餐饮、交通、购物、居住、医疗、学习、娱乐、其他支出。分类名称和类型固定，暂不提供分类管理。
5. 收支金额始终是正数，方向由 INCOME / EXPENSE 决定；金额必填且至少 0.01 元，最多 99,999,999.99 元，最多两位小数。拒绝负数、零、科学计数法和超限值，不自动四舍五入入账。
6. 分类必填且必须属于当前账本、符合对应收支类型；备注可空，去除首尾空白后最多 200 字符。
7. 流水按业务日期降序、创建时间降序、ID 降序稳定排列；支持月份、收支类型和分类筛选。页大小默认 20，最多 100；不要求深分页游标。
8. 修改重新校验全部字段；删除前确认，并采用逻辑删除。第一版不提供撤销删除，不支持把已删除记录重新写活。
9. 本期在线保存，收到服务端成功响应才显示已保存。断网、超时、登录过期和版本冲突时保留当前表单，明确提示未保存；不把记录伪装为已同步。
10. 关闭未保存表单前提示确认。切换账号、退出登录或关闭页面时清除记账内存上下文，不把上一账号表单交给下一账号。

## 数据模型

在 miji_bookkeeping schema 中使用 `book_` 前缀，不修改现有日历快照、日记正文或账号表结构。owner_id 是 user-service 的逻辑账号引用，不建立跨服务数据库外键，也不直接查询账号业务表。

| 表               | 关键字段与约束                                                                                                                                                                   |
| ---------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| book_ledger      | id：UUID；owner_id：现有登录账号 ID，唯一；name：固定「个人账本」；currency：CNY；created_at                                                                                     |
| book_category    | id；ledger_id；code；type；name；sort_order；唯一约束 (ledger_id, code)                                                                                                          |
| book_transaction | id：UUID；ledger_id；client_request_id：UUID；create_fingerprint；type；amount_cent：BIGINT；category_id；occurred_on：DATE；remark；version；created_at；updated_at；deleted_at |

- owner_id 仅由鉴权账号赋值。账本创建时以唯一约束保证并发请求只创建一个账本，分类与账本在同一事务初始化。
- 流水采用唯一约束 (ledger_id, client_request_id)，防止一个新增请求重复入账。
- create_fingerprint 为规范化新增输入的固定摘要，仅用于识别同请求 ID 是否对应同一笔原始录入，不作为鉴权。编辑流水不改变该字段。
- 新增、修改、删除及相关读取都校验账本归属。DAO 的业务查询必须带当前账本范围，不允许仅凭流水 UUID 更新或删除。
- 分类关联必须同时校验 ledger_id 与 type，不能引用其他用户或其他收支类型的分类。
- 金额在库内保存整数分；接口收发十进制元字符串。Java 用 BigDecimal 做精确转换、范围检查，禁止 float/double 参与金额运算。
- 业务日期为明确的 YYYY-MM-DD，不从 created_at 推算；审计时间保存服务端毫秒时间戳。
- 建议查询索引为 (ledger_id, deleted_at, occurred_on, created_at, id)；分类统计可另加 (ledger_id, deleted_at, occurred_on, type, category_id)，以实际 SQL 和执行计划确定。

## HTTP 契约

以下接口均要求现有 Bearer 登录凭据；账本归属不由 URL 或请求体指定。

| 方法与路径                                                         | 用途                                                                       |
| ------------------------------------------------------------------ | -------------------------------------------------------------------------- |
| GET /api/bookkeeping/capabilities                                  | 登录后查询记账能力及币种；不初始化账本、不写入流水                         |
| PUT /api/bookkeeping/ledger                                        | 幂等初始化并返回当前用户的唯一账本和预置分类；已有账本不重复创建           |
| GET /api/bookkeeping/categories?type=EXPENSE                       | 返回当前账本对应类型的预置分类                                             |
| GET /api/bookkeeping/transactions?month=2026-11&page=1&pageSize=20 | 查询当前用户流水，可选 type、categoryId；返回 items、total、page、pageSize |
| POST /api/bookkeeping/transactions                                 | 新增一笔流水                                                               |
| PUT /api/bookkeeping/transactions/{id}                             | 携带 expectedVersion 更新                                                  |
| DELETE /api/bookkeeping/transactions/{id}                          | 携带 expectedVersion 逻辑删除                                              |

新增请求示例：

```json
{
  "clientRequestId": "00000000-0000-4000-8000-000000000001",
  "type": "EXPENSE",
  "amount": "28.50",
  "categoryId": "分类标识",
  "occurredOn": "2026-11-28",
  "remark": "午饭"
}
```

- 新建 version=1，响应返回规范金额字符串、ID、版本和服务端时间。
- 相同请求 ID 和相同规范化新增输入重试，返回同一条流水的当前状态，不新增记录；同 ID 对应不同输入返回 409。已删除流水的新增重放返回冲突，不复活记录。
- 编辑和删除采用 expectedVersion；SQL 更新条件包含账本、ID、版本、未删除状态，成功后 version+1。并发版本过期返回 409，并保留前端编辑内容供用户核对。
- 已删除记录再次删除可以幂等返回删除状态，不再次修改统计。
- 参数无效 400，未登录 401，不存在或不属于当前用户的资源统一 404，版本或幂等冲突 409；数据库不可用返回可理解的 503，前端不得提示成功。
- 多次点击提交在前端禁用按钮并复用本次请求身份，后端唯一约束继续兜底。

## 项目结构与风格

```text
cloud/bookkeeping-service/pom.xml
cloud/bookkeeping-service/src/main/java/cn/imlaomi/cloud/bookkeeping/
  BookkeepingApplication.java
  config/AccountSecurityConfig.java
  client/UserClient.java
  controller/BookkeepingController.java
  service/BookkeepingService.java, BookkeepingStatisticsService.java
  dao/BookkeepingDao.java
  dto/BookkeepingDtos.java
  entity/BookLedgerEntity.java, BookCategoryEntity.java, BookTransactionEntity.java
  util/BookkeepingAmounts.java
cloud/bookkeeping-service/src/main/resources/application.yml
cloud/bookkeeping-service/src/main/resources/schema.sql
cloud/bookkeeping-service/src/main/resources/mapper/BookkeepingMapper.xml
cloud/bookkeeping-service/src/test/java/cn/imlaomi/cloud/bookkeeping/
src/features/bookkeeping/BookkeepingPanel.tsx
src/features/bookkeeping/api.ts, types.ts
tests/bookkeeping.test.ts
```

同一个 bookkeeping-service 可以包含多个 Service 类：BookkeepingService 处理收支记录，BookkeepingStatisticsService 处理统计，两者共用明确的 DAO 和 DTO。本服务显式扫描自身 DAO、客户端及 common 的鉴权配置。保持 controller → service → dao；Controller 简要说明接口用途，业务规则写在 Service，SQL 使用参数绑定的 MyBatis XML，金额转换工具放 util。DTO 使用明确业务类型，禁止 Map/Object 贯穿业务链路。示例风格沿用现有构造注入：

```java
/** 提供当前用户的记账接口。 */
@RestController
public class BookkeepingController {

  private final BookkeepingService service;

  /** 注入记账业务。 */
  public BookkeepingController(BookkeepingService service) {
    this.service = service;
  }
}
```

## 月度统计

### 目标与页面

用户选择一个月份，看到自己的收入、支出、结余和支出分类分布。新增、编辑和删除流水后可及时看到对应统计，不需要等待 ES 索引或日历快照同步。

记账页顶部显示本月收入、支出、结余；统计区域显示支出分类金额、比例和笔数。先用可读的金额列表或条形图实现，不为一期增加图表依赖。

### 口径

- 统计对象仅为当前用户默认账本中 deleted_at 为空的有效流水。
- month 是明确 YYYY-MM；边界使用 occurred_on >= 月初且 occurred_on < 下月月初，包含跨年和闰年二月。
- 收入合计为 INCOME 金额之和；支出合计为 EXPENSE 金额之和；结余=收入-支出，允许为负。
- 空月份收入、支出和结余均为 0.00，分类明细为空，不显示除零错误。
- 日期、金额、收支类型或分类修改后按最终已提交数据重新统计；从 11 月改到 12 月时，11 月减少，12 月增加。
- 汇总基于 MySQL 的全量筛选范围，不基于前端当前页或 ES。列表分页、类型和分类筛选不改变顶部整月概览，界面明确注明「整月汇总」。
- 月度总计与分类数据在同一次一致性读取中取得，避免并发入账造成同一份响应内部不一致。
- 接口金额以固定两位小数的元字符串返回。数据库 SUM 结果按 DECIMAL/BigDecimal 处理，避免把聚合值强转为可能溢出的较小整数类型。
- 比例仅为展示用派生值，保留一位小数；四舍五入可能导致总比例不等于 100%，不改变原始金额，不强行调整最后一个分类金额。
- 不把结余称为钱包余额或资产余额，因为第一版不管理期初余额、资金账户和转账。

### 接口

`GET /api/bookkeeping/statistics/monthly?month=2026-11`

复用当前登录账号鉴权；不接受 accountId、用户自定义 SQL、聚合表达式或 ES DSL。

响应字段：

| 字段                       | 含义                                |
| -------------------------- | ----------------------------------- |
| month / currency           | 查询月份、CNY                       |
| income / expense / net     | 收入、支出和结余的两位小数字符串    |
| incomeCount / expenseCount | 收入、支出笔数                      |
| expenseByCategory          | 分类 ID、名称、金额、笔数、展示比例 |

支出分类按金额降序，金额相同以分类 ID 稳定排序。非法月份返回 400，未登录返回 401，数据库不可用返回明确失败，不能返回伪造的全零统计。

### 数据访问与项目结构

- 不新建统计表，不额外保存一个容易与流水不一致的累计总额，也不增加 Redis 缓存、ES 索引、定时汇总任务或消息队列。
- Controller 可复用 BookkeepingController；业务代码为 service/BookkeepingStatisticsService，聚合 SQL 放在 dao/BookkeepingDao 与 mapper/BookkeepingMapper.xml，响应使用独立 DTO。
- DAO 的全部统计 SQL 必须显式包含当前 ledger_id、删除条件和日期边界；采用参数绑定，不拼接用户输入。
- 保存成功后重新读取列表和月度统计；跨月编辑刷新受影响的月份。切换月份或账号时取消/丢弃迟到请求，不能把上一月份或账号的数据写回当前页面。
- 一期不采用乐观加减统计的方式伪造服务端结果。请求失败可保留已显示内容并标注刷新失败，不能把旧数据当成最新结果。

### 测试与验收

执行命令与 [本规格的验证章节](#验证命令与策略) 相同。Java 测试覆盖 MyBatis 聚合及一致性读取，前端测试覆盖月份/账号切换与金额展示。

1. 账号 A：收入 100.00、支出 20.10 和 0.20，统计为收入 100.00、支出 20.30、结余 79.70；账号 B 的任何记录不影响 A。
2. 即使流水分为多页，汇总也包含当月全部有效记录。
3. 12 月 31 日与次年 1 月 1 日分别计入各自月份；闰年 2 月 29 日正确纳入。
4. 修改收支类型、金额、日期、分类，以及删除记录后，总计和分类分布均正确变化。
5. 无记录月份返回规范零值；服务故障返回错误，界面能区分这两种情况。
6. 收入为 0 且存在支出时结余正确为负，不产生无穷大或除零展示。
7. 同一统计响应内的支出总额等于分类支出金额之和；比例舍入不影响金额。
8. 快速切换账号或月份时，旧响应不覆盖新上下文。

### 延后范围

年度报表、同比环比、预算、余额、资产净值、导出、AI 财务分析，以及日历格子汇总不纳入一期。是否加入这些能力由后续使用需求决定，不提前增加统计基础设施。

## 验证命令与策略

从项目根目录执行，Maven 使用 JDK 17：

```sh
npm test
npm run build
npm run format:check
npm run comments:check
npm run public:check
mvn --batch-mode --no-transfer-progress -f cloud/pom.xml -pl bookkeeping-service -am clean verify
npm run test:desktop
```

- Node Test Runner 覆盖金额输入、响应解析、列表状态和账号切换；测试放 tests/。
- JUnit 与现有 H2/MyBatis 测试覆盖真实 DAO SQL、事务、账本隔离、并发版本与幂等；关键唯一约束、DATE 和聚合 SQL 在专用 MySQL 环境再验证。
- 网页与客户端用两个虚构账号验证入账、刷新、跨端读取、编辑冲突和错误保留。不读取真实用户流水，不使用生产账号写入冒烟数据。
- 独立验证 Nacos 注册、Feign 账号校验、Nginx 路由、服务启停、数据库最小权限、依赖失败和本功能回退；最后执行完整 Maven 回归，不因新服务修改破坏原模块。
- 本期不设置虚假的整体覆盖率目标；金额、归属、重复提交和冲突路径必须有有意义的自动测试。

## 验收标准

1. 两个用户即使知道对方流水 ID、分类 ID，也不能查询或修改对方数据。
2. 并发首次打开只产生一个默认账本和一套分类；已有用户无需人工批量迁移。
3. 0.10 元和 0.20 元保存为 10 分和 20 分，显示合计 0.30 元。
4. 连续点击、并发请求及成功响应丢失后的同请求重试，只产生一笔流水。
5. 两端读取同一版本后分别修改，只有先提交的一方成功，另一方收到 409。
6. 网页保存成功后，客户端重新查询可见；不依赖日历的「立即同步」。
7. 删除后列表与统计均排除该笔记录；旧请求不能复活它。
8. 网络、鉴权和保存失败显示各自原因，保留未提交表单，不声称保存成功。
9. 原有日历、日记、生日、时间线和 AI 功能及其旧客户端协议继续通过回归测试。
10. bookkeeping-service 可以独立启动、发布和停止；停止后记账入口提示暂不可用，其他功能仍正常。服务注册、账号验证和数据连接不依赖 calendar-service。

## 边界与后续

- 始终：按账号鉴权、精确处理金额、参数化 SQL、事务初始化、版本校验、保留现有业务数据与本机资料目录。
- 用户已确认本规格并授权开工。按实现计划推进代码与本地验证；上线前准备可回退发布与新表备份策略，不执行覆盖性数据导入。
- 禁止：前端指定归属账号、记录登录令牌或流水正文到日志、删除现有业务表、静默金额舍入、把失败记账当作成功。
- 后续：多账本、家庭共享、钱包余额、转账、退款业务模型、预算、自定义分类、导入导出、离线写入队列、AI 记账和日历格子里的收支汇总均另行设计。
- 已确认默认项：人民币、预置分类、在线保存，以及上述单笔金额和备注上限。

## 实现与验证记录

2026-11-29：已新增独立 Maven 服务、专属数据源、MyBatis Mapper、鉴权、个人账本/分类/流水、整月统计和共用 React 页面；已补齐 Nginx/Gateway/Nacos、可选 Compose、日志、备份、模块资源保护与回退材料。

- 前端完整回归 117 项通过（含拒绝无效成功回执）；Java 全模块 verify 通过，随后记账模块新增 HTTP 类型校验用例后再次 verify，共 54 项 Java 测试通过，其中记账 9 项。Node 兼容后端 21 项通过，2 项外部依赖集成测试因未配置而跳过。
- 使用真实 MyBatis/H2 验证隔离、事务、并发初始化、重复请求、版本冲突、删除和统计；HTTP 验证鉴权、账号依赖故障、能力检查无写入、未知归属字段、数字金额和小数版本拒绝。
- 真实 MySQL 8.4 的独立临时库验证 schema、并发唯一约束、版本更新、DATE/SUM、删除后请求重放；测试库已删除，没有修改生产业务表。
- 隔离浏览器交互验证失败保留、同请求重试、冲突保留、关闭确认、删除与桌面/手机宽度；Electron 使用独立临时资料目录冒烟通过。
- Compose 合并配置校验、格式、方法注释与公开内容检查通过；记账资源保护决策 4 项测试通过，包含原 Cloud 回退时停止新增 JVM 的联动。

### 0.7.0 正式发布验收

2026-11-29 增量启动独立记账服务，发布网页和 Windows 0.7.0 安装包。保留现有服务容器及数据卷，发布前备份配置、网页和数据库；新增 miji_bookkeeping schema 及仅限私网、仅允许本 schema 增删改查的运行账号，DDL 和跨库访问拒绝验证通过。

- Nacos 单实例健康注册、Feign 账号校验、Nginx HTTPS、旧 8080 与 cloud-api 兼容路径通过。独立停止记账时返回 503，原日历继续运行；重启新服务后恢复。
- 两个临时账号验证隔离、并发首次初始化、原请求重放、冲突、跨月编辑、删除和统计；额外完成 5 轮双用户并发，每轮 4 个新增/重放请求，仅产生 2 笔有效流水。
- 网页新增后客户端读取、客户端编辑后网页刷新、跨端删除与账号隔离通过。测试使用安装包内的实际页面和独立临时资料目录，没有读取真实客户端凭据。本机安装包已打开；本次没有静默覆盖用户正在运行的旧客户端。
- 新 schema 一致性备份成功，在独立临时 schema 恢复后按表逐行核对一致，恢复测试库已删除。每日北京时间 04:30 备份、保留 14 天；应用日志沿用 7 天策略。
- 北京时间 16:29:26 至 16:59:27 连续观察 1801 秒，90 轮采样：可用内存最低 133MiB，Swap 余量最低 548MiB，内存 PSI avg10 最高 18.58；无请求失败、OOM、新增重启或保护触发。
- 观察期间覆盖记账、统计、日历同步、日记 ES 搜索和一次真实 AI 生成（1.275 秒）。整段观测含安装包下载校验时的网络负载，P95：记账列表 1.537 秒、统计 0.827 秒、同步 0.751 秒、搜索 0.824 秒；AI 能力查询与真实生成分别统计。
- 验收后清理两名临时用户及其 MySQL/ES/Redis 测试记录，释放 2 次测试内部配额；真实账号、日历和日记的数据指纹与发布前一致。原服务容器没有重建，原有和新增的保护及备份定时器均运行。
- 官网安装包与本机副本 SHA-256 一致：`78c036d3f83a4065753c5a65fed331e2ed012a7f123d2350347353b97bf1f763`。

这次小负载观察通过不代表 2GB 主机具备长期充足容量；保留原保护阈值与记账独立退出机制，后续按真实使用量评估扩容。

2026-11-29 后续 0.7.1 已加入标题右侧快捷入口、页面内卡通确认框和日期详情的当日收支；增量要求与验证见 [界面与日汇总规格](SPEC-dashboard-layout.md)。
