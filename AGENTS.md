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

当前单元测试 91 个，覆盖牌堆、出牌规则、UNO 抢喊、+4 挑战（含挑战期间手牌锁定）、机器人自博弈、快照脱敏、抢喊保护期快照、回合倒计时快照、TCP 协议（多客人连接按座位路由消息与单发快照）、快照到 UI 的映射、飞牌/换牌动画、摸牌牌堆数递减与回洗跳变，No Mercy 牌堆/罚抽链/彩色 +4 颜色匹配/7 换牌（含最后一张 7 直接获胜）/颜色轮盘/25 张淘汰/淘汰手牌回洗/回洗后牌堆计数恢复/换牌与轮盘待选时手牌锁定，联机场景下的引擎正确性（多真人座位越权操作被拒、各视角快照隔离、7 换牌 / 颜色轮盘 / +4 挑战 / 罚抽链 / UNO 抢喊、断线座位机器人接管、下一局起始座位轮换和状态重置），以及联机客人端显示合成（`GuestMultiplayerSimTest`：真引擎当房主下发脱敏快照、用 `ui/GuestDisplay.kt` 纯函数逐帧推进动画——UNO 按钮不随被抢喊/罚抽的显示张数闪现、喊 UNO 后按钮消失、+4 挑战失败罚抽逐张摸牌并解锁、25 张淘汰逐张摸牌、回合结束结算面板等飞牌播完才出现、掉队加速倍率单调）。

## 3. 关键不变量

