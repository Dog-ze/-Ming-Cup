# 一盏茗后端数据库迁移发布清单

本次发布要求数据库达到 V16。正式环境启动时校验 Flyway 历史与关键表、字段、索引。日常应用启动可以关闭迁移，继续执行结构校验。

## 1. 升级前只读检查

使用正式发布计划中的数据库地址连接，先执行：

```sql
SELECT DATABASE() AS target_database, @@hostname AS mysql_host, @@port AS mysql_port;
SELECT table_name, table_type
FROM information_schema.tables
WHERE table_schema = DATABASE()
ORDER BY table_name;
```

发现 `flyway_schema_history` 表后，再查询迁移记录：

```sql
SELECT installed_rank, version, description, type, script, checksum, installed_on, success
FROM flyway_schema_history
ORDER BY installed_rank;
```

检查 V8、V9 对用户表的修改、V10 反馈表和 V11–V15 的 AI 结算、记录幂等及上传结构。对已存在的关键表执行 `SHOW CREATE TABLE`，并与对应版本的干净参考库比对。

```sql
SELECT table_name, column_name, column_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_schema = DATABASE()
  AND table_name IN ('user', 'user_point_account', 'user_point_transaction',
                     'ai_question_log', 'user_tea_favorite', 'tea_recommend_log',
                     'tea_favorite_log', 'user_tea_recommend_feedback')
ORDER BY table_name, ordinal_position;

SELECT table_name, index_name, non_unique, seq_in_index, column_name
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND table_name IN ('user_point_transaction', 'ai_question_log', 'user_tea_recommend_feedback')
ORDER BY table_name, index_name, seq_in_index;
```

1. 空库从 V1 执行，确认 V1 的历史类型是 `SQL`。
2. 有历史的库从已应用版本继续。任何失败记录、校验和不一致、疑似手工改表或超出发布包的版本都需要先调查。
3. 有业务表、无历史的库须人工核对完整的表结构、约束和索引。基线版本等于实际已具备的最高连续版本。存在部分执行或混合版本的库先对齐结构，在副本验证后再选择基线。
4. 确认实际结构后，只在本次迁移进程设置 `FLYWAY_BASELINE_ON_MIGRATE=true` 和核准的 `FLYWAY_BASELINE_VERSION`。例如确认 V1 完整存在时使用 `1`。在新建基线历史前，后端检查发布包内是否含该版本的 SQL，并用对应版本的清单比对目标库的表、列定义、索引、外键及 CHECK 约束。索引的列数、列名和顺序须全部一致。如果实际为 V10 却误填 `14`，或者版本误填为 `999`，启动会失败，迁移历史表不会创建。历史应包含一条对应版本的成功 `BASELINE` 记录，随后才有更高版本的 `SQL` 记录。

## 2. 备份与恢复演练

1. 在发布窗口暂停业务写入，记录备份时间和来源库。为数据库和上传文件保留可读取的恢复副本。
2. 用 MySQL 客户端工具将数据库备份恢复到**独立 MySQL 实例中的空测试库**，核对业务表、迁移记录、关键行数及抽样数据。
3. 在恢复副本上执行实际发布包的迁移和启动校验，再重复运行一次迁移并确认新增执行数为零。
4. 保存恢复日志和数据对比结果。完成恢复验证后才能发布。

下面是 Bash 示例。提前创建 `ming_l02_restore_test` 空库，并使用 `mysql_config_editor` 配置各自的连接。示例中的备份命令适用于 InnoDB 库。

```bash
mysqldump --login-path=ming-source --single-transaction --no-tablespaces \
  --set-gtid-purged=OFF --default-character-set=utf8mb4 --routines --events --triggers \
  --result-file=ming-pre-release.sql yizhanming

mysql --login-path=ming-restore --default-character-set=utf8mb4 \
  ming_l02_restore_test < ming-pre-release.sql
```

## 3. 执行和验收发布

1. 将生产示例配置作为发布目录的私有 `application-production.yml`，激活 `production` profile。若部署未激活该 profile，确保设置 `DB_SCHEMA_CHECK_ENABLED=true`。
2. 核对 `DB_URL` 和部署目标，只在迁移进程启用 `FLYWAY_ENABLED=true`。已有历史的库和空库保持 `FLYWAY_BASELINE_ON_MIGRATE=false`。
3. 迁移和启动校验完成后，检查历史类型、版本和成功状态，以及应用日志中的“数据库结构校验通过”。核对以下版本对应的数据库对象。
4. 将 `FLYWAY_ENABLED` 和 `FLYWAY_BASELINE_ON_MIGRATE` 恢复为 `false`，应用服务保留结构检查。用最终部署配置启动，再接入流量。
5. 验证管理员登录、用户登录、领积分和扣分、AI 问答、收藏、地区确认、推荐反馈、图片访问及附近店铺接口。

