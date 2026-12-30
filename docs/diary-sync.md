# 日记本地存储与同步

## 使用

首次安装或从旧版升级后，登录并连接一次服务器。打开历史页，等到篇数正确、照片下载提示消失，再断网测试。旧版缓存没有账号归属，新版不会直接当作本人数据使用。

- 历史页只从独立的 Room 数据库读取。列表初始展示 20 篇，滚动时从本地分页。普通图片缓存清理、下拉刷新、超过 24 小时都不会清除本机日记。
- 选择照片后立即复制到应用私有目录。停止输入约 1 秒或离开页面时保存草稿。草稿只在本机保留。点保存后正式日记和待同步状态在同一个事务里写入，成功才清空编辑区。保存到本机不代表已备份。
- 打开历史页、下拉刷新、保存或网络恢复都会触发同步。后台有周期性补偿和失败退避。允许使用移动数据，可在历史页「同步设置」改为仅限非计费网络。实际运行时间受系统后台调度和省电影响，强行停止后需要重新打开 App。
- 待同步日记可点开继续修改。已同步日记的删除仍需联网。服务器版本冲突时保留本机内容，先核对另一台设备的日记，不自动覆盖或复活已删除记录。同步报错时检查账号、网络、剩余空间和照片文件后重试。
- 本机空间按服务器地址和登录凭据隔离。切换地址或固定令牌后会使用新空间，原队列不会转给新账号。卸载、清除应用数据或更换设备前，确认待同步数为零并另行保存草稿。服务器个人备份不包含本机草稿和未上传的日记。

## 部署

新库直接执行最新的 `diary_schema.sql`。旧库只需在停写、备份数据库和图片并校验后执行一次 [同步迁移](../migrations/diary-sync.sql)。迁移需要建表、索引和触发器权限。先检查同一账号内是否存在重复 ID，发现重复时人工核对，不能直接删除记录。

```sql
SELECT COUNT(*) - COUNT(DISTINCT open_id, diary_id) AS duplicates FROM diary;
SHOW COLUMNS FROM diary LIKE 'sync_seq';
```

确认无重复且尚无该字段后，在仓库根目录执行以下命令。下列命令假设已完成备份。

```sh
docker compose build diary-server
docker compose stop diary-server
docker exec -i diary-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"' < migrations/diary-sync.sql
docker compose up -d --no-deps --no-build diary-server
```

先升级服务端再装 Android。旧版保存、备份恢复和逻辑删除均由数据库触发器记录。恢复整个数据库到旧快照后，须停写并执行 `UPDATE diary_sync_clock SET epoch=UUID() WHERE singleton=1`，让客户端重新获取快照。不要手动删除时钟表、直接物理删除日记或禁用触发器。

## 接口与验证

接口均要求 Bearer 登录，归属由服务端决定。

- `GET /api/db/diary/changes?epoch=...&after=...` 按变更序号返回最多 50 条记录和 more 标志，包含逻辑删除。初次请求不带游标。客户端在同一事务提交当前页和游标，随后独立下载缺少的照片。
- `POST /api/db/diary/photo?diaryId=...&name=...` 上传 multipart 的 file。文件名由年份、日记 UUID、照片 UUID 和扩展名组成。相同内容可重复提交，同名不同内容返回 409。用 `GET /api/db/diary/photo?name=...` 下载本人照片。
- `PUT /api/db/diary/sync/{id}` 接收 base、operation、body。首次提交 base 为 0，后续提交携带服务端版本。同一操作可安全重试。冲突返回 409，缺图返回 422。客户端冻结正在提交的版本，确认旧版本时仍保留之后的修改。
- `python3 scripts/test-diary-sync.py` 仅用于专门的空测试服务，地址固定为本机 17881，账号固定为 offline_test。脚本会创建和逻辑删除合成记录，禁止指向真实库。
