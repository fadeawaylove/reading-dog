# 阅读狗 v0.53 与番茄阅读体验差异清单

[01 研究报告](01-research.md) · [02 差异清单](02-gaps.md) · [03 整体改造方案与验收](03-plan.md)

基线为阅读狗 8e09c66 和番茄 7.3.9.32。F 编号对应研究报告，T 编号对应方案中的验收场景。**已确认**表示可以从代码确认政策或路径，**风险**需要控制时间和任务顺序复现，**保留**表示该能力值得继续使用，不代表已在本版真机验收。优先级按可能损害阅读连续性、位置和数据正确性的程度排列。

## 先解释为什么“明明缓存了还在等”

同一本书在设备上可能同时满足“正文已下载、上一章刚看完、屏幕也已经画过”，但 v0.53 的跨章检查还要求目标章的气泡快照未过期，且气泡所占段落与排版相同。少一个条件就可能走完整进入流程。

> 假设 10:00 取得 A 章气泡，10:08 进入 B，10:08:02 回 A。离开 A 只有 2 秒，气泡年龄已超过 8 分钟。即使 A 的正文和排版都在，直接翻页也可能被拒绝。若磁盘没有更新的快照，联网也很慢，就可能等到 5 秒超时。这是按代码推演的时间线，非用户现场日志。

还有一种更隐蔽的情况。按下时快照还在有效期内，动画结束时刚好跨过 5 分钟。阅读狗在选目标和提交时分别检查，第二次可以否决第一次，导致用户看见过渡页却没能直接进入。该风险需要边界时钟测试。

## 一、优先解决的连续性与正确性问题