1. **房主权威**：`GameViewModel` 跑引擎；`GuestViewModel` 不跑规则，只映射快照。
2. **脱敏快照**：`UnoEngine.snapshot(viewerSeat)` 只给收件人自己的手牌；其他人的手牌只有张数；牌堆内容不下发；`sourceHadMatchingColor` 永不下发。
3. **UNO 抢喊**：`hand.size == 1 && !calledUno` 时进入可抢喊状态。自己的 UNO 按钮在屏幕中央；别人的整个头像框变红、盖半透明 UNO 水印，整块可点抢喊（没有额外小按钮和感叹号）。**中央按钮的显隐只认快照/引擎的原始状态（`GameUi.myUnoRequired`：count==1 && !calledUno && !out），绝不读被摸牌动画逐张调整过的显示张数——被抢喊/罚抽后显示张数经过 1 时按钮会闪现甚至卡住。**房主在 `applyVisualPlay`/`applyVisualDrawStart`/`applyVisualDrawLand` 里用 `engineNeedsUnoCall()` 即时刷新；客人从快照解析。**联机时房主用 `catchableSeats` 控制变红时机：本人 UNO 按钮先出现，100ms 后才把该座位写进快照的 `catchable`，别人才能点；保护期内抢喊请求会被忽略。** 抢喊成功目标抽 2；**被抢或本人喊出 UNO 后要立即刷新并广播一次，红色状态立刻消失，不能等罚抽/出牌飞行动画结束。**按钮和红色抢喊状态都不受飞牌动画影响，不会跟着动画闪烁；动画期间点自己的 UNO 或抢喊都立即生效（只改状态、不打断动画），抢喊产生的罚抽飞牌追加到当前动画队列后面继续播。
4. **最后一张必须喊 UNO**：`playCard` 在 `hand.size == 1 && !calledUno` 时返回 `MUST_CALL_UNO`。
5. **+4 挑战**：出 +4 后 `challenge != null`，牌局暂停；`challenge.penalty` 是累计罚抽（普通 +4 为 4，叠在 +2 链上为链总值 + 4）。接受则目标抽 `penalty`、挑战成功让出牌者抽 `penalty`、挑战失败目标抽 `penalty + 2`。超时按接受处理。挑战期间所有手牌都不可选且压暗（`UnoEngine.snapshot` 在 challenge / 7 换牌 / 颜色轮盘 / 非对局中下发空 `playable`，`GameUiSnapshot` 有 `playable` 字段时不再本地回退重算，`GameScreen` 只在 `isMyTurn` 时才把 `playable` 传给手牌并清掉之前的选中项）；即使手里有和 +4 选色相同的牌也不能出牌，必须先接受或挑战。**收到 +4 的目标不再看到 modal：接受/挑战按钮放进手牌下方 44dp 的固定动作区（和颜色轮盘选色同一位置），手牌和牌桌都不被遮挡；中央黄色状态文字说明「X 对你打出了 +4」，其他玩家看到「等待 X 决定是否挑战 +4…」的黄色状态文字（不再弹方框）。**
6. **两人局反转 = 禁止**：`direction` 反转后当前玩家继续出牌。
7. **座位重映射**：等待室客人退出会留连接座位空号；开局时 `MultiplayerController` 把游戏座位压紧成 0..n，`connectionSeat` 只用于 TCP 发送。
8. **圆桌布局**：牌桌是 `TableShape` 画出的真正椭圆，外圈木质包边 + 绿色台呢；`GameScreen.SeatRing` 把最多 12 个玩家按同一椭圆角度排开，座位环向内缩 13dp（正好到木边与台呢交界），四周离桌边距离一致；自己固定在正下方；所有人数统一使用同一套小尺寸座位卡（54x56dp，即原 10 人桌的大小），不随人数放大缩小，这样 2 人局和 12 人局的头像框尺寸一致。获胜数不再写进头像框内部（会把框撑高），而是用右上角圆润的金色五角星 badge `WinsBadge` 展示（白色数字居中），不参与框的高度计算。**“已淘汰”/“离线”标记直接盖在头像上，不再在头像框下面多占一行，所有头像框高度始终一致。“已淘汰”是仿德州扑克的红色中空印章 `EliminatedStamp`：1.5dp 描边 + 做旧缺口 + 微微倾斜，出现时从 1.9 倍压到 0.9 再回弹到 1.0（盖章动效），头像同时压暗到 0.5。**
9. **喊 UNO / 抢喊特效**：`GameUi.unoBurstId` / `unoBurstSeat` / `unoBurstCatch` 由房主（新 `UnoCalled` / `UnoCaught` 事件）和客人（新增事件流）驱动；`GameScreen.UnoCallBurst` 从事件座位中心飞向桌子中心，约 1.1 秒内放大 0.26→1.52 倍。喊 UNO 是金红色 `UNO!`；抢喊从抢喊者座位飞出，用青蓝色 `抢到了！/GOTCHA!`。两者都叠三层文字（外发光、白色轮廓、渐变填充），并绘制光芒、冲击波、双光环和彩纸。整层没有 `pointerInput`，不拦截任何点击；调试包可用 `adb shell am broadcast -a com.hfq.uno.DEBUG_UNO_BURST [--ei seat N] [--ez catch true]` 单独重播特效。
10. **飞牌动画阻塞**：`GameViewModel.playFlights` / `GuestViewModel` 队列按顺序播放 `CardFlightUi`；播放期间 `GameUi.animating=true`，本地/远程操作被忽略，机器人 `drive()` 和 UNO/挑战计时器都会等待动画结束。出牌起飞的瞬间必须用 `applyVisualPlay` 从手牌和座位张数里移除该牌，不能“飞出去的同时还留在手里”。在 `catchJobs` / `botCallJobs` / `unoSafeJobs` 这类会被 `scheduleTimers()` 清理的协程里调用 `refresh()` 前，要先把当前座位从对应表里移除，否则刷新会取消当前协程，导致罚抽飞牌停住、按钮全部消失。出牌飞行过程中卡片从 46x68dp 逐渐放大到顶牌的 66x96dp，落点用 `CenterTable` 量出的牌堆/顶牌真实中心（`positionInRoot`）反推，结束时和顶牌完全重合；摸牌/罚抽落到座位上时最后 38% 的时间线性渐隐（透明度不能用带缓动的飞行进度算，末尾会跳），且 alpha 必须加在每个子元素上——给整层加 alpha 会生成和布局同尺寸的离屏层，把叠放牌背和「×N」角标向右/向上探出的部分裁掉。**0 传牌 / 7 换牌用 `FlightKind.SWAP`：直接搬头像框里的迷你手牌（12x16dp 牌背叠放，和 `CardCountStack` 同一套画法），从源座位头像框里那叠迷你手牌的真实中心（`onGloballyPositioned` 量出）直线飞到目标座位的同一位置，约 860ms，不做渐隐；起飞瞬间源座位的迷你手牌清零、但空槽保留原高度（`CardCountStack` 零张时也占 16dp），所以头像框不会突然变扁。0 传牌时所有玩家的换牌合成一波同时飞，7 换牌两叠同时飞；`GameUi.flights` 是并发波次列表，不再只显示一张。** 一次摸多张时牌堆数字在每张起飞时 -1，目标座位的迷你手牌在每张落地时 +1，自己摸牌时底部的大牌手牌也逐张补上（房主从引擎手牌里找第一张还没显示的牌；客人用 `pendingMyDraws` 把快照里新摸到的牌先藏起来，每张落地再放一张）；牌堆/张数的显示用 `visualDeckCount` / `pendingLands` 先扣后放，摸完后再用 `refresh()` 对齐真实状态；**显示已经到 0 但还有牌要飞时，说明引擎中途回洗过，牌堆数字直接跳到 `nextDeckCount()` 算出的新牌堆数（最终牌堆数 + 后面还要摸的张数）再继续递减，不会一直停在 0。**牌桌中央的状态文字固定两行高度、宽度收在左右座位卡之间（190dp，12 人局两侧牌位间距约 204dp）；座位环先画、中央牌桌后画，黄色提示文字永远在最上层，不会被迷你手牌挡住；摸牌的飞牌层单独画在中央牌桌下面（出牌/换牌仍在上面），罚抽很多张时逐张飞向自己的牌也不会盖住提示文字，文字本身再带一层阴影，下面是永远保留一行日志的高度（没日志时放一个空格），否则第一张牌打出、长文案换行、日志出现的瞬间整排牌会被顶上去。**客人端飞牌队列必须能主动追平牌桌节奏：牌桌输出动作的节奏略快于动画时长（出牌 620ms、摸牌 520ms），队列只增不减时客人端会永久落后——座位张数被 `pendingLands` 扣成 0、`animating` 常驻导致出牌/摸牌按钮整排不渲染、轮到客人只能等超时，罚抽/摸牌动画要十几秒后才补播。`GuestViewModel.startFlightJob` 用 `guestFlightPace(积压)` 按积压量压缩每波时长（10+ 张 ×0.14，最低 60ms/张），几秒内追平。**
11. **手牌堆叠**：手牌按 `step` 横向偏移叠放，只露出左侧一条；`UnoCardFace` 左上角始终画白色小牌值，保证堆叠时仍能识别。**每张至少露出 `MIN_HAND_STEP`（21dp），牌再多也不再继续压紧；整排宽度超出屏幕后可以左右滑动，选中的牌会自动滚回可视区域。** 其他玩家的牌数也用缩小的牌背叠放显示（`CardCountStack`），不再显示「x 张牌」文字；牌背按真实牌背缩小绘制（白边+深色底+红圈+UNO），只有最上面一张画完整图案，下面几张只露白边；剩一张时牌背带金边。**牌背的白边宽度（0.055w）、红色斜椭圆的尺寸和角度（-56°、1.22w×0.50h）都和正面一致；`UNO` 字标倾斜 -32°。头像框里的小牌背（`compact=true`）椭圆按 0.98w×0.42h 收小，不然 14dp 宽会糊成一整块红。主界面 logo 和启动图标复用整牌背几何。**
12. **牌桌日志**：`GameViewModel` / `GuestViewModel` 维护跨局 `sessionLog`，`GameScreen.ActionLogPanel` 在左上角以半透明黑色浮层展示，收起时只留标题，展开后自动滚到最后一行。
13. **叠牌规则**：`+2` 不再立即结算，而是 `pendingDraw += 2` 并把回合交给下家；下家可以出任意颜色的 `+2`（继续累加）或 `+4`（结束链条并进入挑战），否则 `drawCard` 摸走 `pendingDraw` 张并被跳过。`playableIndices` 在 `pendingDraw > 0` 时只返回 +2/+4，非罚抽牌不可出。机器人由 `UnoBot.decide` 里的罚抽分支处理。
14. **联机回合倒计时**：仅联机模式生效；创建房间时可设 5～60 秒（步长 5，默认 10）。房主用 `SystemClock.elapsedRealtime()` 权威计时，把 `turnRemainingMs` 和 `config.turnSeconds` 写进快照；客人按快照里的剩余毫秒本地逐帧播放，不额外轮询。当前座位的头像框金色描边就是进度弧，随时间逆时针缩短，底下保留淡金底轨。同一座位连续操作不重置计时；出牌动画期间等下一个玩家真正能操作时再开始。超时由房主自动打出第一张能出的牌（万能牌按手牌里最多的颜色选色，最后一张会先自动喊 UNO）；一张都出不了就摸一张：经典模式摸到能出的牌也直接打出或过牌结束回合，No Mercy 摸到能出的牌后必须立刻替玩家打出（passAfterDraw 在 No Mercy 必失败，不接住会让该座位停在必打状态、计时器不再重挂，整桌卡死）。No Mercy 的 7 换牌 / 颜色轮盘超时也会自动选（换牌选手牌最少的未淘汰对手，轮盘随机色）。+4 挑战期间暂停倒计时，交给挑战的 18 秒超时处理。**房主在飞行动画期间收到客人的出牌/摸牌/过牌/挑战应答不能静默丢弃：`deferRemote` 等动画播完重放并重新校验合法性——此前 `if (animationBusy) return` 会把动作丢掉且毫无反馈，客人的挑战被锁到 18 秒超时、出牌/摸/过被锁到回合超时自动代打。**

