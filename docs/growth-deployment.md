# 成长体系：运行与发布

0.8.0 的成长小屋包含白白币、成就、徽章和流水四页签，网页与 Windows 共用 `src/features/growth`。后端独立 `growth-service:8805`，共享现有 Nacos、MySQL 和 Redis，业务表集中在 `miji_growth`。不新增中间件，也不把钱包金额并入日历 JSON。

## 当前运行安排

生产服务器的 2GB 内存在成长服务联调后触发资源保护，成长服务已停止，数据和备份保留，其余服务继续运行。2026-12-08 决定维持现有服务器规格，暂不恢复成长服务；后续先在本机 Docker 体验，不能绕过资源保护或自动重新拉起。网页和客户端已有成长入口，但连接当前生产环境时，成长接口仍不可用。

Windows 客户端已更新到 0.8.0；本机安装器升级仍有旧程序卸载失败的问题，本次通过备份后替换已验证的程序文件完成更新，不能视为安装器问题已修复。

## 一致性与请求恢复

每天北京时间 07:00 全服发行一枚，未领取库存累计；上线当天作为发行起点。分钟补偿和领取前补发共用日期唯一凭据，服务重启不会重复发行。一个用户可以连续领取，每个新请求一枚。前端遮罩至少一秒，但遮罩不代替服务端限流或事务。

MySQL 是库存、余额、流水、订单及所有权的最终依据。Redis 只做独立的账号/全局一秒窗口准入；不能根据 Redis 失效补库存。确定结果以稳定 UUID 永久防重，超时及 `UNKNOWN` 均保留原编号，先查询或显式原编号重试，不自动换号。购买的库存、扣款、流水、订单和所有权在同一 RC 事务提交；每种徽章全服只有一个所有者。

成就定义可在数据库配置，使用已支持的指标类型、门槛、大小等级及奖励规则。显式“核对并领取奖励”获取可信进度并逐项提交；部分完成保留待确认提示，历史解锁快照不被新配置覆盖。小成就一枚、大成就两枚属于额外奖励，不扣每日发行池。展示设置校验本人所有权和版本，冲突先刷新。

## 部署步骤

1. 备份当前 Compose、私有环境、Nginx 和业务数据库，记录旧镜像标签。按 [手动数据库步骤](../cloud/growth-service/src/main/resources/db/manual/README.md) 建立新 schema 和专用最小权限账号，执行基础表、池迁移、商城迁移及只补缺种子；生产池初始化脚本只在实际首发日执行，不复制开发库或测试发行日期。
2. 在私有 `.env` 配置 `GROWTH_MYSQL_PASSWORD`、强随机 `GROWTH_BRIDGE_SECRET`。日历、日记与成长服务的桥接密钥必须一致；继续使用既有登录签名、内部账号验证和 Redis/Nacos 凭据。不得把密钥写到前端、公开配置或日志。
3. 构建 `common`、`calendar-service`、`diary-service`、`growth-service`，逐个替换统计提供方并等待健康。合并 [成长 Compose](../cloud/deploy/compose.growth.yml)，校验后单独启动新服务：

   ```sh
   docker compose --env-file .env -f compose.yml -f compose.growth.yml --profile growth config --quiet
   docker compose --env-file .env -f compose.yml -f compose.growth.yml --profile growth up -d --no-deps growth-service
   ```

   示例中的目录、镜像、外部日志配置和网络要与既有部署匹配。新 JVM 限额 256MiB、堆 80MiB、连接池最多两条；只在私网监听，不映射公网数据库或服务端口。应用与 Nacos 客户端沿用按天滚动、最多七天日志。
4. 在独立验收 schema 中先验证实际 Nacos/Feign、成就、抢币、重放、购买、展示和账号隔离；测试不得消费正式唯一徽章。切换到正式新库后，检查首日池、三枚初始徽章和空资金流水，再增加 Nginx `/api/growth/` 路由。先 `nginx -t` 再 reload；新目标初次 DNS 解析可能短暂未就绪，应复查稳定响应，不重复初始化数据库。Java Gateway 的可选本地路由也已配置。
5. 启用 [成长保护](../cloud/deploy/growth/guard.py) 的 service/timer。每五秒读取主机指标，连续两次触发已有阈值（可用内存低于100MiB、Swap余量低于384MiB、内存PSI高于20），或 OOM、反复重启、全栈回退时，只停止成长服务并禁用其自动重启。原 Cloud 和记账保护继续运行，不放宽阈值，也不删除任何业务数据。停止状态位于 `/var/lib/miji-growth-guard/state.json`，评估后人工恢复，不能自动反复拉起。
6. 启用 [成长备份](../cloud/deploy/growth/backup.sh) service/timer，每日北京时间04:45一致性备份，保留14天；先手动执行并在独立测试 schema 恢复验证。脚本使用既有 MySQL 容器内凭据，备份为私有文件。部署到其他环境时同步调整 systemd 路径。
7. 发布网页和 Windows 安装包。先上传并校验安装包，再更新官网链接；先上传新的哈希资源，最后替换网页入口，保留旧资源以服务已打开页面。客户端继续使用原 AppData 目录，升级前退出托盘，不删除本地记录或登录资料。
8. 观察至少30分钟：MemAvailable、Swap余量、PSI、OOM/重启、私网健康、公开签名接口及原同步/日记/记账服务。Swap 是磁盘缓冲，不是物理内存升级；低并发观察不能代表高并发容量验收。

## 回退与排障

出现持续压力时，先撤销成长路由/入口，只停止 `growth-service` 和它的 guard timer。保留 `miji_growth`、账户、已发行池、订单、所有权、日志和备份；不能恢复旧 SQL 覆盖新流水，不能重跑首发日期或重置徽章库存。新统计提供方保持兼容，可继续运行；如需退回旧镜像，按发布前记录逐个恢复，保留其余服务和数据。

```sh
sudo tail -f /opt/my-life/calendar-logs/growth-service/application.log
sudo systemctl status calendar-growth-guard.timer calendar-growth-backup.timer
sudo cat /var/lib/miji-growth-guard/state.json
```

未登录显示401；Redis/数据库/统计依赖异常应明确不可用。排查写请求时保留原请求编号，查询未读到记录不代表失败。不能使用网络超时、前端遮罩或未知状态作为补币/补库存的依据。

自动化入口：前端 `tests/growth.test.ts`；成长普通 Maven 测试；隔离 MySQL 的 `badge-purchase`、`coin-pool` 专项；隔离 Redis 的 `coin-claim` 专项；保护策略 `cloud/tests/test_growth_guard.py`。本地与隔离环境测试、生产联调和容量观察各自记录，不能互相代替。
