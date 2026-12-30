# 日记与待办的本地存储和同步

## 使用

首次安装或从只有网络缓存的版本升级后，登录并连接一次服务器。已使用本地日记的用户可离线升级，待办首次同步仍需联网。打开历史页，等到篇数正确、照片下载提示消失，再断网测试。旧版缓存没有账号归属，新版不会直接当作本人数据使用。

- 历史页只从与待办共用的 Room 数据库读取。列表初始展示 20 篇，滚动时从本地分页。普通图片缓存清理、下拉刷新、超过 24 小时都不会清除本机日记。
- 选择照片后立即复制到应用私有目录。停止输入约 1 秒或离开页面时保存草稿。草稿只在本机保留。点保存后正式日记和待同步状态在同一个事务里写入，成功才清空编辑区。保存到本机不代表已备份。
- 打开历史页、下拉刷新、保存或网络恢复都会触发同步。后台有周期性补偿和失败退避。允许使用移动数据，可在历史页「同步管理」改为仅限非计费网络。实际运行时间受系统后台调度和省电影响，强行停止后需要重新打开 App。
- 待同步日记可点开继续修改。已同步且没有编辑草稿的日记可以离线删除。原文和基准版本会暂存在删除队列中。其他设备已修改时，服务端拒绝删除，客户端恢复条目并拉取新版本。服务器版本冲突时保留本机内容，先核对另一台设备的日记，不自动覆盖或复活已删除记录。同步报错时检查账号、网络、剩余空间和照片文件后重试。
- 本机空间按服务器地址和登录凭据隔离。切换地址或固定令牌后会使用新空间，原队列不会转给新账号。卸载、清除应用数据或更换设备前，确认待同步数为零并另行保存草稿。服务器个人备份不包含本机草稿和未上传的日记。

## 本地数据和同步边界

- Android 保留文件名 `journal-v1.db`，通过显式迁移从版本 1 升至 2。原日记、草稿、照片索引、正在发送的快照和日记游标保持不变，新增 `LocalTodo`、`JournalDeletion` 和 `MediaDigest`。旧缓存文件保留在磁盘上，旧待办分页快照不再参与读取。不要清空数据库解决升级错误。
- 编辑、详情、历史和待办列表均从本机读取。待办的今天、未来、全部、已完成、搜索和进度由本地查询计算。离线支持新增、编辑、完成、撤销、延期和批量操作。AI 分析和服务器备份恢复需要联网。恢复完成后自动请求同步。
- 每个账号分别维护日记和待办游标。业务数据与待发送操作同时落库。首次上传冻结请求，重试沿用操作 ID。上传期间有新编辑时仅确认旧版本。冲突保留本地修改，不自动覆盖另一台设备的正文。批量修改在本地一次提交，服务端逐条确认。有冲突的记录暂停重复提交，在「同步管理」中人工核对。
- 照片原件在应用私有目录，独立于 Coil 缓存。首次校验建立 SHA-256 基线，文件大小或修改时间变化时复核。已上传照片缺失或校验失败时请求重下。没有服务端副本的原件无法自动修复。仅清理已确认删除且没有其他日记、草稿或待发送版本引用的已登记文件。
- 数据库升级后旧版 APK 无法直接读取版本 2。回退客户端前先确认所有设备已同步，单独保留草稿、数据库及照片的同一时点副本。回退服务端可先切回原镜像并保留新增字段和触发器，暂停新版客户端同步。不要用旧备份直接覆盖升级后新增的数据。

## 同步管理与冲突处理

从历史页右上角的同步图标、历史页的状态提示或待办页的同步提示进入。数量来自本机数据库，日记和待办计数包含待删除项。照片计数只含待下载原件。上次完整同步时间按账号保存在本机，仅当两类写入队列均清空、增量拉取与照片检查均成功时更新。更新前没有时间记录的设备会显示“暂无记录”。

1. 无网络时可查看数量与已记录的错误。连接允许的网络后点击“立即同步”。若服务器返回版本冲突，在对应条目下点击“比较版本”。
2. 比较页面通过 `GET /api/db/diary/sync/{id}` 或 `GET /api/todo/sync/{clientId}` 取当前账号的服务器版本。已删除记录只返回删除标记和标识。未找到记录时不会自动放弃本机内容。
3. “另存本机副本”保留服务器状态，同时分配新 ID 保存本机内容。日记照片复制为独立文件，缺图时停止复制。待办副本为手动待办，不保留 AI 或日记来源。
4. “保留本机版本”基于当前服务器版本排队上传。服务器已删除时此选项不可用。“采用服务器版本”会放弃未上传修改，若服务器已删除则本机也移除该条记录。
5. 每种选择均需确认。提交前重新检查本机操作 ID 和服务端快照。版本变化请重新比较，存在编辑草稿请先保存。若服务器在重新检查后再次变化，上传仍受版本检查保护，后续同步继续获取新变化。