15. **毫不留情（Show'em No Mercy）**：`GameMode.NO_MERCY` 使用 168 张牌（80 数字 + 48 彩色功能 + 16 彩色 +4/跳过所有人 + 24 万能）。罚抽链只能接面值不小于 `pendingDrawValue` 的抽牌牌（+2/+4/+6/+10/万能反转 +4），且彩色 +4 仍按颜色牌匹配——接 +2 时必须同色，不能当万能牌跨色使用；同牌型（+2 接 +2、+4 接 +4）可以跨色，万能抽牌牌不受颜色限制；抽不到能出的牌要一直摸到能出并立刻打出；25 张淘汰，剩最后一人获胜；被淘汰玩家的手牌先扣进 `setAsidePile`，牌堆摸空时和弃牌一起洗回牌堆。牌堆摸空时保留弃牌堆顶牌，其余弃牌（和扣下的淘汰手牌）洗回牌堆。7 换牌是强制的（官方规则 MUST，不能选择不换；出牌者必须选一名未淘汰的对手交换整手牌，选自己非法），只有 7 是最后一张时直接获胜、不再换牌；0 传牌、弃同色、跳过所有人、颜色轮盘由引擎产生对应 `UnoEvent`，7/轮盘的选择通过 `swap`/`roulette` 协议上行。颜色轮盘选完颜色后，`GameViewModel.applyRouletteColor` 会在抽牌动画开始前把 `ui.currentColor` 切过去，辉光和背景立即变化，不再等翻出的牌飞完才刷新。机器人由 `UnoBot.isBadMercyPlay` 在换牌会亏时避开 7（改摸牌），真打出 7 时选手牌最少的对手。两人局万能反转 +4 的罚抽回到自己，仍可继续叠回去。**7 换牌 / 颜色轮盘的选择和喊 UNO / 抢喊一样动画期间也立即结算（房主本地、远端上行都放行）：`settleDuringAnimation` 先 `refresh()` 同步状态并广播，再把牌堆数、各家张数、自己手牌恢复成动画开始前的显示值，新飞牌追加到 `extraFlights` 队列后面；否则轮盘抽到的牌会瞬间全进手牌、牌堆数先跳到最终值再倒着走、结束时又跳回去。没有动画在播时不要提前 `refresh()`，直接走 `afterMutation` 从上一次显示状态开始播。选完立刻收起轮盘/换牌面板，抽到的牌要一张张飞进手牌，不能被底部面板挡住；客人的上行动画期间也放行，合法性由房主校验。**颜色轮盘选色时不弹底部大面板：四个颜色按钮直接放进手牌下方 44dp 的固定动作区（和播放/摸牌同一行），手牌不可选（`playable` 为空）但保持明亮不压暗（便于看清颜色）、牌桌不被遮挡，中央黄色提示显示「颜色轮盘：选一个颜色」；等别人选时也用同一条黄色状态文字显示「等待 X 选择颜色 / 选择换牌对象」，不再弹方框面板。** 万能牌换色也不弹 modal：选好万能牌点「出牌」后，四个颜色按钮同样出现在手牌下方动作区，中央提示「选择颜色」，重新点任意手牌可取消待选颜色；再次点击已选中的牌会取消选中（不区分是否万能牌）。** **No Mercy 自己摸牌摸到 25 张被淘汰时，引擎已把整手牌扣进 `setAsidePile` 并清空 `hand`，所以快照只给本人附一份 `outHand`；房主 `applyVisualDrawLand` 优先从 `outHand` 找缺牌、客人用 `outHand` 当逐张摸牌动画的大手牌基线（否则大手牌会停在摸牌前或突然清空），动画播完后再清空。**客人端收到 roundOver 的快照时，若摸牌/出牌动画还在排队，`render()` 先把 `roundOver` 压住，等飞牌队列播完才让全屏结算面板出现，否则面板会直接盖住回合结束的收尾动画（如淘汰前的逐张摸牌）。**所有一次摸多张的路径（罚抽、+4 挑战、颜色轮盘）都逐张检查 25 张上限，一旦达到 25 张立刻停止、不再摸剩下的牌，`Drew` / `RouletteResult` 的 `count` 是实际摸到的张数且扣牌恰好 25 张。** 7 换牌直接点击合法对手的头像框选择目标（金色描边高亮、不可选自己和已淘汰玩家），头像框迷你手牌正上方叠一枚金色圆形张数徽章（不挤占牌堆宽度），不再弹底部列表；中央黄色提示「7 换牌：点击玩家头像交换手牌」。No Mercy 牌面用 `LocalNoMercy` 切换：彩面压暗、四角暗角、外框和斜椭圆改黑，只有万能牌中间的白色斜椭圆保持白色；7/0 的小数字下面还有官方特殊角标（7 是左右分开的双向箭头，0 是两段圆弧 + 箭头的传牌图标，右下角旋转 180° 重复一次）；牌背是黑框暗红底、黄色 UNO 下方加白字黑边 NO MERCY。**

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
| `net/MultiplayerController.kt` | 房间/等待室/座位映射/广播/动作路由 |
| `GameViewModel.kt` | 单机与房主驱动、机器人循环、UNO 窗口、挑战超时 |
| `GuestViewModel.kt` | 客人快照映射与上行操作 |
| `ui/GameScreen.kt` | 圆桌座位、飞牌动画、堆叠手牌、可展开日志、UNO 按钮、挑战弹窗、终局面板 |
| `ui/CardFlight.kt` | 飞牌动画模型、方向、时长与事件映射 |
| `ui/UiState.kt` | `GameUi` 与快照解析 |
| `ui/GuestDisplay.kt` | 客人端显示合成纯函数（pendingLands / pendingMyDraws / roundOver 压制），`GuestViewModel` 与联机模拟测试共用同一份规则 |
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

`HostSimulatorTest` 平时默认跳过（只有设了 `UNO_HOST_SIM=1` 才跑），不影响正常单测。房主日志里 `[REJECT]` 行会带上引擎当时的状态（`currentSeat / afterDrawSeat / pendingDraw / 牌堆 / 手牌数`），客人动作没生效时先看这里。

界面状态用 `uiautomator dump` + 文本找 bounds，不要硬编码旧坐标。

## 7. 已知取舍

- 不落盘牌局；进程重启回大厅。
- 挑战超时 18 秒、UNO 抢喊窗口 6.5 秒，均由房主计时并广播结果。
- 机器人动作间隔由 `UnoBot.thinkDelayMs()` 决定：轻松/标准 0.5s±0.2s，高手 0.4s±0.15s；不随人数变化。
- 客人点「下一局」会请求房主开新局。
- 机器人接管断线客人座位，不弹额外提示。
