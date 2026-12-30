# Android 连接本地 Docker 服务

在 Mac 上用 Docker Compose 运行 `diary-server`，在 Android Studio 中以 **Debug** 模式运行 `diary-androd`。如果使用 Android Studio 自带的模拟器，项目默认地址已经指向 Mac，通常只需确认服务已启动。

| 从哪里访问 | 服务地址 | 说明 |
| --- | --- | --- |
| Mac 终端或浏览器 | `http://127.0.0.1:7080` | 先在这里确认服务可用 |
| Android Studio 模拟器 | `http://10.0.2.2:7080` | 模拟器通过这个地址访问 Mac |
| 同一 Wi-Fi 下的 Android 真机 | `http://192.168.0.180:7080` | 示例地址，使用时换成 Mac 当前的局域网 IPv4 |

手机和模拟器上的 `localhost` 都指向设备自身。App 连接的是 Mac 对外提供的 HTTP 端口，无需连接 MySQL。

## 1. 确认 Mac 上的服务可用

以下命令在服务端仓库根目录执行。首次部署请先按 [README](../README.md) 配置 `.env`。已有配置时不要用示例文件覆盖它。

```bash
docker compose ps
```

如果服务尚未启动，执行 `docker compose up -d`。等待 MySQL 和应用启动后，再次检查容器状态。应用的端口映射默认显示为 `0.0.0.0:7080->7080/tcp`。如果在 `.env` 中改过 `SERVER_PORT`，下文所有地址都要使用映射左侧的宿主机端口。

```bash
curl --noproxy '*' -i http://127.0.0.1:7080/api/db/diary/list
```

**预期结果是 HTTP 401**，正文包含 `Authorization header is missing or invalid.`。这条请求没有携带登录令牌。收到该响应说明请求已到达服务端的认证拦截器，还不能证明登录或数据库查询成功。

## 2. 按设备配置 Android

以下文件路径都相对于 Android 仓库根目录。只修改根目录 `local.properties` 中对应的属性，保留 `sdk.dir` 等已有配置。地址只写协议、主机和端口，接口路径由 App 添加。

### Android Studio 模拟器

确认 `local.properties` 中的地址。未配置该属性时，Debug 构建也默认使用此地址。

```properties
api.debug.url=http://10.0.2.2:7080
```

项目已有的网络配置允许该地址使用 HTTP。启动模拟器，用模拟器浏览器打开 `http://10.0.2.2:7080/api/db/diary/list`，应看到与 Mac 相同的认证提示。

### Wi-Fi 真机

1. 让手机和 Mac 连接同一个可信 Wi-Fi。在 Mac 的「系统设置 → Wi-Fi → 详细信息 → TCP/IP」查看 IPv4 地址。如果 Wi-Fi 接口为 `en0`，也可执行 `ipconfig getifaddr en0`。
2. 用手机浏览器打开 `http://192.168.0.180:7080/api/db/diary/list`。将示例 IP 换为上一步查到的地址，确认能收到认证提示。
3. 将 Android 的 `local.properties` 改为对应的地址。

```properties
api.debug.url=http://192.168.0.180:7080
```

4. 检查 `app/src/main/res/xml/network_security_config.xml`。如果当前 IP 尚未允许使用 HTTP，建议只为 Debug 构建添加例外。将该文件复制到 `app/src/debug/res/xml/network_security_config.xml`，保留已有配置。如果 Debug 文件已存在，直接编辑它。在允许明文流量的 `<domain-config>` 内加入下面这一行，只填 IP。

```xml
<domain>192.168.0.180</domain>
```

5. Mac 的 IP 变化后，同步更新请求地址和 Debug 网络配置。切回模拟器时，把 `api.debug.url` 恢复为模拟器地址。

## 3. 登录并验证

1. 确认 Android 的 `local.properties` 中 `dev.open.id` 与服务端 `.env` 中 `ANDROID_APPID` 的值一致。当前 Android 登录流程会保存这个值，后续请求由拦截器添加 `Authorization` 请求头。不要把真实值提交到仓库或贴到日志里。
2. 如果修改了服务端 `.env`，在服务端目录执行 `docker compose up -d diary-server` 使配置生效。已有数据的环境请勿随意更换固定令牌，它也用于识别原有账号。
3. 在 Android Studio 中同步 Gradle，选择 `debug` 构建变体，重新运行 App。修改过令牌时，退出账号后重新登录，让 App 更新本地保存的值。
4. 打开历史日记并刷新。确认请求成功，且显示预期账号的数据。需要排查时，在服务端目录运行以下命令查看应用日志。

```bash
docker compose logs --tail=100 -f diary-server
```

## 4. 常见问题

| 现象 | 排查方法 |
| --- | --- |
| Mac 上连接被拒绝 | 查看 `docker compose ps` 和应用日志，确认应用启动成功、宿主机端口正确。 |
| Mac 能访问，手机浏览器超时 | 检查 Mac 当前 IP、Wi-Fi 设备隔离、Mac 防火墙和端口绑定。仅绑定到 `127.0.0.1` 的端口无法直接供局域网真机访问。 |
| 手机浏览器能访问，App 提示 `CLEARTEXT communication ... not permitted` | 核对 Debug 网络配置中的 IP，重新构建并安装。 |
| App 登录后仍返回 401 | 核对两端令牌，确认运行的是 Debug 版本，退出后重新登录。 |
| App 仍访问旧地址 | 检查 Android 根目录的 `local.properties`，同步 Gradle 并重新运行。Release 使用独立的 `api.release.url`。 |
| 日记正常，待办接口报错 | 检查容器是否使用最新服务端代码，并确认待办表已升级。 |

## 5. 联调新版待办

仅验证网络连接无需修改数据库。若已有旧版 `todo_item` 表，先备份并检查目标库。缺少 `category_label` 和 `tags_json` 两列时，在该库执行一次 [待办升级脚本](../migrations/todo-android.sql)。再检查 `planned_date`、`completed_at` 和 `source_type`，三列均不存在时执行一次 [计划与完成时间升级脚本](../migrations/todo-agenda.sql)。新库使用最新初始化脚本时跳过这两步。

按[同步指南](diary-sync.md#部署)检查日记和待办的增量同步字段和触发器。已有日记同步、尚无 `todo_item.client_id` 的库需要执行一次 [unified-storage.sql](../migrations/unified-storage.sql)。新库无需重复迁移。

重新构建服务端，登录 Android 并等待首次同步。断网后验证待办创建、搜索、延期、撤销完成和回看已同步的原日记。联网后确认待同步数量归零。列表直接读取本机数据。后台通过 `GET /api/todo/changes` 和 `PUT /api/todo/sync/{clientId}` 同步，若返回 404，请检查应用容器是否已重新构建。

```bash
docker compose up -d --build diary-server
```
