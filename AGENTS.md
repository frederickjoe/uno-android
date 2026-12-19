# AGENTS.md

本文件给后续维护这个 UNO Android 项目的开发者 / AI Agent。

## 1. 项目速览

- 纯离线 UNO：1 名真人 + 1~11 个机器人，2~12 人圆桌；支持经典与毫不留情（Show'em No Mercy）两种模式；支持 WiFi Direct 面对面联机。
- Kotlin + Jetpack Compose + Material3，单 Activity，竖屏。
- 包名 `com.hfq.uno`，`minSdk 24` / `targetSdk 35` / `compileSdk 35`。
- 没有 `gradlew` wrapper，使用本机 Gradle 8.9。
- 联机不需要路由器/互联网；TCP 端口 `48232`，DNS-SD 服务类型 `_uno._tcp.`。

## 2. 构建

```bash
export JAVA_HOME=<JDK 17>
export ANDROID_HOME=<Android SDK>
export GRADLE=<Gradle 8.9>
export BUILD_TOOLS=$ANDROID_HOME/build-tools/35.0.0

cd <项目根目录>
$GRADLE -p . testDebugUnitTest --console=plain
$GRADLE -p . assembleDebug --console=plain
$GRADLE -p . assembleRelease --console=plain
```

不要用 `| tail` 吞掉 Gradle 退出码；用日志文件再 grep `BUILD SUCCESSFUL`。

当前单元测试 119 个，覆盖牌堆、出牌规则、UNO 抢喊、+4 挑战（含挑战期间手牌锁定）、机器人自博弈、快照脱敏、抢喊保护期快照、回合倒计时快照、TCP 协议（多客人连接按座位路由消息与单发快照）、快照到 UI 的映射、飞牌/换牌动画、摸牌牌堆数递减与回洗跳变，串行主循环的等待点推导与回合计时策略（`GameFlowTest`：终局/真人/机器人/挑战/7 换牌/轮盘/机器人 Choice 不计时，同座位恢复冻结剩余、换人/换局满额；`GameViewModelTest`：抢 UNO 罚抽动画期间真人计时冻结、播完恢复且耗时不计入回合），No Mercy 牌堆/罚抽链/彩色 +4 颜色匹配/7 换牌（含最后一张 7 直接获胜）/颜色轮盘/25 张淘汰/淘汰手牌回洗/回洗后牌堆计数恢复/换牌与轮盘待选时手牌锁定，联机场景下的引擎正确性（多真人座位越权操作被拒、各视角快照隔离、7 换牌 / 颜色轮盘 / +4 挑战 / 罚抽链 / UNO 抢喊、断线座位机器人接管、下一局起始座位轮换和状态重置），以及房主/客人共用的快照+动画投影显示合成（`TableDisplayTest`：出牌不再二次扣牌/飞行中保留旧顶牌/重复牌摸牌顺序/自摸淘汰 `outHand`/回合结束面板等动画播完/0 传牌与 7 换牌换牌前状态与落地/换牌途中抢 UNO 罚抽；`GuestMultiplayerSimTest`：真引擎当房主下发脱敏快照、用 `ui/TableDisplay.kt` 逐帧推进动画——UNO 按钮不随被抢喊/罚抽的显示张数闪现、喊 UNO 后按钮消失、+4 挑战失败罚抽逐张摸牌并解锁、25 张淘汰逐张摸牌、回合结束结算面板等飞牌播完才出现、掉队加速倍率单调）。

## 3. 关键不变量

