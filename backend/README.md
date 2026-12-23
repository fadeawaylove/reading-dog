# 阅读狗独立后端

Java 17 HTTP 服务，提供单人多设备同步、自有更新及字体下载，代理小说内容和图片。Android 保留本地 SQLite、排版、阅读设置、书签及离线缓存。无注册登录界面，业务 API 使用 APK 内注入的私有 Bearer token；`/health` 无需认证，手机首次安装使用单独的私有下载链接。

## 构建与启动

```powershell
./backend/build.ps1
```

固定依赖：org.json 20240303、sqlite-jdbc 3.45.3.0、jsoup 1.17.2、slf4j 2.0.13。下载到忽略的 build/lib；构建提取 Linux x86_64 SQLite 原生库，避免只读容器运行时解压失败。本部署面向目标机器的 amd64 架构。

部署 Dockerfile、compose.yaml、assets 和 build 产物到 `/opt/reading-dog-backend`，配置 `.env` 的 `ACCESS_TOKEN`（至少 32 字符）。创建 UID/GID 10001 可写的 data 后 `docker compose up -d --build`。镜像仅含 JRE 和编译产物，运行用户无 root 权限、根文件系统只读、内存上限 256 MiB。当前 IP 部署通过 `http://47.117.47.54:18082` 访问，未配置域名和 TLS，仅适合受控自用网络。

## 已下载章节的段落映射

v0.44 的 GET `/api/v1/books/{book}/versions` 返回章节 ID 到正文版本的映射，最多复用两分钟。POST `/api/v1/chapters/revision` 接受 book、chapter 和 manual。自动检查可复用同版本的已验证映射，手动检查绕过正文缓存。新正文获取前后版本必须一致，失败让设备继续使用旧副本。没有段落映射的正文仍可阅读。先升级后端再发布 APK。

正文接口返回业务码 `110` 且消息为 `ERROR` 时，普通阅读和段评映射均等待 750 毫秒后重试一次。连续失败时尝试一次阅读会话恢复，并重新请求正文。目录、评论等其他接口的 110 不触发此流程。服务端日志中的 `chapter_fetch code=110` 分别用 `retry`、`recovered`、`cooldown` 标记重试、恢复和冷却，不记录书名、正文或凭据。

持续失败的章节冷却 60 秒，之后由下一次请求重新检查。110 触发的会话恢复至少间隔一小时，且上次恢复后必须有正文成功读取，服务重启也保留这一限制。仍需验证正文版本、段落编号和本地正文是否一致。上游仅返回通用错误，不能据此判定具体拒绝原因。

即使手机直接读取本地正文，服务端也能独立恢复段落映射。上游首次返回空响应时等待 750 毫秒重试。连续两次为空时，复用其他请求已恢复的阅读会话，或按普通正文请求共用的 60 秒冷却规则重新初始化一次，再执行完整的版本和段落校验。仍失败时向客户端返回错误，保留后续重试机会。正文版本不一致和段落不匹配仍会被拦截。

## 段评气泡缓存

服务端按书籍、章节和正文版本缓存段评数量，写入后 10 分钟过期，命中不会延长有效期。同一组请求并发时只执行一次上游查询。缓存与其他段评数据共享 8 MiB 内存空间，进程重启或容量淘汰后按需重建。

气泡显示前，服务端用评论列表的原文核对正数段落。仅忽略段末 CR/LF，书籍、章节、起止段落和引用文字都要匹配。每条评论独立校验引用，不把列表摘要当作全部评论的原文。局部选文必须在同一段按起止位置逐字匹配（兼容包含或不包含末字符的两种结束位置）。编号变动时仅接受当前章节中唯一的整段匹配，点开后仍按上游原编号分页。同一目标有多个来源时优先采用当前编号。无法定位的旧版评论不挂到邻近段落。没有匹配的整章可能没有气泡。

