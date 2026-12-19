# 联机对局串行状态机设计（GameViewModel 重构）

> 状态：**已实施**（`GameViewModel` 单协程主循环 + 命令队列 + B1/B2/B3 广播 + 冻结计时 + `seq` 校验）。
> 范围：`GameViewModel`（单机 + 房主权威）的编排层。引擎规则、快照脱敏、UI 组件不变。
>
> 实施时相对本稿的偏差：
> 1. 协议增加了 `seq`（快照序号 + 上行动作回显），用于丢弃上一状态里点出来的重复动作——`落账时校验`做不到区分同一座位下一回合的迟到动作。
> 2. 快照增加了 `prevTop`（弃牌堆倒数第二张），客人播“飞向中央”的出牌动画时用它当桌面当前牌。（后续 review 已删除：顶牌改由 `TableDisplay.heldTopCard` 按 PLAY 波次投影，协议不再下发 `prevTop`，`GameUi.previousTopCard` 一并移除。）
> 3. 为在 JVM 里复用真房主做联调，`GameViewModel` 增加了 `clock` / `HostLink` / `scope` / `hostSeatIsBot` 四个注入点（生产全部用默认值）。
> 4. `HostSimulatorTest` 改为直接 new 真 `GameViewModel` 当房主（座位 0 换机器人），不再手写一套房主循环。
> 5. 客人端飞牌协程改用 `CoroutineStart.LAZY` + `flightJob?.isActive`（`Dispatchers.Main.immediate` 会让协程体在 `launch` 返回前同步跑完，旧写法会把一个已完成的 Job 留在字段里，播放永久停摆）。
> 6. 后续 review 修复：房主与客人统一到 `ui/TableDisplay.kt` 的「最新快照 + 动画进度投影」，删除 `applyVisual*` 增量与 `pendingFlights` 双轨（事件按 `eventTotal` 增量入队，0/7 换牌用 `pendingSwaps`/旧手牌投影，`outHand`、`roundOver` 压制全端一致）；抢 UNO 罚抽动画期间冻结真人计时（B3 下发 -1，播完恢复剩余并补广播）；`timedSeatFor` 不给机器人 Choice 起表；机器人/超时动作校验 `ActionResult`，机器人喊 UNO 走统一快照刷新。

---

## 1. 背景：为什么现在会有这么多联机 bug

UNO 的规则本身是完全串行的：一个座位行动、结算、轮到下一个。但当前实现用了多组互不感知的协程来表达它：

| 并发单元 | 职责 | 问题 |
|---|---|---|
| `driveJob` | 机器人循环：思考 → 行动 → 等动画 | 与 `animationJob` 互相取消、重入 |
| `animationJob` | 播飞牌 → `refresh()` → `drive()` | 被 `afterMutation` 反复取消重启 |
| `turnTimerJob` / `challengeTimerJob` | 倒计时、挑战超时 | 独立协程，动画期间照走；到点检查和动画结束点有赛跑 |
| `unoSafeJobs` / `botCallJobs` / `catchJobs` / `catchArmJobs` | UNO 窗口 | 合法（UNO 是异步动作），但被 `scheduleTimers()` 反复清理，曾出现“刷新取消自己” |
| `UnoServer` / `UnoClient` | 网络收发 | 回主线程事件流，无害 |

“引擎状态只在主线程改”这一点其实是成立的，真正的问题是**用 `animationBusy` 等闸门和 `cancel()` 拼出一个假串行**，产生了一批结构性补丁：

- `afterMutation` 取消 `driveJob`/`animationJob` 再开新链 → 取消的时机决定动画是否被截断；
- 客人在动画期间的动作被 `if (animationBusy) return` **静默丢弃** → 补丁 `deferRemote`（忙等重放）；
- 换牌/轮盘要“动画期间也立即结算” → 补丁 `settleDuringAnimation`（refresh 后手工还原显示值 + 追加 `extraFlights`）；
- 抢喊罚抽要插进正在播的动画 → `extraFlights` 队列；
- 倒计时是独立协程 → 动画中照走，超时点可能落在动画播到一半；
- 广播点散落在 `refresh()` 的所有调用方 → 客人拿到的状态时机不确定。

**结论：把“唯一串行执行”显式化成一条状态机协程，删除上述补丁。**

---

## 2. 设计原则