| 版本 | 验证对象 |
|---|---|
| V1 | 用户、后台管理员、茶叶、问卷、品茶记录、店铺和操作日志的基础结构 |
| V2 | `admin_token_revocation`、`tea.idx_tea_enabled_category` |
| V3 | `user_point_account`、`user_point_transaction`、流水业务唯一键 |
| V4 | `idx_point_transaction_free_usage` |
| V5 | `ai_question_log`、`uk_ai_question_user_request` |
| V6 | `idx_ai_question_created_id` |
| V7 | `user_tea_favorite` 及用户与茶叶的唯一键 |
| V8 | `user.analytics_enabled`、`tea_recommend_log`、`tea_favorite_log` |
| V9 | `user.confirmed_province_code`、`user.confirmed_city_code` 及地区约束 |
| V10 | `user_tea_recommend_feedback` 及用户与茶叶的唯一键 |
| V11 | `ai_chat_request`、结算索引及退款计数约束 |
| V12 | `ai_chat_request.delivery_done_at` |
| V13 | `tea_record.operation_id` 及用户和操作 ID 的联合唯一键 |
| V14 | `upload_file`、`upload_quota`、`upload_file_reference` 及相关索引、外键 |
| V15 | `tea_record.creation_fingerprint`，品茶记录编辑后仍可识别首次创建请求 |
| V16 | AI 问答日志新增重试阶段、原因、耗时和等待时间 |

检查器读取 `src/main/resources/db/schema/migration-structure.tsv`。每行记录对象定义首次出现或发生改变的版本，按版本累积得到当时的结构。新增迁移时，在独立 MySQL 8 测试库逐版本运行 SQL，用 `MigrationSchemaRequirements.STRUCTURE_SQL` 查询元数据，将对应版本的结构差异加入清单，并同步更新发布版本和验收。目标环境须先在同版本 MySQL 副本上完成验证。

## 4. 验收命令

从 `backend` 目录运行配置与基线检查：

```powershell
.\mvnw.cmd "-Dtest=FlywayBaselineMigrationTest" test
```

在本机独立 MySQL 8 测试实例上运行真实迁移测试。实例地址使用 `127.0.0.1`，JDBC URL 末尾保留斜杠。使用有权创建和清理测试库的专用测试账号。测试为每个用例生成独立的 `ming_l02_` 前缀库。

```powershell
$env:L02_TEST_ADMIN_URL = 'jdbc:mysql://127.0.0.1:3307/'
$env:L02_TEST_USERNAME = 'ming_l02_test'
# 通过本地测试配置注入 L02_TEST_PASSWORD。
.\mvnw.cmd "-Dflyway.mysql=true" "-Dtest=FlywayBaselineMigrationTest,FlywayUpgradeMySqlTest" test
```

| 编号 | 验收结果 |
|---|---|
| L02-01 | 空库成功执行 V1 到 V16，Spring 在迁移完成后运行校验 |
| L02-02 | V7 升至 V16，用户、积分及收藏数据保留；无历史 V1 旧库经明确基线登记后升级 |
| L02-03 | 重复执行迁移的新增执行数为零，历史与反馈数据保持一致 |
| L02-04 | 缺少反馈表时阻止 Spring 启动并指出表名 |
| L02-05 | 缺少地区字段、索引唯一性错误、同名唯一索引出现额外列或列顺序变化时校验失败 |
| L02-06 | 未执行迁移、校验和不一致或存在未知版本时校验失败；误填基线 V999 或将 V10 旧库误标为 V14 时不创建历史表，已存在的未知基线也阻止启动 |
| L02-07 | 从独立实例恢复备份，核对业务数据与 Flyway 历史；保存演练记录 |

## 5. 异常与回滚

1. 任一步失败即停止接入流量，先保存 Flyway 和 MySQL 日志、历史查询以及实际结构。MySQL 部分 DDL 可能已经提交。
2. 已发布 SQL 以原文件为准。通过新增迁移修复后续问题，保留历史证据，禁止手工改写 Flyway 历史或执行 `clean`。
3. 若旧应用与当前数据库结构及启动校验兼容，可先回退应用。迁移不可逆或旧应用无法使用升级后的数据库时，先暂停写入并保全当前库及发布后新增的写入记录。在独立实例恢复发布前备份，对账并确认剩余写入的补录或重放方案后，再切换到一致的旧版应用和数据库。
