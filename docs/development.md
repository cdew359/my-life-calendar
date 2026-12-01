# 本地运行与部署配置

先体验 README 的文件模式，再运行数据库与 Java 服务。所有示例用于自己的本地测试账号，不连接作者的线上数据库。

## 网页与 Node

建议 Node.js 24 LTS。根目录执行 `npm ci` 和 `npm --prefix server ci`，将根目录 `.env.example` 复制为 `.env.local`，保持 `VITE_SYNC_SERVER=http://localhost:8788`。

Vite 会加载此文件；不配置时产品代码保留作者正式地址，因此本地开发应明确复制。`npm run dev:full` 同时启动 API 8788 与网页 5180。开发注册码 `dev-register` 仅用于本地试用，数据存入被忽略的 `server/data-dev/`。

需要固定后端本地配置时，在 PowerShell 启动 API 的终端中设置：

```powershell
$env:SECRET = 'local-example-change-before-real-use'
$env:REGISTER_CODE = 'local-registration-example'
npm --prefix server run dev
```

Node 不自动加载 `.env` 文件。`server/.env.example` 是模板，生产环境由自己的进程管理器或 Compose 注入变量。开发模式未指定 SECRET 时，重启会更换签名密钥，需要重新登录。

无数据库时可测试计划与文件同步。完整 Node 日记需同时配置 MySQL 和 ES；Node 的 `MYSQL_URL` 是连接 URI，Java 的同名变量是 JDBC URL，不能直接互换。

## Java 业务服务

JDK 17、Maven 3.9，IDEA 打开 `cloud/pom.xml`。先运行 `mvn -f cloud/pom.xml clean verify`，无需生产密钥或外部服务。