1. **游戏核心完全串行**：决策 → 引擎变更 → 广播 → 动画播完 → 下一个决策。全部在同一条协程链上，不允许第二条链改引擎、不允许取消正在播的动画。
2. **抢 UNO 是唯一允许的“另一条线程”**：喊 UNO / 抢 UNO / 自动安全是异步动作，**即时结算、即时广播**；它产生的罚抽飞牌接到串行动画队列尾部，不打断当前动画。
3. **host→guest 的状态同步只发生在串行链的确定时间点**：快照永远是“那一刻引擎的状态”。没有独立协程决定何时广播。
4. **倒计时由串行链拥有**：轮到可行动真人 → 启动；玩家的动作落账 → **立即冻结**；动画/机器人/挑战/选择/终局 → 不显示；下一个可行动真人 → 恢复或重新开始。

---

## 3. 状态机

### 3.1 状态

```kotlin
sealed interface WaitState {
    val seat: Int
    data class Human(override val seat: Int) : WaitState        // 等真人动作（本地或远端）
    data class Choice(override val seat: Int) : WaitState       // No Mercy 7 换牌 / 颜色轮盘（真人）
    data class Challenge(override val seat: Int) : WaitState    // +4 挑战应答（目标真人）
    data class Bot(override val seat: Int) : WaitState          // 机器人思考后自行行动
    data object RoundOver : WaitState                           // 等下一局命令
}
```

由纯函数 `nextWaitState(engine)` 从引擎状态推导（可单测）：

```
phase == ROUND_OVER                      → RoundOver
challenge != null                        → Challenge(challenge.targetSeat)
pendingSwapSeat >= 0                     → Choice(pendingSwapSeat)
rouletteSeat >= 0                        → Choice(rouletteSeat)
players[currentSeat].isHuman             → Human(currentSeat)
否则                                      → Bot(currentSeat)
```

### 3.2 命令

```kotlin
private sealed interface Cmd {
    val seat: Int?      // 房主本地 UI 来的命令 seat = 0；远端命令 seat = 客人座位
    data class Play(val index: Int, val color: UnoColor?, override val seat: Int?) : Cmd
    data class Draw(override val seat: Int?) : Cmd
    data class Pass(override val seat: Int?) : Cmd
    data class Challenge(val accept: Boolean, override val seat: Int?) : Cmd
    data class Swap(val target: Int, override val seat: Int?) : Cmd
    data class Roulette(val color: UnoColor, override val seat: Int?) : Cmd
    data class NextRound(override val seat: Int?) : Cmd
    data object Wake : Cmd          // 断线接管 / 座位属性变化，让状态机重新评估
}
```

- 所有入队点：`GameViewModel.playCard/drawCard/pass/respondChallenge/chooseSwapTarget/chooseRouletteColor/nextRound`（本地）、`MpHostBridge.applyRemote*`（远端）、`remoteLeft`（断线）、`nextRound` 命令。
- **合法性一律在状态机里落账时校验**（`engine.playCard(...).ok` 等）。过期命令（双击、超时后迟到的动作）自然被引擎拒绝：
  - 本地命令被拒 → `showError`（和现在一致）；
  - 远端命令被拒 → 静默忽略（客人下一次操作会重试，或由下一次广播校正）。
- 本地 UI 点击是入队 + 立即返回；状态机此刻正阻塞在 `commands.receive()`，下一帧就落账，延迟可忽略（主线程同一 dispatch 队列）。

### 3.3 主循环

```kotlin
private fun runMatchLoop() {
    matchLoopJob = viewModelScope.launch {
        while (isActive) {
            val e = engine ?: break
            when (val wait = nextWaitState(e)) {
                Wake / RoundOver -> awaitNextRound()
                is Challenge   -> awaitChallenge(wait.seat)
                is Choice      -> awaitChoice(wait.seat)
                is Human       -> awaitHuman(wait.seat)
                is Bot         -> runBot(wait.seat)
            }
        }
    }
}
```

`awaitHuman(seat)`（串行核心，回合计时也在这里）：

```kotlin
private suspend fun awaitHuman(seat: Int) {
    val e = engine ?: return
    val timer = beginTimerFor(seat)          // 见 §5：满额或恢复冻结值，仅 mpMode 且真人
    publish(B1 = false)                      // 广播带 remaining 的状态，客人开始看到倒计时
    val cmd = try {
        withTimeoutOrNull(timer.remainingMs) { waitForCommand(seat) }
    } catch (...) { null }
    freezeTimer(timer)                       // 动作落账即冻结（超时同样冻结）
    when {
        cmd != null -> applyCommand(cmd)     // 成功：引擎变更 → 广播 B1 → 播动画
        else -> {                            // 超时：自动代打（现有 autoPlayOrDraw 规则）
            val before = engine.events.size
            autoPlayOrDraw(engine, seat)
            finishAction(before)             // 广播 B1 → 动画 → B2
        }
    }
}
```