1. **房主权威**：`GameViewModel` 跑引擎；`GuestViewModel` 不跑规则，只映射快照。
2. **脱敏快照**：`UnoEngine.snapshot(viewerSeat)` 只给收件人自己的手牌；其他人的手牌只有张数；牌堆内容不下发；`sourceHadMatchingColor` 永不下发。
3. **UNO 抢喊**：`hand.size == 1 && !calledUno` 时进入可抢喊状态。自己的 UNO 按钮在屏幕中央；别人的整个头像框变红、盖半透明 UNO 水印，整块可点抢喊（没有额外小按钮和感叹号）。**中央按钮的显隐只认快照/引擎的原始状态（`GameUi.myUnoRequired`：count==1 && !calledUno && !out），绝不读被摸牌动画逐张调整过的显示张数——被抢喊/罚抽后显示张数经过 1 时按钮会闪现甚至卡住。**房主和客人都从快照解析 `myUnoRequired`，动画投影只改显示张数，绝不反推按钮状态。**联机时房主用 `catchableSeats` 控制变红时机：本人 UNO 按钮先出现，100ms 后才把该座位写进快照的 `catchable`，别人才能点；保护期内抢喊请求会被忽略。** 抢喊成功目标抽 2；**被抢或本人喊出 UNO 后要立即刷新并广播一次，红色状态立刻消失，不能等罚抽/出牌飞行动画结束。**按钮和红色抢喊状态都不受飞牌动画影响，不会跟着动画闪烁；动画期间点自己的 UNO 或抢喊都立即生效（只改状态、不打断动画），抢喊产生的罚抽飞牌追加到当前动画队列后面继续播。
4. **最后一张必须喊 UNO**：`playCard` 在 `hand.size == 1 && !calledUno` 时返回 `MUST_CALL_UNO`。
5. **+4 挑战**：出 +4 后 `challenge != null`，牌局暂停；`challenge.penalty` 是累计罚抽（普通 +4 为 4，叠在 +2 链上为链总值 + 4）。接受则目标抽 `penalty`、挑战成功让出牌者抽 `penalty`、挑战失败目标抽 `penalty + 2`。超时按接受处理。挑战期间所有手牌都不可选且压暗（`UnoEngine.snapshot` 在 challenge / 7 换牌 / 颜色轮盘 / 非对局中下发空 `playable`，`GameUiSnapshot` 有 `playable` 字段时不再本地回退重算，`GameScreen` 只在 `isMyTurn` 时才把 `playable` 传给手牌并清掉之前的选中项）；即使手里有和 +4 选色相同的牌也不能出牌，必须先接受或挑战。**收到 +4 的目标不再看到 modal：接受/挑战按钮放进手牌下方 44dp 的固定动作区（和颜色轮盘选色同一位置），手牌和牌桌都不被遮挡；中央黄色状态文字说明「X 对你打出了 +4」，其他玩家看到「等待 X 决定是否挑战 +4…」的黄色状态文字（不再弹方框）。客人点完接受/挑战后本地用 `awaitingChallengeAck` 锁住操作（动作区整排不渲染），收到一份**更新的**房主快照就解除并交给飞牌队列；上行可能被房主当过期动作丢弃且不会回任何快照，不能把界面锁到下一次有人行动。**
6. **两人局反转 = 禁止**：`direction` 反转后当前玩家继续出牌。
7. **座位重映射**：等待室客人退出会留连接座位空号；开局时 `MultiplayerController` 把游戏座位压紧成 0..n，`connectionSeat` 只用于 TCP 发送。
8. **圆桌布局**：牌桌是 `TableShape` 画出的真正椭圆，外圈木质包边 + 绿色台呢；`GameScreen.SeatRing` 把最多 12 个玩家按同一椭圆角度排开，座位环向内缩 13dp（正好到木边与台呢交界），四周离桌边距离一致；自己固定在正下方；所有人数统一使用同一套小尺寸座位卡（54x56dp，即原 10 人桌的大小），不随人数放大缩小，这样 2 人局和 12 人局的头像框尺寸一致。获胜数不再写进头像框内部（会把框撑高），而是用右上角圆润的金色五角星 badge `WinsBadge` 展示（白色数字居中），不参与框的高度计算。**“已淘汰”/“离线”标记直接盖在头像上，不再在头像框下面多占一行，所有头像框高度始终一致。“已淘汰”是仿德州扑克的红色中空印章 `EliminatedStamp`：1.5dp 描边 + 做旧缺口 + 微微倾斜，出现时从 1.9 倍压到 0.9 再回弹到 1.0（盖章动效），头像同时压暗到 0.5。**
9. **喊 UNO / 抢喊特效**：`GameUi.unoBurstId` / `unoBurstSeat` / `unoBurstCatch` 由房主（新 `UnoCalled` / `UnoCaught` 事件）和客人（新增事件流）驱动；`GameScreen.UnoCallBurst` 从事件座位中心飞向桌子中心，约 1.1 秒内放大 0.26→1.52 倍。喊 UNO 是金红色 `UNO!`；抢喊从抢喊者座位飞出，用青蓝色 `抢到了！/GOTCHA!`。两者都叠三层文字（外发光、白色轮廓、渐变填充），并绘制光芒、冲击波、双光环和彩纸。整层没有 `pointerInput`，不拦截任何点击；调试包可用 `adb shell am broadcast -a com.hfq.uno.DEBUG_UNO_BURST [--ei seat N] [--ez catch true]` 单独重播特效。
10. **飞牌动画阻塞**：房主和客人共用 `ui/TableDisplay.kt`：`base` 永远是最新快照（引擎最终态），按 `eventTotal` 增量重放事件得到 `CardFlightUi` 队列，`ui` 是「base + 动画进度投影」的结果；播放期间 `GameUi.animating=true`。房主侧动画只由串行主循环的 `playQueuedFlights()` 播放（见不变量 16）：动画期间的本地/远端动作排进命令队列，等动画播完、轮到该座位时再落账；回合计时在动作落账瞬间冻结，动画期间不倒数。出牌在 B1 快照到达的瞬间就已从权威手牌/张数移除（不再做二次 `applyVisual*` 增量）。桌面顶牌由 `TableDisplay` 按 PLAY 波次逐张投影：飞行中保持这张牌之前的顶牌，PLAY 波落地时把 `heldTopCard` 更新为打出的牌；即使下一份快照已经带着后续顶牌到达（客人端排队/跳牌时），桌面也不会提前跳到未来那张牌，`GameScreen` 直接显示 `ui.topCard`。动作起飞后 B1 快照里的 `currentSeat` 已经切到下一位，但 `TableDisplay` 用 `heldTurnSeat` 把座位高亮框留在刚刚行动/正在出牌者身上，等整段动画（含 0/7 换牌）播完才切换高亮。牌堆下方的状态文字+最新日志用 `GameUi.tableText`（`TableTextUi`）投影：动画期间保持上一帧快照，整段动画播完（`finishPlayback`）才切到最新状态和日志；中央牌堆下方的文字必须读 `ui.tableText`，不要直接读 base 的 `currentSeat`/`challenge`/`pendingDraw`/`log`。其余界面状态也按整段动画提交：`PlayerUi.out`（淘汰印章等整段动画播完才出现；本次动画中刚淘汰的玩家张数随飞牌落地从旧张数上涨到 25，播完才变 0+印章）、`PlayerUi.roundWins`（获胜徽章与终局面板同时更新）、`direction`（方向文字和辉光转向）、`currentColor`（普通/万能出牌等变色等牌落地；颜色轮盘选色结果例外，立即切换背景和辉光）、弃同色的多张扣牌（只先移出打出的功能牌，同色副牌等落地再消失）都在动画期间冻结、`finishPlayback` 后提交；手牌可出牌发光/选中、+4 挑战按钮与手牌压暗、7 换牌头像选择、颜色轮盘选色按钮都由 `animating` 门控，等飞牌播完才出现/可点（选完目标/颜色仍立即收起面板）。UNO 按钮/抢喊红框/特效、离线标记、错误 toast 保持立即更新。`catchJobs` / `botCallJobs` / `unoSafeJobs` / `catchArmJobs` 由 `scheduleUnoTimers()` 统一管理（`refresh()` 会调它）；这些协程只改 UNO 状态并做 B3 快照（同一套投影保障正在播的动画不被最终态覆盖），抢喊产生的罚抽事件经快照增量追加到显示队列尾部，等主循环/客人飞行循环顺着播完。出牌飞行过程中卡片从 46x68dp 逐渐放大到顶牌的 66x96dp，落点用 `CenterTable` 量出的牌堆/顶牌真实中心（`positionInRoot`）反推，结束时和顶牌完全重合；摸牌/罚抽落到座位上时最后 38% 的时间线性渐隐（透明度不能用带缓动的飞行进度算，末尾会跳），且 alpha 必须加在每个子元素上——给整层加 alpha 会生成和布局同尺寸的离屏层，把叠放牌背和「×N」角标向右/向上探出的部分裁掉。**0 传牌 / 7 换牌用 `FlightKind.SWAP`：直接搬头像框里的迷你手牌（12x16dp 牌背叠放，和 `CardCountStack` 同一套画法），从源座位头像框里那叠迷你手牌的真实中心（`onGloballyPositioned` 量出）直线飞到目标座位的同一位置，约 860ms，不做渐隐；起飞瞬间源座位的迷你手牌清零、但空槽保留原高度（`CardCountStack` 零张时也占 16dp），所以头像框不会突然变扁。0 传牌时所有玩家的换牌合成一波同时飞，7 换牌两叠同时飞；`GameUi.flights` 是并发波次列表，不再只显示一张。换牌投影：换牌落地前保留换牌前张数（0 牌 PLAY 波期间仍是旧手牌/旧张数，触发传牌的 0 已从手牌移除），SWAP 波飞行中源座位清 0，落地才切到快照最终张数和手牌；自己涉及换牌时旧手牌保留到 SWAP 落地，期间抢 UNO 罚抽只藏新手牌尾部新增的牌。** 一次摸多张时牌堆数字在每张起飞时 -1，目标座位的迷你手牌在每张落地时 +1，自己摸牌时底部的大牌手牌也逐张补上（`pendingMyDraws` 把快照里新摸到的牌从手牌尾部藏起来，重复牌也不打乱旧牌顺序，每张落地再放一张）；牌堆/张数的显示用 `visualDeckCount` / `pendingLands` 先扣后放，摸完后队列清空自动对齐真实快照；**显示已经到 0 但还有牌要飞时，说明引擎中途回洗过，牌堆数字直接跳到 `nextDeckCount()` 算出的新牌堆数（最终牌堆数 + 后面还要摸的张数）再继续递减，不会一直停在 0。**牌桌中央的状态文字固定两行高度、宽度收在左右座位卡之间（190dp，12 人局两侧牌位间距约 204dp）；座位环先画、中央牌桌后画，黄色提示文字永远在最上层，不会被迷你手牌挡住；摸牌的飞牌层单独画在中央牌桌下面（出牌/换牌仍在上面），罚抽很多张时逐张飞向自己的牌也不会盖住提示文字，文字本身再带一层阴影，下面是永远保留一行日志的高度（没日志时放一个空格），否则第一张牌打出、长文案换行、日志出现的瞬间整排牌会被顶上去。**客人端飞牌队列必须能主动追平牌桌节奏：牌桌输出动作的节奏略快于动画时长（出牌 620ms、摸牌 520ms），队列只增不减时客人端会永久落后——座位张数被 `pendingLands` 扣成 0、`animating` 常驻导致出牌/摸牌按钮整排不渲染、轮到客人只能等超时，罚抽/摸牌动画要十几秒后才补播。`GuestViewModel.startFlightJob` 只在队列里已经排进下一份快照批次的飞牌（真正掉队）时按 `guestFlightPace(积压)` 压缩本波时长（10+ 张 ×0.14，最低 60ms/张）；同一份快照里的多张罚抽、0 传牌的 PLAY+SWAP 波属于同一批，保持和房主同速，不能当成积压。压缩时会把同一时长写进 `CardFlightUi.durationMs` 覆盖 `CardFlightTiming.durationMs`，保证 `CardFlight` 的 Compose 动画时长和 `delay` 一致，不会出现 delay 结束卡片还飞在半路就被清掉。**`startFlightJob` 必须用 `if (flightJob?.isActive == true) return` + `CoroutineStart.LAZY` 先赋值再 `start()`：`Dispatchers.Main.immediate` 会让协程体在 `launch` 返回前同步跑完，体内收尾的 `flightJob = null` 会被外层赋值覆盖成一个已完成的 Job——之后所有快照都以为“动画还在播”直接跳过，队列只增不减、`animating` 常驻 false、自己摸到的牌永远藏在 `pendingMyDraws` 里（手牌看起来空了、摸牌没反应）。** **播放出牌动画时桌面中央必须保留上一张顶牌**：由 `TableDisplay` 的 `heldTopCard` 按每个 PLAY 波次投影，飞行期间显示旧顶牌，落地才换成新顶牌；快照只下发当前顶牌，`prevTop`/`previousTopCard` 已从协议和 `GameUi` 删除（别再往回加：客人端队列里已经有下一张牌的快照时，`prevTop` 会提前变成当前飞行牌导致桌面顶牌跳变）。**
11. **手牌堆叠**：手牌按 `step` 横向偏移叠放，只露出左侧一条；`UnoCardFace` 左上角始终画白色小牌值，保证堆叠时仍能识别。**每张至少露出 `MIN_HAND_STEP`（21dp），牌再多也不再继续压紧；整排宽度超出屏幕后可以左右滑动，选中的牌会自动滚回可视区域。** 其他玩家的牌数也用缩小的牌背叠放显示（`CardCountStack`），不再显示「x 张牌」文字；牌背按真实牌背缩小绘制（白边+深色底+红圈+UNO），只有最上面一张画完整图案，下面几张只露白边；剩一张时牌背带金边。**牌背的白边宽度（0.055w）、红色斜椭圆的尺寸和角度（-56°、1.22w×0.50h）都和正面一致；`UNO` 字标倾斜 -32°。头像框里的小牌背（`compact=true`）椭圆按 0.98w×0.42h 收小，不然 14dp 宽会糊成一整块红。主界面 logo 和启动图标复用整牌背几何。**
12. **牌桌日志**：`GameViewModel` / `GuestViewModel` 维护跨局 `sessionLog`，`GameScreen.ActionLogPanel` 在左上角以半透明黑色浮层展示，收起时只留标题，展开后自动滚到最后一行。
13. **叠牌规则**：`+2` 不再立即结算，而是 `pendingDraw += 2` 并把回合交给下家；下家可以出任意颜色的 `+2`（继续累加）或 `+4`（结束链条并进入挑战），否则 `drawCard` 摸走 `pendingDraw` 张并被跳过。`playableIndices` 在 `pendingDraw > 0` 时只返回 +2/+4，非罚抽牌不可出。机器人由 `UnoBot.decide` 里的罚抽分支处理。
14. **联机回合倒计时**：仅联机模式生效；创建房间时可设 5～60 秒（步长 5，默认 10）。房主用 `clock()`（生产 = `SystemClock.elapsedRealtime()`，单测可注入）权威计时，把 `turnRemainingMs` 和 `config.turnSeconds` 写进快照；客人按快照里的剩余毫秒本地逐帧播放，不额外轮询。当前座位的头像框金色描边就是进度弧，随时间逆时针缩短，底下保留淡金底轨。**计时是冻结语义：轮到可行动真人时起表（满额），玩家的动作一落账就冻结，B1 快照里 `turnRemainingMs = -1`，客人的进度弧立刻消失；动画期间、机器人回合、+4 挑战、7 换牌/轮盘（他人选择中）、终局都不倒数。下一个可行动真人重新起表（满额），只有同一座位连续操作（摸牌后还是自己、两人局反转）才恢复冻结前的剩余。** 超时由房主自动打出第一张能出的牌（万能牌按手牌里最多的颜色选色，最后一张会先自动喊 UNO）；一张都出不了就摸一张：经典模式摸到能出的牌也直接打出或过牌结束回合，No Mercy 摸到能出的牌后必须立刻替玩家打出（passAfterDraw 在 No Mercy 必失败，不接住会让该座位停在必打状态、主循环整桌卡死）。No Mercy 的 7 换牌 / 颜色轮盘超时也会自动选（换牌选手牌最少的未淘汰对手，轮盘随机色）。+4 挑战期间暂停倒计时，交给挑战的 18 秒超时处理。**房主在飞行动画期间收到客人的出牌/摸牌/过牌/挑战应答不能静默丢弃：统一排进命令队列，等动画播完、轮到该座位时落账并重新校验；`seq` 过期的重复动作直接丢弃，不会误打到下一回合的牌。**