## 回归测试

- Android 工程中执行 `./gradlew :app:testDebugUnitTest :app:assembleDebugAndroidTest`。在独立测试机执行 `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.wy.diary.StorageLoadTest`。该测试只使用随机命名的临时库，插入一万篇日记与三万条照片索引，验证账号隔离、事务回滚、重新打开和分页。Logcat 标签 `StorageLoad` 记录首批查询和索引扫描耗时，不包括 UI 和图片解码。
- 服务端仓库执行 `python3 scripts/test-storage-recovery.py`。可加 `--room-schema 路径` 从已关闭的测试数据库读取两张表的建表语句。脚本在临时目录用合成数据模拟进程退出、SQLite 空间不足、快照损坏和备份恢复。它只验证 SQLite 行为，不能恢复设备上未备份的私人数据。请勿将运行中的 WAL 数据库主文件单独当作备份。

## 部署

新库直接执行最新的 `diary_schema.sql`。旧版待办表先按 [Android 待办升级](../README.md#android-待办升级)前两步补齐基础字段。旧库停写、备份数据库和图片并校验后，按顺序检查[日记迁移](../migrations/diary-sync.sql)和[待办迁移](../migrations/unified-storage.sql)。每个脚本只执行一次。迁移需要建表、索引和触发器权限。先检查同一账号内是否存在重复 ID，发现重复时人工核对，不能直接删除记录。

```sql
SELECT COUNT(*) - COUNT(DISTINCT open_id, diary_id) AS duplicates FROM diary;
SHOW COLUMNS FROM diary LIKE 'sync_seq';
SHOW COLUMNS FROM todo_item LIKE 'client_id';
SHOW TRIGGERS;
```

确认无重复且已完成备份后，在仓库根目录执行。日记已有 `sync_seq` 和两个日记触发器时跳过第一个 SQL。待办已有 `client_id` 和两个待办触发器时跳过第二个 SQL。部分升级的库需先核对表和触发器。

```sh
docker compose build diary-server
docker compose stop diary-server
docker exec -i diary-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"' < migrations/diary-sync.sql
docker exec -i diary-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"' < migrations/unified-storage.sql
docker compose up -d --no-deps --no-build diary-server
```

先升级服务端再装 Android。旧版保存、备份恢复和逻辑删除均由数据库触发器记录。恢复整个数据库到旧快照后，须停写并执行 `UPDATE diary_sync_clock SET epoch=UUID() WHERE singleton=1` 和 `UPDATE todo_sync_clock SET epoch=UUID() WHERE singleton=1`，让客户端重新获取快照。不要手动删除时钟表、直接物理删除日记或禁用触发器。

## 接口与验证

接口均要求 Bearer 登录，归属由服务端决定。

- `GET /api/db/diary/changes?epoch=...&after=...` 按变更序号返回最多 50 条记录和 more 标志，包含逻辑删除。初次请求不带游标。客户端在同一事务提交当前页和游标，随后独立下载缺少的照片。
- `POST /api/db/diary/photo?diaryId=...&name=...` 上传 multipart 的 file。文件名由年份、日记 UUID、照片 UUID 和扩展名组成。相同内容可重复提交，同名不同内容返回 409。用 `GET /api/db/diary/photo?name=...` 下载本人照片。
- `PUT /api/db/diary/sync/{id}` 接收 base、operation、body。首次提交 base 为 0，后续提交携带服务端版本。同一操作可安全重试。冲突返回 409，缺图返回 422。客户端冻结正在提交的版本，确认旧版本时仍保留之后的修改。
- `DELETE /api/db/diary/sync/{id}?base=版本号` 按账号和版本删除。重复删除返回成功，版本落后返回 409。
- `GET /api/todo/changes?after=0&epoch=` 每次最多返回 50 条，按 seq 递增，包含逻辑删除。客户端用稳定 UUID 标识待办，同时保留原有数字 ID。旧接口写入也会由触发器生成序号。
- `PUT /api/todo/sync/{clientId}` 接收 base、operation、deleted、body。新增时 base 为 0，删除时可省略 body。重试保持操作 ID 和请求内容不变。版本冲突返回 409，来源日记不可用返回 422。
- `python3 scripts/test-diary-sync.py` 仅用于专门的空测试服务，地址固定为本机 17881，账号固定为 offline_test。脚本会创建和逻辑删除合成记录，禁止指向真实库。