核对任务最多两个并发，按章节版本和段落共享结果，已通过的首屏评论可以直接复用。核对期间仅返回已确认的气泡，沿用 verifying 通知客户端复查。正数计数对应空列表时，1 秒后允许下次请求重查，再次为空则冷却 30 秒。单页按匹配条数计数，多页暂用上游总数，打开后各页逐条过滤。旧客户端的本地缓存可能在联网刷新前短暂显示旧数值。

上游计数首次读取（包括重启或缓存淘汰后）会立即开始核对第一次成功查询的结果，1 秒后由后台按章复查。复查期间其他设备和翻页请求共用第一次结果。任一次为正数的段落都保留，两次均为正数时使用第二次的数量。合并后开始计算 10 分钟缓存时间。两次均无评论也会缓存。首次复查失败时保留第一次结果，30 秒后自动再试一次。再次失败或复查队列已满时保留已有结果，30 秒后由下一次请求刷新。

刷新失败或已有正数的整章突然变空、全零时，返回旧值且不延长缓存时间，下次请求仍会尝试更新。首次请求失败且无缓存时保留错误响应，供客户端自动重试。评论列表缓存 10 分钟，正文映射缓存时间保持不变。

部分段落原先有评论，本次突然缺失或归零时，保留这些段的原数量，其余增减立即生效。后台等待 750 毫秒后按章复查一次。仅当两次有效结果均缺失或为零，才移除对应气泡。复查中新出现的缺失不会覆盖首次结果。复查失败或整章为空时保留保护后的数量，30 秒后由下一次请求触发刷新。

用 `docker compose logs --since 1h app | grep paragraph_stats` 查看异常。按 `key` 关联同一缓存项的记录。事件包括 `initial_merge`（首次合并补齐和保留的段落数）、`initial_retry`（首次复查失败，已安排重试）、`partial`（缺失、归零数量与最多 16 个段落编号）、`confirmed`（恢复与确认移除的数量及移除编号）、`confirmation_failed`、`whole_empty` 和 `fetch_failed`。日志不写入正文、评论、凭据或原始书籍和章节编号。

v0.42 客户端在请求 `/api/v1/comments/stats` 时附加 `"include_verification": true`，响应包含 `counts` 和布尔值 `verifying`。首次读取及并发共享请求都会报告实际复查状态。客户端据此判断是否要在原页自动获取后续结果。省略该参数仍返回旧版的段落编号到数量的映射。

可检查气泡接口响应头 `X-Stats-Cache`。命中为 `HIT`，成功从上游取回为 `MISS`，复用并发请求为 `SHARED`，回退旧值为 `STALE`，复查过程中复用临时结果为 `VERIFYING`。

## 接口

