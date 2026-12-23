# 离线阅读验证

Android 15 隔离模拟器，使用独立包名。不要使用个人设备运行清空数据或断网操作。

- `./android-replica/tests/build-offline.ps1` 生成不带联网权限的测试包。安装 `build/offline/checks.apk`，以 `com.example.dogofflinechecks/com.example.yuejie.OfflineChecks` 为入口，依次传入字符串 extra `mode`。
- `seed` 在空白测试库检查 v4 到 v7 升级、两本书各 50 MiB 的独立淘汰、暂停时丢弃迟到响应、继续时只获取缺失章节。在阅读菜单从当前章下载 50 章，再补全剩余 36 章。
- 强制停止后用 `restart` 清空普通正文缓存并验证 86 章，新增第 87 章后点击更新。失败后用 `retry` 核对仅缺 1 章，等待后台任务自动补齐。用 `verify` 验证 87 章，删除离线内容后用 `deleted` 核对书签和进度未丢失。结果见 DogOffline 日志。
- `upgrade` 从 v5 任务表升级到 v7，确认已下载的正文保留且校验版本为空，校验旧失败任务自动调度，主动暂停及空间不足任务保持暂停。
- `SyncRegressionChecks.revisionChecks` 模拟旧版已记录目录但未核验离线正文，覆盖非当前章改文、暂停续查、同版本跳过、进度和同步操作不变。
- `transient` 模拟前 3 章同时失败、其中一章再次失败。检查按目录顺序请求、每次间隔至少 2 秒、跳过已成功章节、只重试失败章节，手动暂停后不再自动调度。运行时保持模拟器联网，章节为本地模拟。
- `./android-replica/tests/build-offline.ps1 -Live` 仅供本地使用，产物 `build/offline-live/checks.apk` 含私有配置，禁止上传。入口为 `com.example.doglivechecks/com.example.yuejie.LiveOfflineChecks`，禁用个人同步，用正式目录、下载服务和阅读器。空白测试库传 `--es mode prepare` 进入阅读页，断网后点下载并选择全书。退出到桌面，确认任务已等待网络，回收进程后恢复网络，等待后台完成，全程不点击重试。也可直接传 `--es mode download`，检查 DogLive 日志。断开模拟器网络并强制停止，再分别传 `--es mode offline --ei index 0` 和 `--es mode offline --ei index 14`。每次清空普通缓存，断言全部章节本地可读，解码所有真实插图，并检查首章翻至次章和末章打开。
- 段评回归用联网测试包传 `--es mode comments`。只下载《狂人日记》第 2 章，清空普通正文缓存后自动打开离线副本。确认 DogLive 输出 `PASS comment fixture reads offline copy`，翻至有段评的段落，检查气泡、点开后的评论列表和所选段落。服务端无缓存及重启后的校验见 `backend/test.ps1` 的 BackendRecoveryChecks。
- 断网恢复测试在空白联网测试包先传 `--es mode saveForComments`，下载成功后断开网络并传 `--es mode openDownloaded`。进入正文第 2 页，恢复网络，保持页面不动，验证气泡自动出现并能打开评论列表。
- 实测《狂人日记》15/15 章，59,997 个 UTF-16 代码单元、3 张插图。另一本 40 章的《狂人日记：鲁迅小说全集》存在后端 502（包括无正文的卷名页与不可用正文），没有验证该版本全书成功。失败内容不应标为已下载。