**一个动作 = 一个原子步骤：**

```kotlin
private suspend fun finishAction(eventsBefore: Int) {
    broadcastSnapshot()                      // B1：动作已落账、动画未开始
    playPendingFlights(eventsBefore)         // 串行动画（含 UNO 中断追加的飞牌）
    refresh()                                // B2：房主 UI 对齐 + 回合计时进入下一座位
}
```

`applyCommand(cmd)` 按命令类型调用对应的引擎 API；失败则按 §3.2 处理。**只有 `finishAction` 这一个出口。**

`runBot(seat)`：

```kotlin
delay(bot.thinkDelayMs())
if (engine 状态已变化 / 不再是该座位 / 有挑战等) return
if (机器人剩一张且没喊 UNO) { declareUno; }          // 先喊，红框不挂到动画结束
bot.decide(...) → 引擎 API
finishAction(before)
```

`awaitChallenge(seat)` / `awaitChoice(seat)`：等待对应命令；超时规则沿用现状（挑战 18 秒 = 接受；7/轮盘由回合计时兜底自动选，机器人自动选）。

---

## 4. 广播模型（仅三类，时机固定）

| 标记 | 时刻 | turnRemainingMs | 用途 |
|---|---|---|---|
| **B1** | 动作落账后、动画开始前 | `-1`（冻结） | 状态与事件同步到所有客人，客人开始播同一批飞牌 |
| **B2** | 动画播完后、下一个可行动座位确定 | 该真人座位的剩余毫秒；机器人/挑战/选择/终局 = `-1` | 对齐房主 UI、启动/恢复回合计时、抢喊保护期（`catchable`）变化 |
| **B3** | UNO 中断结算后（喊/抢/自动安全） | 不变（沿用当前值） | 红框、UNO 按钮、UNO 特效立刻生效 |

- B1/B2 的快照就是 `engine.snapshot(seat)` 现成逻辑，协议不改。
- 客人端用 `eventTotal` 增量过滤事件，B2 重复携带同一批事件不会重复播动画（现有机制）。
- B2 总是发（即使动作没有产生飞牌，例如过牌）：它承载回合计时的新状态。
- 这取代了现在散落在 `refresh()` 各调用方的广播点；`refresh()` 收缩为“B2 的房主 UI 合成 + 广播”。

---

## 5. 回合计时（冻结语义）

数据结构：`timedRound`、`timedSeat`、`timedRemainingMs`（运行中 = `deadline - elapsedRealtime`）。

- **启动**：进入 `Human(seat)` 时（仅 `mpMode`）：
  - `(round, seat) == (timedRound, timedSeat)` → 用冻结前保存的剩余（**同一座位连续操作不重置**，如摸牌后还在自己的回合）；
  - 否则 → 满额 `config.turnSeconds`。
- **冻结**：`waitForCommand` 收到该座位命令的瞬间（或超时触发）→ `timedRemainingMs = 0`，B1 快照里 `turnRemainingMs = -1`。客人端的进度弧在收到 B1 后立即消失——**玩家完成动作后计时不再走**。
- **不显示的场合**：动画期间（B1~B2 之间的所有广播都是 -1）、`Bot` 座位、`Challenge`/`Choice` 状态、`ROUND_OVER`。**动画执行时不倒计时。**
- **挑战结算后**：挑战成功=目标接着出牌、失败=下家，都按“新座位 → 满额”处理（挑战期间是另一段 18 秒计时）。
- 客人渲染：`GameScreen` 现在是 `showTurnArc = isTurn && turnRemainingMs >= 0`，`-1` 即无弧；本地逐帧播放逻辑不变。
- 删除 `turnTimerJob` / `armTurnTimer` / `turnRemainingMs(e)` 的独立实现，全部并入状态机。

---

## 6. UNO 中断（唯一允许的并发单元）