| 变量                                                      | 用途                               |
| --------------------------------------------------------- | ---------------------------------- |
| `MYSQL_URL` / `MYSQL_USER` / `MYSQL_PASSWORD`             | Java JDBC 连接与数据库凭据         |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD`            | 登录限流、AI 配额与缓存            |
| `NACOS_SERVER_ADDR` / `NACOS_USERNAME` / `NACOS_PASSWORD` | 注册及配置访问                     |
| `NACOS_NAMESPACE`                                         | 命名空间，默认 public              |
| `TOKEN_SECRET`                                            | Java 登录签名，独立随机值          |
| `INTERNAL_KEY`                                            | 既有服务间账号查询鉴权，独立随机值 |
| `REGISTER_CODE`                                           | 自己环境的注册口令                 |
| `ELASTICSEARCH_URL` / `DIARY_INDEX`                       | 日记索引位置与版本化名称           |

Nacos 发布 `cloud/deploy/nacos-config/` 非敏感 yml，分组 `CALENDAR`。敏感值留在环境变量中。按各模块 `application.yml` 与自己的网络确定连接；`cloud/deploy/compose.yml` 引用外部网络，需适配后使用。

新环境使用空数据库或虚构数据。个人服务器的一次性导入、数据归并和发布脚本未纳入公开仓库，不作为首次启动命令；不要向已有数据库重放旧快照。

## AI 可选配置

```dotenv
AI_ENABLED=false
DEEPSEEK_API_KEY=
DEEPSEEK_MODEL=deepseek-flash
AI_BRIDGE_SECRET=
AI_ACCOUNT_DAILY_LIMIT=20
AI_GLOBAL_DAILY_LIMIT=50
```

只有明确启用并提供密钥后才创建模型客户端。`AI_BRIDGE_SECRET` 使用至少32字符的独立随机值，Java 两服务与 Node 桥接共享；Node 另配置私网 `AI_JAVA_URL`。本机终端变量不会自动传到远端或容器。秘密不能放入 `VITE_*`、安装包或仓库。

详见 [AI 实现与限制](ai-rag-implementation.md)。模拟测试不需要真实密钥，不消耗提供商额度。

## 桌面和验证

`npm run dev:desktop` 启动开发客户端；Windows 使用 `npm run pack:win` 生成安装包。IPC 验证使用临时账号和目录，不复制个人 `%APPDATA%` 数据到仓库。安装包通过下载渠道分发，不提交 `release/`。

普通测试命令见 README。两项真实数据库/ES 集成测试需要各测试文件约定的专用配置，缺少配置时跳过。GitHub CI 不连接个人服务器，也不自动部署。

## 独立记账服务

记账在 `cloud/bookkeeping-service` 独立运行，内网端口 8804；网页和客户端共用 `src/features/bookkeeping/`。能力检查为 `GET /api/bookkeeping/capabilities`，已有 `/api/health` 的协议保持不变。Node 兼容模式不提供一期记账。服务配置读取 Nacos 的 `CALENDAR/bookkeeping-service.yml`，Feign 仅向 user-service 校验账号，不经过 calendar-service。

0.7.1 在日期详情显示当日收入与支出，使用 `GET /api/bookkeeping/statistics/daily?date=YYYY-MM-DD`：只读聚合当前账号的当天有效流水，无账本时返回规范零值且不创建账本。选日/账号切换取消旧请求，本端写入成功后刷新，跨端修改可用「刷新」重新读取。记账、日记和 AI 快捷入口位于标题右侧；页面确认使用共享 `useConfirmation`，保留取消和未保存保护，避免系统弹窗影响客户端输入焦点。

本地无外部依赖的业务与真实 HTTP 测试：

```sh
mvn --batch-mode --no-transfer-progress -f cloud/pom.xml -pl bookkeeping-service -am verify
node --import tsx --test tests/bookkeeping.test.ts
python -m unittest discover -s cloud/tests -p test_bookkeeping_guard.py
```

运行时使用 `BOOKKEEPING_MYSQL_URL`、`BOOKKEEPING_MYSQL_USER`、`BOOKKEEPING_MYSQL_PASSWORD`，连接现有 MySQL 实例中的独立 `miji_bookkeeping` schema。通过当前环境的 TOKEN_SECRET、可选 LEGACY_TOKEN_SECRET 和 INTERNAL_KEY 复用登录；凭据必须保持私有，不能写入前端环境。数据库连接池最多 2 个连接。

### 发布步骤

1. 备份现有部署配置与数据库。使用管理员身份参考 `cloud/deploy/bookkeeping/create-database.sql.example` 创建新 schema 和独立账号，在私下替换密码占位符；数据库宿主授权范围应按实际私网收紧。不要重建现有 MySQL 容器或覆盖其数据卷。
2. 由管理员向新 schema 导入 `cloud/bookkeeping-service/src/main/resources/schema.sql`。运行账号只有该 schema 的 SELECT、INSERT、UPDATE、DELETE，不能访问原业务库，也没有 DDL 权限；生产保持 `BOOKKEEPING_SCHEMA_INIT=never`。`CREATE USER IF NOT EXISTS` 不更改已有账号密码，重复部署先确认账号配置。
3. 发布非秘密 Nacos 配置。创建 `/opt/my-life/calendar-logs/bookkeeping-service/nacos-client`，目录和已有文件归 UID/GID `10001:10001`；准备已有的外部 `logging/logback-spring.xml`，沿用每天压缩、最多 7 天的日志策略。
4. 构建 JAR 后合并 `compose.yml` 与 `compose.bookkeeping.yml`，校验配置，只构建和启动新服务；实际路径、网络和镜像标签需按环境适配：

   ```sh
   docker compose --env-file .env -f compose.yml -f compose.bookkeeping.yml --profile bookkeeping config --quiet
   docker compose --env-file .env -f compose.yml -f compose.bookkeeping.yml --profile bookkeeping build bookkeeping-service
   docker compose --env-file .env -f compose.yml -f compose.bookkeeping.yml --profile bookkeeping up -d --no-deps bookkeeping-service
   ```

5. 通过私网 `/actuator/health`、Nacos 注册和带登录凭据的能力接口后，安装 `bookkeeping/calendar-bookkeeping-guard.service`、`.timer` 并启用 timer。该保护每 20 秒检查一次；连续两次触发现有内存/Swap/PSI 阈值，或发现 OOM、反复重启时，仅停止记账容器并禁用其自动重启，保留数据库。现有 Cloud 保护恢复 Node 时，它也停止新增记账 JVM，避免无用进程继续占用内存；既有 Cloud 状态文件路径需要按环境适配。原有 Cloud 保护继续运行，不放宽其阈值；记账保护不能替代上线观察。触发后状态存于 `/var/lib/miji-bookkeeping-guard/state.json`，评估后才能重启并重新启用本次观察。
6. 为三个 Nginx 模板中的 map 增加专属路径：`nginx-cloud-map.conf`、`server/deploy/nginx-web-cloud.conf`、`server/deploy/domain/https-cloud.conf`。只向新服务转发记账路径，兼容 `/cloud-api/` 重写；先 `nginx -t` 再 reload，不公开内部端口、`/internal/` 和 Actuator。可选 Java Gateway 已包含同一服务名路由。
7. 用两个虚构账号验证入账、分页、跨端读取、冲突、删除、统计、账号服务失败和单独停用记账服务；不拿真实账号写测试数据。再发布包含新入口的网页和客户端。
8. 安装 `bookkeeping/calendar-bookkeeping-backup.service`、`.timer`，每日北京时间 04:30 对新 schema 做一致性备份，保留 14 天，首次手动运行并确认备份非空。路径可按环境调整，首次恢复验证应放在另外的测试 schema；文件权限为私有，备份不进入仓库。
9. 沿用原保护阈值观察至少 30 分钟，记录 MemAvailable、Swap 余量、PSI、容器重启/OOM、同步/搜索/AI 和记账统计延迟；发现持续压力先撤回记账服务。256MiB 容器限制和 96MiB Java 堆不能证明 2GB 服务器能长期稳定承载。

### 独立回退

先隐藏新入口或让能力接口明确不可用，撤销新增的记账 map 路由并校验、重载 Nginx，再只停止 bookkeeping-service，停止该模块的 guard timer。保留 `miji_bookkeeping` schema、数据库账号、日志、备份和新增流水，不恢复旧 SQL、不删除库或卷。原有日历、日记、AI、账号和生产保护按原配置继续运行。记账保护已触发时，应确认资源恢复、评估容量并重置它的停止标记，再人工恢复服务和 timer；不会自动反复重启。

本地回归、H2 和独立 MySQL SQL 验证不替代真实 Nacos/Feign/Nginx 的部署联调，也不替代 30 分钟生产容量验收。