2026-11-10 已停用 search、detail、directory、chapter、page-metadata、comments/* 和 media 路由（返回 404）。手机直接请求番茄及其图片 CDN；旧版 v0.24–v0.29 的代理客户端需要升级至 v0.30。线上正式 APK 已更新至 v0.30。

- `GET /api/v1/time`：服务器时间。
- `GET /api/v1/search`、`GET /api/v1/books/<book>`、`GET /api/v1/books/<book>/directory`、`GET /api/v1/books/<book>/chapters/<chapter>`：由后端访问番茄并返回规范化的搜索、详情、目录和正文。
- `POST /api/v1/books/<book>/page-metadata`：由后端获取章节字数元数据。
- `POST /api/v1/comments/metadata`、`/stats`、`/page`：由后端访问段评上游并返回自建格式，图片地址统一改写为 `/api/v1/media`。
- `GET /api/v1/media?url=<upstream-url>`：后端校验允许的第三方媒体域名后代理图片，Android 不直接访问 CDN。
- `POST /api/v1/sync`：cursor 与 operations；返回 ack、changes、cursor、more、server_time。同步和时间返回自己的对象；错误为 `{error: …}` 并带相应非 200 状态。
- `GET /api/v1/updates/latest`：私有版本元数据。`GET /releases/<version>/<file>`：不可变 APK / SHA256SUMS.txt。
- `GET/HEAD /install/<随机凭据>/reading-dog-<version>.apk`：手机浏览器首次安装入口，只能下载授权版本，不能访问同步或其他 API。凭据仅以 SHA-256 哈希保存于 data/install-links.json；移除对应条目即可撤销链接。
- `GET/HEAD /fonts/reader-body.ttf`、`/fonts/reader-serif.ttf`、`/fonts/catalog.json`：用户主动下载的可选字体及校验目录，无需认证。只允许这三份文件，存储于 data/fonts。源码字体保存在 backend/fonts，部署时复制到持久目录，权限允许服务 UID 10001 读取；不打入 Android 正式 APK。

生成扫码下载链接：在服务器运行 `python3 /opt/reading-dog-backend/create-install-link.py 0.24`。该命令只为已发布 APK 创建链接，不改变应用版本或主 API 访问凭据；无需重建 APK。链接和二维码不进入公开仓库。

上游签名、身份注册、密钥及有界重试现由 Android 执行。服务端历史协议类仅为旧回归测试保留，不由 HTTP 路由或启动路径调用。

## 同步语义

按 shelf / progress / bookmark 分别维护实体。前两类以书籍 ID 为键，书签以 `书籍ID:章节ID:字符偏移` 为键。位置 -1 表示正文首页，-2-n 表示标题字符位置。操作含 UUID、book、kind、at 及 value；服务器事务内去重，以事件时间和 UUID 确定冲突胜者。删除保留墓碑，读书不会自动把书加回书架。正在阅读时远端进度暂存并提供跳转提示，用户新翻页优先；离开阅读后采用仍待确认的远端位置。最近阅读顺序使用进度事件时间。

客户端写本地数据和 outbox 在同一 SQLite 事务；相同实体合并待发送值，确认按操作 ID 删除，旧请求返回不会误删新操作。服务器分页返回当前实体版本，游标与本地合并同事务提交。首次同步按历史时间合并已有书架、进度与书签；先校准服务器时间，禁止首批导入覆盖已存在的新版本。

v0.25 客户端使用服务器时间与单调时钟锚点，队列额外记录系统启动标识和事件 elapsedRealtime。每次校准可修复未确认操作时间；重定时分配新操作 ID，迟到确认不会删除新值。旧版未来时间队列通过 SQLite v4 迁移自动恢复。阅读器恢复/重建时检查已持久化的远端进度，接受位置不会自动重新上传旧页面。

启动/前台/网络恢复触发同步；阅读变化 5 秒合并、退出立即尝试、前台约 30 秒拉取。后台不常驻，系统强停后下次启动补传。书架、阅读进度和书签跨设备同步。书签按书籍、章节和字符偏移独立合并，并同步删除。阅读设置、缓存及离线文件留在本机。

## 验证

v0.28 段评使用独立上游身份和锁，`/api/v1/comments/` 经单独单并发、有界优先级队列处理，避免慢段评占用正文 HTTP 工作线程。`X-Reader-Priority` 区分主动查看、下一页及附近预取；正文和目录有独立请求通道。客户端缓存及验证边界见 [段评提前缓存](../android-replica/COMMENT-CONTENT-PREFETCH-v0.28.md)。

```powershell
./backend/test.ps1
# 本机保留原生向量时：
./backend/test.ps1 -NativeVectors
```

本地保留原生协议向量时，可运行 Android tests/ProtocolCheck.java 对照本后端类路径；TextParityVectors.java 生成 6 章正文的本地段落夹具，再通过 `android-replica/tests/build-sync.ps1` 验证 Android 文本完全一致。向量、解密正文及设备书库不入 Git。

测试 APK 采用两个隔离 Context/SQLite 书库，不把测试书籍同步进个人生产书库；旧版 SQLite 升级、outbox 重开、迟到确认、删书/重加、远端进度暂存、HTTPS 和更新均有专项检查。原 Android 身份恢复、密钥绑定及段落范围校验迁至 BackendRecoveryChecks / BackendChecks，Android 历史诊断改为使用后端规范化结果；历史固定书籍仍可能受上游目录及可用性变化影响。