- **入口**：本机 `callUno`/`catchUno`、远端 `applyRemoteUno`、`catchArmJobs`（100ms 保护期）、`unoSafeJobs`（6.5 秒自动安全）、`botCallJobs`（机器人喊）、`catchJobs`（机器人抢）。
- **时机**：任意时刻（包括动画中）；挑战期间由引擎拒绝。
- **处理**：
  1. 引擎结算（`declareUno` / `catchUno` / `markUnoSafe`）；
  2. `trackUnoBurst`（特效）+ **B3 广播**（红框和 UNO 音量立即生效，不等动画）；
  3. 若产生罚抽事件（`UnoCaught` → `addDraws`），把对应飞牌 **append 到 `pendingFlights`**，串行动画播完当前波次后接着播。
- 这些 watcher 协程只做“引擎状态变更 + B3 广播”，**不参与决策→动画主线**；所有变更仍在主线程，与主循环交替执行，顺序安全。
- 取代：`catchUnoNow` 的 `settleDuringAnimation` 分支、`extraFlights` 的临时补丁身份（改名为 `pendingFlights`，语义固定为“UNO 中断产生的飞牌”）。

---

## 7. 与现状的映射

### 删除

| 现有机制 | 去向 |
|---|---|
| `afterMutation`（取消 drive/animation 再开新链） | `finishAction`（串行原子步骤） |
| `driveJob` / `animationJob` | `runMatchLoop` 单协程 |
| `deferRemote`（忙等重放） | 命令 Channel（天然排队，落账时校验） |
| `settleDuringAnimation`（手工还原显示值 + extraFlights） | 不再需要：交换/轮盘是 `Choice` 状态下的串行命令，动画在 B1~B2 之间独占 |
| `extraFlights` | `pendingFlights`（只由 UNO 中断写入） |
| `turnTimerJob` / `armTurnTimer` / `turnRemainingMs(e)` | 状态机内的 `beginTimerFor` / `freezeTimer` |
| `challengeTimerJob` | `awaitChallenge` 的 `withTimeoutOrNull(18_000)` |
| `scheduleTimers()` 的挑战部分 | 同上 |
| `applyRemote*` 的 `if (animationBusy)` / 忙等 | 纯入队函数 |

### 保留（不动）

- `playFlights` 的**视觉细则**（`applyVisualPlay` / `applyVisualDrawStart` / `applyVisualDrawLand`、`nextDeckCount`、`pendingDrawCards`、`currentFlights`/`ui.flights`、波次合并、60ms/加速节奏）。
- `refresh()` 的房主 UI 合成（快照解析、`myUnoRequired` = 引擎权威、日志、UNO 特效字段、`busy/thinking`）。
- `autoPlayOrDraw`（超时自动代打规则，含 No Mercy 的摸到能出必打）。
- `showError`、`trackUnoBurst`、`syncSessionLog`、`catchableSeats` 的 100ms 保护期语义。
- 快照格式、协议、客人端（`GuestViewModel` 只消费 B1/B2/B3；`pendingLands`/`pendingMyDraws`/掉队加速保持作为兜底）。

### 行为差异（明确列出）

1. 动画期间所有客人的动作不再“立即落账”，而是**排队到状态机回到该座位**时落账；期间客人 UI 的 `animating` 闸门保持（现有行为）。
2. 动作落账后回合计时**立即冻结**（现在是动画结束后重新起表，且动画期间旧的计时残留）。
3. 广播点固定为 B1/B2/B3（现在是任意 `refresh()` 调用点）。
4. 断线接管、下一局等通过 `Wake`/`NextRound` 命令进入状态机，不再靠 `drive()` 反复轮询。

---

## 8. 关键时序推演

### 8.1 普通出牌（远端客人）

```
客人: tap → play 消息
房主: 状态机在 Human(1) 等命令 → 收到 Play
      → 冻结计时 → 校验+落账 → B1(timer=-1)
      → 播放出牌飞牌（620ms）
      → B2（下一座位：机器人 → timer=-1）
      → runBot(2): 思考 → 行动 → B1 → 动画 → B2 …
```

### 8.2 多张罚抽（+4 挑战失败，摸 6 张）

```
状态机在 Challenge(1) → 收到 Challenge(accept=false)
→ 冻结 → 落账（Drew 6 张）→ B1（timer=-1，6 张飞牌）
→ 串行动画 6×520ms 播完（期间没有回合计时）
→ B2（下家，满额计时）
```

客人从 B1 起播同一批 6 张飞牌，和房主几乎同时结束；B2 才起表——不会出现“积压 + 超时”。

### 8.3 抢 UNO（发生在对手出牌动画期间）

