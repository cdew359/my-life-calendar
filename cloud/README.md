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
| growth-service      | 成就查询、内部解锁及钱包事务（开发中，未部署） | 8805               |
| common              | 跨服务协议、令牌、鉴权、异常与输入上限         | 无独立进程         |
| Nacos               | 注册与配置，Docker 容器，非 Maven 模块         | 8848 / 9848 / 8080 |

`registry/` 是历史 Eureka 源码，不在当前构建与运行模块中。业务服务采用 [Controller → Service → DAO](../docs/java-project-structure.md)，Mapper XML 随 JAR 打包。

生产部署使用现有 Nginx 替代 Java Gateway，原日历功能常驻三个业务 JVM；启用独立记账后增加第四个业务 JVM。Nacos 注册配置和内部 Feign 调用继续保留。健康协议接口由 user-service 提供。可选 Compose 覆盖文件为 `deploy/compose.nginx.yml` 与 `deploy/compose.bookkeeping.yml`，路由、令牌兼容与回退说明见 [Nginx Cloud 部署](../docs/nginx-cloud-deployment.md)。

## 构建和测试

从根目录执行，确保 Maven 使用 JDK 17：

```sh
mvn -f cloud/pom.xml clean verify
```

得到六个可执行 JAR（包括可选 Gateway、记账服务及开发中的成长服务），common 为普通依赖。测试覆盖真实 MyBatis XML/H2、事务、同步协议和模拟服务，无需个人服务器、Nacos 或模型密钥。同步对照用例由 TypeScript 生成，包含旧端字段、跨天时间线和生日规则。

成长服务尚未上线。已接入 GET /api/growth/achievements 和 POST /api/growth/achievements/refresh：前者只读，后者核对可信进度并发放尚未领取的成就奖励。前端页面待后续步骤。内部解锁与钱包同库事务已完成隔离 MySQL 8.4 验证，刷新冷却已通过隔离 Redis 7.4 双客户端并发验证。正常启动需准备独立表结构和 GROWTH_MYSQL_URL、GROWTH_MYSQL_USER、GROWTH_MYSQL_PASSWORD；TOKEN_SECRET、INTERNAL_KEY 必填，须与现有登录及用户服务一致。可选 LEGACY_TOKEN_SECRET 仅用于兼容旧登录会话。用户存在性每次通过固定 user-service 内部接口确认，不存在返回 401，依赖故障返回 503；不转发客户端令牌，不跟随重定向。远程统计另需三个服务配置一致的 GROWTH_BRIDGE_SECRET。刷新还需要 REDIS_HOST、REDIS_PORT、REDIS_PASSWORD 指向已有 Redis；连接与读取超时均为两秒，Redis 故障返回 503，GET 不调用刷新限流。GROWTH_DISCOVERY_ENABLED 默认 false，正式联调才显式启用 Nacos；本机 HTTP 联调使用临时提供方与 SimpleDiscoveryClient，不代表真实 Nacos 已验收。详见 [成就规格](../spec/SPEC-achievements.md)。

发行池的数据层已补齐三个实体、DAO/XML 与手动数据库/基础表/增量/首发初始化脚本，尚未接发行或领取业务 Service。入口说明见 [手动数据库与 DAO 指引](growth-service/src/main/resources/db/manual/README.md)。新脚本不在启动时执行，实际迁移只在本机临时 MySQL 验收；生产表未创建。已有 MySQL 运行器增加 GROWTH_MYSQL_IT_SUITE=coin-pool 选择新数据层套件，默认 wallet 行为保持不变。

成就刷新调用示例（仅本地已配置的成长服务，令牌从现有登录流程取得）：

```http
POST /api/growth/achievements/refresh
Authorization: Bearer <登录令牌>
Content-Type: application/json

{}
```

正文只能是 1KB 内的空对象，不传账号、进度或奖励。五秒内同账号只有一次可以开始刷新；429 响应的 Retry-After 指示剩余等待秒数。响应中 awardedCoins 和快照 rewardCoins 是十进制字符串，complete=false 时必须提示 pendingCodes 为待确认，不能把 HTTP 200 当作全部成功。后续显式刷新会核对历史，不重复发奖；Redis 仅保护频率，永久防重依靠 MySQL 事务和唯一约束。接口未接生产路由，也不会在启动时自动创建生产表。

普通 Maven verify 使用隔离 H2 和合成远程/Redis 边界，不要求运行 Docker。显式运行 `node cloud/tests/growth-refresh-redis.mjs` 可创建本机随机端口的 Redis 7.4 临时容器，使用两套独立连接工厂验证 Lua 并发、账号隔离和 TTL；需配置 JAVA_HOME、MAVEN_HOME，可选 MAVEN_REPO_LOCAL、DOCKER_EXE，离线依赖使用 GROWTH_REDIS_IT_OFFLINE=1。运行器只允许本机 Docker，上下文可由 GROWTH_REDIS_DOCKER_CONTEXT 指定；结束按本次标签清理容器和卷，不连接个人服务器，不清空已有 Redis。

记账单独使用 `miji_bookkeeping` schema 和受限账号，不依赖 calendar-service、ES、Redis 或 Spring AI。规格见 [记账 V1](../spec/SPEC-bookkeeping.md)，启动、回退和容量验证见 [开发与发布说明](../docs/development.md#独立记账服务)。`deploy/compose.bookkeeping.yml` 使用显式 profile，只在单独启动时增加第四个业务 JVM；不会随现有部署自动启用。

## 启动完整业务

完整运行依赖 MySQL、Redis、Nacos 和 ES，并在 Nacos `CALENDAR` 分组发布 `deploy/nacos-config/` 的非私密配置。密码、数据库连接和签名密钥只通过环境变量注入，见 [本地运行说明](../docs/development.md)。

`deploy/compose.yml` 是带小内存参数的部署参考，包含外部网络名称和必填环境项，需要适配自己的网络与连接，并非无需配置的一键演示。公开仓库保留可复用的示例、资源保护和备份脚本；个人服务器的一次性导入、归并和发布脚本留在本机，不作为学习环境的初始化命令。

日历按账号保存 JSON 快照；日记按账号和日期保存独立行及版本。Node 与 Java 的共享模式使用同一 MySQL 和 ES 索引。历史双入口模式的令牌签名独立；正式切换至 Nginx 时统一签名密钥，并可配置旧密钥兼容过渡会话。并未将所有 Plan 拆成关系表。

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