| 编号 | 对照与现状 | 影响及验收 |
| --- | --- | --- |
| G01 已确认 | F04、F07 有复用已排页面和段评结果的独立路径。阅读狗 [prepared / ready](../src/com/example/yuejie/ParagraphComments.java#L104) 同时依赖 [5 分钟时效](../src/com/example/yuejie/BubbleWindow.java#L5) 和段落集合 | 回翻已读章仍可能重新等待。T01、T02 |
| G02 已确认 | [enter](../src/com/example/yuejie/ParagraphComments.java#L126) 把请求失败后无气泡的状态表示为 null。已确认空列表有快照。两者都能正常阅读，但只有后者在时效内能通过 ready。官方成功空结果也有标记，超时策略未知 | 上回已决定无气泡，回翻仍可能重复等待。T02 |
| G03 风险 | [adjacent 和 commit](../src/com/example/yuejie/ReaderActivity.java#L248) 分别检查 ready，暖页后还可能发生时效变化。官方按帧管理相邻页，未核实是否有相同边界 | 跨越到期时刻或重排回调抵达时，手势目标和提交结果可能不同。T03 |
| G04 已确认 | [prepareNeighbors](../src/com/example/yuejie/ReaderActivity.java#L221) 通常只留当前和前后各一章，完整进入 [reflow](../src/com/example/yuejie/ReaderActivity.java#L209) 会清空 layouts。段评快照另按三章裁剪。F04 的 5 章 LRU 按访问历史保留 | 来回跨两章、目录短跳后可能重做工作。三页容器仍可保留。T04 |
| G05 风险 | 目录、章节、排版的身份不同。[临时恢复](../src/com/example/yuejie/ReaderActivity.java#L83) 使用下标与偏移，正常存档按章节 ID 查找。预取结果部分按下标存放。F11 使用包含章节 ID 的定位信息 | Activity 重建期间目录插章或重排，旧下标可能指向其他正文。尚未观察到实际错章。T05、T12 |
| G06 风险 | [正文修订应用](../src/com/example/yuejie/ChapterRevisions.java#L234) 已避让手势、菜单和弹窗。当前章内容改变时仍可在空闲时直接带空气泡重排。只变版本时可能移除快照却继续保留当前已展示状态 | 空闲也可能正在读。需防止旧气泡点击关联新版、正文跳动和同步进度被动变化。F08、F11，T06 |

**现有测试里有一条需要特别处理。** [CommentPrefetchChecks 第 74–86 行](../tests/CommentPrefetchChecks.java#L74) 故意移除内存快照、使磁盘记录过期，模拟慢响应，并要求向后重新进入耗时至少 4.9 秒、最终无气泡。它验证的是旧策略，不能作为“已读回翻已流畅”的证据。应拆分为保留已读状态和真正失去全部可用状态两组，后者继续验证超时与晚到隔离。

## 二、点书、目录与加载优先级

| 编号 | 对照与现状 | 判断及处理 |
| --- | --- | --- |
| G07 已确认 | [继续阅读](../src/com/example/yuejie/ReaderActivity.java#L64) 同时启动目录读取与同步，[Opening](../src/com/example/yuejie/SyncEngine.java#L38) 从创建开始最多等 1 秒。显式目标和重建不走这个等待。F01 也区分进入来源 | 不能将这 1 秒直接加到目录耗时，或为抢首帧跳过远端进度。T07 |
| G08 已确认 | [finishOpen](../src/com/example/yuejie/ReaderActivity.java#L185) 在正文可用后等待 beforeEntry，才按结果进入整章排版。F07、F08 有异步请求、预占位与后续刷新 | 即使已下载正文，首次缺气泡也可能等。用户指定的首次等待策略先保留，不能承诺所有冷开都即时。T08 |
| G09 风险 | [当前和邻章共用 api](../src/com/example/yuejie/ReaderActivity.java#L60)，[NovelApi.chapter](../src/com/example/yuejie/NovelApi.java#L52) 的实例锁覆盖本地读取和网络。另有独立 backgroundApi 负责较远章节。F04、F06 支持按章共享和调度 | 慢邻章先持锁时，用户点其他章甚至本地命中也可能等。不同实例又可能重复取同章。不能把整个应用说成串行。T09 |
| G10 风险 | [单线程 typesetter](../src/com/example/yuejie/ReaderActivity.java#L58) 同时排当前与邻章，[相邻章准备](../src/com/example/yuejie/ReaderActivity.java#L239) 在气泡到达前后可能产生两版排版。旧结果有校验，但已耗掉排版时间。F06 支持取消和分段交付 | 长章、图片多、快跳目录时应测排队时间。尚无证据证明必须换排版引擎。T09、T10 |
| G11 已确认 | [ChapterPrefetcher](../src/com/example/yuejie/ChapterPrefetcher.java#L5) 串行把后第 2 至第 5 章正文存入本地，第 1 章归邻章流程。气泡只在[末两页](../src/com/example/yuejie/ParagraphComments.java#L117)尝试下一章，同一次停留按目标去重。F05 只证明官方准备相邻页 | “提前五章”不代表五章都能直接翻入。短章连翻、在章末停留超过五分钟都会暴露不同缺口。T10、T11 |
| G12 保留 | [上次章末标记](../src/com/example/yuejie/BubbleWindow.java#L9) 以章节 ID 和偏移匹配。v0.53 可在当前正文到达后与当前气泡等待重叠取下一章正文。后续气泡受页面就绪条件限制。F02 的相邻准备不能证明作者更新后一定命中 | 分别测目录已有新章、入书后才发现新章、根本没有新章。T11 |
| G13 保留 | [后端入口](../../backend/src/com/example/yuejie/Server.java#L100) 支持 entry 快捷路径和 [confirmed](../../backend/src/com/example/yuejie/Server.java#L142)。[快照](../src/com/example/yuejie/ParagraphSnapshot.java#L13) 校验章、正文和可用版本 | 快速返回不能绕过已确认统计及准确匹配。普通预取不一定附带快捷映射。T06、T08 |

### 如何看已有速度数据

[阅读狗历史记录](../README.md) 中 v0.52 六章冷接口的正文请求至确认统计平均从 3.358 秒降到 1.591 秒，中位数从 3.306 秒降到 1.466 秒。另三章仅确认阶段就用了 3.02 至 3.90 秒。它们不含目录、进度同步、手机排版和屏幕呈现。不能据此报告 v0.53 的点书耗时，也不能与 F02 重建阶段的时间相减。

## 三、手感、画面和恢复

| 编号 | 对照与现状 | 判断及处理 |
| --- | --- | --- |
| G14 保留 | [ReaderSurface](../src/com/example/yuejie/ReaderSurface.java#L20) 已有三页轮换、邻页绑定、拖动与结算期间延后部分视觉更新。F09 有相近结构 | 重点测跨章缺页和提交，保留普通章内快速路径。T13 |
| G15 风险 | [触摸按下](../src/com/example/yuejie/ReaderGestureController.java#L8) 可先完成上一段动画，[直接 turn](../src/com/example/yuejie/ReaderSurface.java#L41) 在动画或拖动中会返回。F09 也按模式区分处理 | 连点、拖动反向、音量键不一定有一致响应。先记录实际接受与提交次数，避免盲目积压输入。T13 |
| G16 保留 | [ReaderPaginator](../src/com/example/yuejie/ReaderPaginator.java#L32) 把有效段尾占位纳入断行，图文均受影响。F10 有同文对照基础 | 晚到气泡若改变占位集合就可能改变分页。避免全段预留或直接覆盖正文。T14 |
| G17 保留 | [暂停](../src/com/example/yuejie/ParagraphComments.java#L197) 清理任务和面板，已显示快照不会直接清空。[恢复](../src/com/example/yuejie/ReaderActivity.java#L245) 继续渲染。F11 也区分可见性和重建 | 已稳定显示、首次等待中锁屏、进程被回收不能共用一条验收结论。T12 |
| G18 保留 | [章节修订](../src/com/example/yuejie/ChapterRevisions.java#L51) 有独立后台校验、下载处理、重试和锚点转换，[本地读取](../src/com/example/yuejie/LocalLibrary.java#L45) 优先离线版。F03 无同等的全书校验实测 | 保持离线能力，验证下载、删书、断网、重连不干扰前台。T06、T15 |
| G19 待测 | F09 有官方同机无动画绘制计数，F10 有历史排版对照。尚缺 v0.53 同设备、同屏幕设置下配对数据 | 单测通过不会自动证明真机体验相同。T13、T14、T16 |

### 两处容易混在一起的刷新

- **G13、G16 的评论数据。** [附近评论内容预取](../src/com/example/yuejie/ParagraphComments.java#L18) 可以在章内翻页时请求列表首屏。[打开段评](../src/com/example/yuejie/ParagraphComments.java#L146) 以段落起点选择目标，[关闭时](../src/com/example/yuejie/ParagraphComments.java#L196) 清理面板并更新任务标识。验收“阅读中零气泡更新”时要单列列表、图片与修订请求。同时核对快速切段时旧列表不会盖住新段。
- **G14、G16 的设置。** 阅读狗更换[纸色](../src/com/example/yuejie/ReaderActivity.java#L363)会刷新画面，[切换翻页模式](../src/com/example/yuejie/ReaderActivity.java#L424)会更新渲染方式，[字体和行距等变化](../src/com/example/yuejie/ReaderActivity.java#L353)才需要重排。测试要分别统计画面重绘和实际分页，不能将一次重绘等同于正文跳动。

## 决策顺序

先处理 G01–G06，防止当前已经读到的内容被时效、旧任务或目录变动否决。再用 G07–G13 的分段计时定位冷开与预取瓶颈。最后按 G14–G19 的差异决定是否调整动画、字体与设备路径。未验证前不改变首次等待时限，不统一扩大缓存，不改跨设备同步协议。