```
房主主循环正在播 A 的出牌飞牌
抢喊消息到达（主线程，与动画协程交替）
→ 引擎 catchUno → B3 广播（红框消失、UNO 特效开始）
→ 罚抽飞牌 append 到 pendingFlights
→ 主线当前批次播完 → 接着播罚抽飞牌（不打断当前动画）
→ 状态机继续
```

### 8.4 超时代打

```
Human(seat) 的 withTimeoutOrNull 到点 → 冻结计时
→ autoPlayOrDraw（能出就出第一张；不能出摸一张，摸到能出立刻打出/过牌）
→ B1 → 动画 → B2（下一个可行动座位）
```

### 8.5 断线接管

```
remoteLeft(seat) → 座位 isHuman=false → 入队 Wake
→ 状态机重新 nextWaitState → Bot(seat) → 正常思考行动
```

### 8.6 下一局

```
ROUND_OVER → B2（结算面板）
客人/房主 nextRound → NextRound 命令 → startRound()
→ 清空 pendingFlights/currentFlights → B2（新局状态 + 首个可行动座位计时）
```

---

## 9. 必须保持的不变量（对照 AGENTS.md §3）

- **3 UNO 抢喊**：按钮显隐只认快照原始状态；B3 让红框/按钮立即消失；100ms 保护期 + 6.5 秒自动安全照旧。
- **5 / 13 +4 挑战与叠牌**：挑战期间牌局暂停、18 秒超时按接受；罚抽链规则不变。
- **10 飞牌动画**：视觉细则全部保留；新增“掉队加速”作为客人端兜底。
- **14 回合计时**：改为冻结语义并保留“同一座位连续操作不重置”。
- **7 座位重映射、8 圆桌、11 手牌、12 日志、15 No Mercy**：不受影响。

---

## 10. 测试计划

1. **现有 91 个单测**不动（引擎层不受影响）。
2. 新增纯函数单测：
   - `nextWaitState(engine)`：真人/机器人/挑战/7 换牌/轮盘/终局六种推导。
   - 计时策略 `timerDecision(round, seat, lastTimedRound, lastTimedSeat, turnSeconds)`：同座位恢复、换座位满额。
3. `HostSimulatorTest` 升级为**生产同构**：B1 前置广播 → 按事件时长睡眠 → B2；计时冻结语义（动作后 timer=-1）；断言“动作→B1→动画→B2”的顺序与时间间隔，以及客人端 `guest queue=` 日志始终 ≤2。
4. 真机联调：现有 `adb reverse` + `DEBUG_CONNECT_GUEST` 路径，覆盖：普通出牌、罚抽链、+4 挑战失败、抢 UNO、断线接管、下一局。

---

## 11. 分步落地（每步可运行、可回归）

1. 抽 `nextWaitState` / 计时策略纯函数 + 单测（不改现有编排）。
2. 引入命令 Channel 与 `runMatchLoop`，接管 `Human`/`Bot`/`RoundOver` 三类等待；`playFlights` 作为动画段复用；旧 `driveJob`/`animationJob` 暂留切换开关。
3. 回合计时并入状态机（删除 `turnTimerJob`/`armTurnTimer`），快照 `turnRemainingMs` 语义切换到冻结。
4. 挑战/选择状态并入状态机（删除 `challengeTimerJob` 与 `drive()` 的挑战/选择分支）。
5. UNO 中断统一（删除 `deferRemote`/`settleDuringAnimation`，`extraFlights` → `pendingFlights`）。
6. 清理残留（`animationBusy` 拦截、`scheduleTimers` 拆分），更新 AGENTS.md，sim 对齐，真机回归。

---

## 12. 已拍板的决定

1. **B1/B2 无差别全发**：客人按 `eventTotal` 去重，重复快照不重播动画。
2. **下一位永远满额**：只有同一座位连续操作（摸牌后还是自己、两人局反转）恢复冻结前的剩余，其余任何情况（挑战、选择、7、轮盘、+4）下一位都是全新回合。
3. **`Choice`（7 换牌/轮盘）超时**：沿用回合计时兜底自动选（改动最小）。
4. **本地点击也统一走命令 Channel**，落账时校验。
5. **调试入口绕过状态机**：直接改引擎 + `refresh()` + 入队 `Wake` 让主循环重新推导等待点。
6. **广播出口可注入**（`HostLink`）以便联调复用真房主；生产走 `MultiplayerController` 的单条出站队列。