15. **毫不留情（Show'em No Mercy）**：`GameMode.NO_MERCY` 使用 168 张牌（80 数字 + 48 彩色功能 + 16 彩色 +4/跳过所有人 + 24 万能）。罚抽链只能接面值不小于 `pendingDrawValue` 的抽牌牌（+2/+4/+6/+10/万能反转 +4），且彩色 +4 仍按颜色牌匹配——接 +2 时必须同色，不能当万能牌跨色使用；同牌型（+2 接 +2、+4 接 +4）可以跨色，万能抽牌牌不受颜色限制；抽不到能出的牌要一直摸到能出并立刻打出；25 张淘汰，剩最后一人获胜；被淘汰玩家的手牌先扣进 `setAsidePile`，牌堆摸空时和弃牌一起洗回牌堆。牌堆摸空时保留弃牌堆顶牌，其余弃牌（和扣下的淘汰手牌）洗回牌堆。7 换牌是强制的（官方规则 MUST，不能选择不换；出牌者必须选一名未淘汰的对手交换整手牌，选自己非法），只有 7 是最后一张时直接获胜、不再换牌；0 传牌、弃同色、跳过所有人、颜色轮盘由引擎产生对应 `UnoEvent`，7/轮盘的选择通过 `swap`/`roulette` 协议上行。颜色轮盘选完颜色后，B1 快照里的 `currentColor` 已经是新颜色，投影直接保留它，辉光和背景立即变化，不等翻出的牌飞完才刷新。机器人由 `UnoBot.isBadMercyPlay` 在换牌会亏时避开 7（改摸牌），真打出 7 时选手牌最少的对手。两人局万能反转 +4 的罚抽回到自己，仍可继续叠回去。**7 换牌 / 颜色轮盘是串行主循环里的 `Choice` 等待点：选择命令在 7/轮盘那张牌自己的动画播完后才落账（`finishAction` 播完动画后从引擎状态重新推导等待点），选完立刻收起面板，换牌/翻出的牌由同一批 `finishAction` 飞牌逐张播放；喊 UNO / 抢喊是唯一允许的异步中断，动画期间点也立即结算（`refresh()` 摄取 B3 快照，罚抽事件追加到显示队列尾部）。**颜色轮盘选色时不弹底部大面板：四个颜色按钮直接放进手牌下方 44dp 的固定动作区（和播放/摸牌同一行），手牌不可选（`playable` 为空）但保持明亮不压暗（便于看清颜色）、牌桌不被遮挡，中央黄色提示显示「颜色轮盘：选一个颜色」；等别人选时也用同一条黄色状态文字显示「等待 X 选择颜色 / 选择换牌对象」，不再弹方框面板。** 万能牌换色也不弹 modal：选好万能牌点「出牌」后，四个颜色按钮同样出现在手牌下方动作区，中央提示「选择颜色」，重新点任意手牌可取消待选颜色；再次点击已选中的牌会取消选中（不区分是否万能牌）。** **No Mercy 自己摸牌摸到 25 张被淘汰时，引擎已把整手牌扣进 `setAsidePile` 并清空 `hand`，所以快照只给本人附一份 `outHand`；房主和客人共用 `TableDisplay` 把 `outHand` 当逐张摸牌动画的大手牌基线（否则大手牌会停在摸牌前或突然清空），动画播完后再清空。**收到 roundOver 的快照时，若摸牌/出牌/换牌动画还在排队，投影先把 `roundOver` 压住，等飞牌队列播完才让全屏结算面板出现，否则面板会直接盖住回合结束的收尾动画（如淘汰前的逐张摸牌）。**所有一次摸多张的路径（罚抽、+4 挑战、颜色轮盘）都逐张检查 25 张上限，一旦达到 25 张立刻停止、不再摸剩下的牌，`Drew` / `RouletteResult` 的 `count` 是实际摸到的张数且扣牌恰好 25 张。** 7 换牌直接点击合法对手的头像框选择目标（金色描边高亮、不可选自己和已淘汰玩家），头像框迷你手牌正上方叠一枚金色圆形张数徽章（不挤占牌堆宽度），不再弹底部列表；中央黄色提示「7 换牌：点击玩家头像交换手牌」。No Mercy 牌面用 `LocalNoMercy` 切换：彩面压暗、四角暗角、外框和斜椭圆改黑，只有万能牌中间的白色斜椭圆保持白色；7/0 的小数字下面还有官方特殊角标（7 是左右分开的双向箭头，0 是两段圆弧 + 箭头的传牌图标，右下角旋转 180° 重复一次）；牌背是黑框暗红底、黄色 UNO 下方加白字黑边 NO MERCY。**

