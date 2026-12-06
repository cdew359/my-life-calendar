# 收支归属迁移

先备份 `miji_bookkeeping`，在已有库执行一次 `001_transaction_scope.sql`，再发布新版服务。新环境直接使用更新后的 `schema.sql`，不要再执行本迁移。

新增 `book_transaction.scope`：`FAMILY` 为家庭、`PERSONAL` 为个人，`NULL` 为历史待分类。发布只增加列和约束，不批量修改任何既有流水。历史金额仍计入默认全部归属统计。

历史分类由用户自行执行 SQL。务必按流水 ID 或已确认的账本范围限定记录，设置 `scope` 时建议同步令 `version=version+1`、更新 `updated_at`（毫秒），防止旧编辑表单覆盖分类。不要修改 `create_fingerprint`、`client_request_id`、金额或日期。不要只凭家庭标记跨账号查询；家庭记录仍属于原用户。

API 新增/编辑必须携带 `scope`，缺失时返回 400；请更新 Windows 客户端后写入。列表、月度和当日统计均支持可选 `scope=FAMILY|PERSONAL|UNCLASSIFIED`；省略表示全部。顶层归属筛选影响列表和整月统计，收支方向、分类及分页只影响流水列表。

回退应用时保留新增列，不回滚或覆盖线上新增记录。
