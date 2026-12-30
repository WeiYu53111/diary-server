# Diary Server · 个人日记服务端

为 [Android 客户端](https://github.com/WeiYu53111/diary-android) 和 [微信小程序](https://github.com/WeiYu53111/diary-wxapp) 提供日记、照片、待办和备份服务。服务端使用 Java 17、Spring Boot 3.1 和 MySQL 8.4（Compose），照片原件保存在文件系统中。

[稳定版 v0.3](https://github.com/WeiYu53111/diary-server/tree/v0.3) · [Android 本地联调](docs/android-local-docker.md) · [同步协议与冲突处理](docs/diary-sync.md) · [历史备份恢复](docs/diary-restore.md)

Android 可在没有服务器时选择「直接开始记录」。启用同步后，客户端先将日记和待办写入本机，再向服务端提交变更。服务端按账号记录版本和变更序号，支持增量拉取、重复提交和删除同步。设备上的草稿、尚未上传的记录和照片不会出现在服务器备份中。

## 首次部署

在仓库根目录使用 Docker Compose 启动 MySQL 和应用。已有数据库请先阅读 [旧库升级](#android-待办升级)，不要用示例配置覆盖原账号和密码。

```bash
test -f .env || cp .env.example .env
```

编辑 [配置模板](.env.example) 的本地副本 `.env`。不要提交真实配置。

| 配置项 | 设置方法 |
| --- | --- |
| `MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD` | 分别设置数据库管理员和应用用户的密码。已有库沿用原值。 |
| `MYSQL_DATABASE`、`MYSQL_USER` | 保留 `diary_db` 和 `diary`，初始化和授权脚本引用了这些名称。 |
| `JWT_SECRET` | 设置独立密钥，可用 `openssl rand -base64 64` 生成。 |
| `ANDROID_APPID` | Android 数据归属标识。旧库保留原值，新库自行设置，见[设备授权](docs/android-auth.md)。 |
| `SERVER_PORT`、`MYSQL_PORT` | 宿主机默认端口为 7080、3306。客户端只连接应用端口。 |
| `WX_APPID`、`WX_SECRET` | 使用微信小程序登录时填写。 |
| `AI_API_URL`、`AI_API_KEY` | 可选。留空 URL 仍可手动管理待办。 |

当前配置适合个人自用和可信网络联调。每台 Android 设备单独授权。Compose 默认发布数据库端口，[Dockerfile](Dockerfile) 也会把部分构建参数写入镜像环境。请限制端口访问，不要公开含真实凭据的镜像或 APK。

```bash
docker compose config --quiet
docker compose up -d --build
docker compose ps
docker compose logs --tail=100 diary-server
```

等待数据库和应用就绪。若修改了 `SERVER_PORT`，相应替换下列端口。

```bash
curl --noproxy '*' -i http://127.0.0.1:7080/actuator/health
curl --noproxy '*' -i http://127.0.0.1:7080/api/db/diary/list
```

健康检查应返回 HTTP 200。第二条请求没有携带令牌，预期返回 HTTP 401。执行 `python3 scripts/device.py pair`，按[设备授权说明](docs/android-auth.md)在 Android 内测试连接、配对，选择「预览并启用同步 → 确认合并」后刷新历史页，验证账号和数据库读取。模拟器使用 `http://10.0.2.2:7080`，真机使用电脑局域网地址，详见[联调与排错](docs/android-local-docker.md)。

## 数据目录与恢复

[Compose 配置](docker-compose.yml) 将数据挂载到仓库下的 `data/`。重建应用前保留这些目录及 `.env`。

| 宿主机目录 | 内容 |
| --- | --- |
| `data/mysql/` | MySQL 数据文件，包括日记、待办、同步版本和恢复日志 |
| `data/images/` | 照片原件 |
| `data/diary/` | 日记文件存储目录，历史 JSON 与数据库记录分开管理 |
| `data/backups/`、`data/temp/` | 服务端备份和临时文件 |

- **整站灾备**需同时保留可恢复的数据库备份和同一时点的照片原件。升级前暂停写入并验证备份。
- **服务器个人 ZIP 或年度 JSON** 可在 Android「设置 → 服务器备份与恢复 → 恢复历史日记」联网预览。管理员可用 `sh scripts/restore-diary.sh /absolute/path/to/input` 先预览，确认步骤见[历史恢复指南](docs/diary-restore.md)。
- **Android 本机 ZIP** 在 App 内离线导入，包含本机草稿和未上传内容。归档未加密，请妥善保管。详见[换机流程](docs/diary-sync.md#换机与离线导入-zip)。

## Android 待办升级

**从 v0.3 升级还需执行[设备授权迁移](docs/android-auth.md)，旧固定令牌已停用。**

1. 备份旧库。用 `SHOW COLUMNS FROM todo_item;` 确认版本。缺少 `category_label` 和 `tags_json` 时，先执行一次 [基础升级](migrations/todo-android.sql)。
2. 尚未添加 `planned_date` 等字段的旧库再执行一次 [待办升级](migrations/todo-agenda.sql)。迁移会复制已有截止日期作为计划日期，历史完成时间未知的记录只在已完成中显示。新建库直接使用 [初始化脚本](src/main/resources/sql/diary_schema.sql)，无需再执行这两个升级脚本。
3. 按[同步部署指南](docs/diary-sync.md#部署)检查重复 ID、字段和触发器，依次补齐尚未应用的[日记同步迁移](migrations/diary-sync.sql)和[待办同步迁移](migrations/unified-storage.sql)。

4. 需要历史恢复时检查 `diary_restore_log`，缺失时应用[恢复日志迁移](migrations/diary-restore.sql)。

MySQL 仅在数据目录为空时自动执行[初始化 SQL](src/main/resources/sql)。旧库请勿重复执行迁移。完成迁移后运行 `docker compose up -d --build diary-server`，确认服务健康后再安装新版 Android。

## 开发与验证

- 本机使用 JDK 17 和 Maven Wrapper。运行 `./mvnw -DskipTests package` 构建，运行 `./mvnw test` 测试。加载应用上下文的测试请使用独立测试库，配置见 [application.properties](src/main/resources/application.properties)。
- `python3 scripts/test-storage-recovery.py` 使用合成数据验证 SQLite 故障恢复。
- `python3 scripts/test-diary-sync.py` 会写入和删除测试记录。仅用于本机 17881 端口、账号为 `offline_test` 的隔离空库，详见[回归测试](docs/diary-sync.md#回归测试)。

## 接口速查

业务请求使用 `Authorization: Bearer <token>`。微信小程序使用登录获得的 JWT，Android 使用配对后获得的设备凭据。

| 功能 | 路径 |
| --- | --- |
| 日记增量与单条读写 | `GET /api/db/diary/changes`、`GET/PUT/DELETE /api/db/diary/sync/{id}` |
| 照片下载与上传 | `GET/POST /api/db/diary/photo` |
| 待办增量与单条读写 | `GET /api/todo/changes`、`GET/PUT /api/todo/sync/{clientId}` |

版本冲突返回 409，应先读取服务器版本再处理。请求字段、照片命名、游标和重试规则见[同步指南](docs/diary-sync.md)。

### 列表和日期

- `GET /api/todo/page?view=TODAY&pageIndex=0&pageSize=30` 返回 `records`、`totalCount`、`hasNext`、服务端日期 `today` 和今日进度 `progress`。页码从 0 开始，每页最多 100 条。可选 `query`、`important`、`start`、`end`、`status`。
- 今天（TODAY）含计划或截止日期已到的未完成项和当天完成项。未来（FUTURE）按两个日期中较早的日期分组。全部（ALL）含所有未完成项，包括无日期项。已完成（DONE）按实际完成时间倒序。
- `PUT /api/todo/schedule?id=42&plannedDate=2027-01-02` 只调整计划日期，不影响截止日期。已逾期的事项仍会出现在今天。
- 创建和更新返回字符串 ID，状态切换和删除返回布尔值。完整编辑时传 `tagsJson`（例如字符串 `[]`）并传 `updatePlan=true`，省略的描述、截止日期、分类和计划日期会被清空。旧客户端可继续调用列表接口。

### 待办管理

- `GET /api/todo/list` - 查询用户待办列表
- `GET /api/todo/list/category?category={category}` - 根据类别查询
- `GET /api/todo/list/status?status={status}` - 根据状态查询
- `GET /api/todo/list/dateRange?startDate={date}&endDate={date}` - 根据日期范围查询
- `GET /api/todo/{id}` - 查询待办详情
- `POST /api/todo/create` - 创建待办
- `PUT /api/todo/update` - 更新待办
- `PUT /api/todo/updateStatus?id={id}&status={status}` - 更新状态
- `DELETE /api/todo/{id}` - 删除待办

### 从日记提取待办

- `POST /api/todo/suggestions?diaryId=...` 仅向配置的 AI 服务发送本人所选一篇日记的日期和正文，返回候选数组，不创建待办。旧路径 `/api/todo/analyze` 同样要求单篇 ID。已移除定时扫描，`/analyze/all` 返回停用提示。
- 确认时调用 `POST /api/todo/create`，传入 `sourceDiaryId` 和 `sourceType`（手动关联为 DIARY，AI 建议为 AI）。同一账号、同一来源的同名 AI 建议只保存一次。通过 `GET /api/db/diary/detail?diaryId=...` 查看原文。
- 未配置 AI 服务或服务不可用时仍可手动创建。外部服务需接受以下 JSON 请求并返回含 `todos` 数组的 JSON。

### 请求格式
发送给外部AI服务的数据格式：
```json
{
  "diaries": [
    {
      "date": "2025-01-15",
      "content": "日记内容..."
    }
  ],
  "analysisType": "todo_extraction",
  "categories": ["PROJECT", "HABIT"]
}
```

### 响应格式
期望外部AI服务返回的数据格式：
```json
{
  "todos": [
    {
      "title": "待办标题",
      "description": "详细描述",
      "priority": "HIGH",
      "dueDate": "2025-01-20"
    }
  ]
}
```