16. **串行主循环（房主权威）**：`GameViewModel` 只用一条协程 `runMatchLoop` 表达 UNO 的串行规则。等待点由引擎状态纯函数推导（`GameFlow.kt` 的 `WaitState` / `nextWaitState`：终局 > 挑战 > 7 换牌/轮盘 > 真人/机器人；`timedSeatFor` 只给真人回合/真人 Choice 计时，机器人 Choice 不计时），所有动作（本机点击、客人上行、超时代打、断线接管、下一局）都排进同一个 `commands` Channel，落到对应等待点时再用引擎校验。一个动作 = `finishAction`：冻结回合计时 → B1 `refresh()`（快照摄取进 `TableDisplay`，事件自动转成飞牌队列）并广播（带 `seq`）→ 串行播完显示队列（UNO 中断追加的罚抽接在队尾，换牌所有连续 SWAP 合一波）→ 起下一回合计时 → B2 `refresh()` 广播。抢 UNO / 喊 UNO / 自动安全是唯一允许的异步中断：改引擎状态后立刻 `refresh()` 做 B3 广播（投影保证动画正在显示的牌堆/张数/手牌不被最终态覆盖）；抢喊若冻结了真人计时，B3 下发 `turnRemainingMs=-1`，主循环进入下一个等待点前先播完队尾罚抽，再恢复冻结剩余并补一次广播。机器人/超时代打的动作都会校验 `ActionResult`，失败不广播空转并尝试自动代打兜底；机器人喊 UNO 也走同一条 `refresh()`（只多一个 UnoCalled 事件、没有飞牌）。客人每条上行动作都带它看到的那份快照的 `seq`，房主只接受 `seq >= 本回合 B1 的 seq`：上一状态里点出来的重复/迟到动作直接丢弃，不会误打到下一回合的牌。广播出口 `HostLink` 可注入——生产是 `MultiplayerController` 的单条出站队列（快照在主线程同步生成、按 FIFO 送达，不在 IO 线程读引擎），`HostSimulatorTest` 用真 `GameViewModel` 当房主（座位 0 换机器人）+ 真 `UnoServer`，与线上同一份编排。

## 4. 代码地图

| 文件 | 职责 |
|---|---|
| `engine/Cards.kt` | 牌、经典/No Mercy 牌堆、出牌合法性、罚抽牌判定 |
| `engine/UnoEngine.kt` | 状态机、UNO、+4、发牌、快照 |
| `engine/UnoBot.kt` | 机器人出牌、抢喊、挑战概率 |
| `net/WifiDirectController.kt` | WiFi Direct 建组、DNS-SD 广播/搜索 |
| `net/Protocol.kt` | 一行 JSON 协议 |
| `net/UnoServer.kt` | 房主 TCP 服务 |
| `net/UnoClient.kt` | 客人 TCP 连接 |
| `net/MultiplayerController.kt` | 房间/等待室/座位映射/单条出站队列/动作路由 |
| `GameFlow.kt` | 串行主循环的等待点推导（`nextWaitState`）与回合计时策略（`turnClockMs`），纯函数可单测 |
| `GameViewModel.kt` | 串行主循环、命令队列、B1/B2/B3 广播、回合计时、飞牌动画、调试入口 |
| `GuestViewModel.kt` | 客人快照映射、飞牌队列（LAZY 启动 + 掉队加速）、上行操作（带 seq） |
| `ui/GameScreen.kt` | 圆桌座位、飞牌动画、堆叠手牌、可展开日志、UNO 按钮、挑战弹窗、终局面板 |
| `ui/CardFlight.kt` | 飞牌动画模型、方向、时长与事件映射 |
| `ui/UiState.kt` | `GameUi` 与快照解析 |
| `ui/TableDisplay.kt` | 房主/客人共用的快照+动画投影：事件增量→飞牌队列、`pendingLands`/`pendingMyDraws`/`pendingSwaps`/`visualDeckCount`、换牌旧手牌保留、`outHand` 淘汰基线、`roundOver` 压制；`GameViewModel`、`GuestViewModel` 和测试共用 |
| `ui/GameTexts.kt` | 日志/错误/难度/颜色文案 |
| `ui/RulesDialog.kt` | 大厅与游戏界面右上角问号按钮及多语言玩法说明弹窗 |
| `ui/CardView.kt` | 纯 Compose 牌面绘制 |

## 5. i18n

- 用户可见文案在 `res/values/strings.xml`（英文）与 `res/values-zh/strings.xml`（中文）。
- Compose 用 `stringResource`；非 Compose 代码用 `i18n/tr(R.string.xxx, args...)`。
- 引擎不拼用户文案，只产出 `UnoEvent`；日志由 `ui/GameTexts.kt` 本地化。
- 新增 `R.string` 时两种语言都要补。
- 可选头像池在 `i18n/PlayerNames.kt` 的 `avatarChoices`（60 个单码点 emoji，避免联机 `take(8)` 截断 ZWJ 组合）；大厅用 6 列可滚动弹窗选择，机器人头像用 `botAvatarPool`（24 个，以动物为主）。

## 6. 调试 / 真机检查

仅 debug 包注册以下广播：

```bash
adb shell am broadcast -a com.hfq.uno.DEBUG_ONE_BOT    # 让 1 号座位剩一张且不喊 UNO
adb shell am broadcast -a com.hfq.uno.DEBUG_ONE_SELF   # 让自己剩一张，屏幕中央出现 UNO
adb shell am broadcast -a com.hfq.uno.DEBUG_CHALLENGE  # 仅在经典模式强制进入 +4 挑战（按钮在手牌下方动作区；No Mercy 无挑战）
adb shell am broadcast -a com.hfq.uno.DEBUG_ROUND_OVER # 强制本局结束
adb shell am broadcast -a com.hfq.uno.DEBUG_WILD        # 把手牌换成 WILD 和 +4，检查万能牌样式
adb shell am broadcast -a com.hfq.uno.DEBUG_PENALTY [--ei total N]  # 强制自己接到罚抽链（默认 2），检查叠牌 UI 和逐张摸牌
adb shell am broadcast -a com.hfq.uno.DEBUG_UNO_BURST [--ei seat N] [--ez catch true]  # 重播喊 UNO / 抢喊特效
adb shell am broadcast -a com.hfq.uno.DEBUG_REMOTE_CATCH [--ei catcher 1] [--ei target 0]  # 模拟远端真人抢 UNO
adb shell am broadcast -a com.hfq.uno.DEBUG_BIG_HAND [--ei seat 0] [--ei count 18]  # 把手牌补到指定张数，检查堆叠与横向滑动
adb shell am broadcast -a com.hfq.uno.DEBUG_NO_MERCY   # 直接开一局 4 人 No Mercy
adb shell am broadcast -a com.hfq.uno.DEBUG_MERCY_HAND  # 发一套 No Mercy 新牌检查牌面
adb shell am broadcast -a com.hfq.uno.DEBUG_SWAP [--ei seat N]   # 强制 7 换牌选择面板（默认自己，seat 可指定别人检查等待文字）
adb shell am broadcast -a com.hfq.uno.DEBUG_ROULETTE [--ei seat N]  # 强制颜色轮盘选择（默认自己）
adb shell am broadcast -a com.hfq.uno.DEBUG_PASS        # 直接播一次 0 传牌，检查所有人迷你手牌同时飞
adb shell am broadcast -a com.hfq.uno.DEBUG_OUT [--ei seat N]  # 直接淘汰某个座位，检查头像上的淘汰标记
adb shell am broadcast -a com.hfq.uno.DEBUG_DECK [--ei count N]  # 把牌堆削减到 N 张，检查摸空回洗和牌堆数字
```

联机联调（本机模拟房主 + 真机客人，不需要 WiFi Direct）：

```bash
# 1) 真机装 debug 包，端口转发到本机（设备 127.0.0.1:48232 → 本机 48232）
adb reverse tcp:48232 tcp:48232
# 2) 后台跑模拟房主：真 UnoEngine + 真 Protocol + 真 UnoServer，4 人经典局，
#    座位 1 给真机客人，其余机器人代打，回合倒计时/挑战超时/操作结算结果
#    全部记到 /tmp/opencode/host-sim.log，模拟器最多跑 20 分钟
UNO_HOST_SIM=1 gradle testDebugUnitTest --tests "com.hfq.uno.HostSimulatorTest"
# 3) App 里进联机界面后广播直连（绕过 WiFi Direct / 服务发现）
adb shell am broadcast -a com.hfq.uno.DEBUG_CONNECT_GUEST [--es host 127.0.0.1]
```

`HostSimulatorTest` 平时默认跳过（只有设了 `UNO_HOST_SIM=1` 才跑），不影响正常单测。它直接 new 真 `GameViewModel`（注入 `clock` / `HostLink` / 单线程 scope，`hostSeatIsBot = true`）当房主：座位 0 是机器人，座位 1 给真机客人，座位 2/3 机器人，4 人经典局、回合 10 秒——和线上跑同一份串行编排，不再手写一套房主循环。日志 `/tmp/opencode/host-sim.log` 每条快照一行摘要：`seq=` 快照序号、`cur=` 当前座位、`hand(seat1)=` 客人手牌数、`counts=[s0:5,s1:6,...]` 各家张数、`deck=` 牌堆、`pending=` 罚抽链、`swap/roulette=` 待选座位、`challenge=` 是否在挑战、`timer=` 剩余毫秒（-1 = 动画/机器人/挑战期间冻结）。`<- t=play {...}` 是客人上行动作。客人动作没生效时先看它的 `seq` 是否小于当前 B1 的序号（过期动作会被丢弃）。

界面状态用 `uiautomator dump` + 文本找 bounds，不要硬编码旧坐标。

## 7. 已知取舍

- 不落盘牌局；进程重启回大厅。
- 挑战超时 18 秒、UNO 抢喊窗口 6.5 秒，均由房主计时并广播结果。
- 回合倒计时只在等真人动作时走：动作落账即冻结，动画/机器人/挑战/选择他人/终局都不倒数。
- 机器人动作间隔由 `UnoBot.thinkDelayMs()` 决定：轻松/标准 0.5s±0.2s，高手 0.4s±0.15s；不随人数变化。
- 客人点「下一局」会请求房主开新局。
- 机器人接管断线客人座位，不弹额外提示。
