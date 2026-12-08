# UNO（离线机器人 + WiFi Direct 面对面联机）

一款 Android UNO 游戏：1 名真人 + 1~11 个机器人，支持 2~12 人圆桌；同一间屋里还可以用 WiFi Direct 联机，不需要路由器或互联网。

包名：`com.hfq.uno`

## 功能

- 完整标准 UNO 牌堆：108 张牌，数字 0-9、禁止、反转、+2、万能牌、万能 +4。
- 2~12 人局，可混入机器人；机器人三档难度（轻松 / 标准 / 高手）。
- **UNO 抢喊机制**：
  - 别人只剩一张牌且没喊 UNO 时，整个头像框变红并盖上半透明 UNO 水印，点整块头像框即可抢喊。
  - 自己只剩一张牌时，屏幕中央出现大号 UNO 按钮。
  - 抢在对方之前点按钮会让对方罚抽 2 张；对方先喊过则按钮消失。
  - 剩一张牌时想打出最后一张，系统会要求先喊 UNO，避免漏喊直接获胜。
- **叠牌（罚抽链）**：
  - 收到 +2 时，手里有 +2 或 +4 都可以打出去，把罚抽转给下家。
  - 罚抽数累加；接不住的人摸走整条链的罚抽并被跳过。
  - 机器人也会叠牌：轻松 55%、标准 85%、高手 97% 会选择接。
- **万能 +4 挑战**：
  - +4 打出后暂停牌局（罚抽链在此结束），目标选择「接受 +N」或「挑战」。
  - 挑战判定出牌者在打出 +4 前是否还有同色牌。
  - 挑战成功：出 +4 的人抽走整条链的罚抽，目标正常出牌。
  - 挑战失败：目标抽走整条链的罚抽 + 2 并被跳过。
  - 18 秒未响应按接受处理，避免联机卡死。
- WiFi Direct 面对面联机：一台手机创建房间，其他人搜索加入；房主跑权威引擎，客人只收脱敏快照。
- 联机时客人只能看到自己的手牌；牌堆和其他人的手牌不会下发。
- 中英双语，可跟随系统或手动切换。
- 房间可配置座位数、机器人数量与难度；换局后累计每局胜场。
- 断线客人由机器人接管，房主离开会解散房间。

## 截图

<p align="center">
  <img src="docs/screenshots/lobby.png" width="240" alt="大厅">
  <img src="docs/screenshots/avatars.png" width="240" alt="头像选择">
  <img src="docs/screenshots/game.png" width="240" alt="牌桌">
</p>

<p align="center">
  <img src="docs/screenshots/challenge.png" width="240" alt="+4 挑战">
  <img src="docs/screenshots/uno-catch.png" width="240" alt="抢喊 UNO">
  <img src="docs/screenshots/uno-catch-burst.png" width="240" alt="抢喊 UNO 特效">
</p>

<p align="center">
  <img src="docs/screenshots/uno-burst.png" width="240" alt="喊 UNO 特效">
  <img src="docs/screenshots/flight.png" width="240" alt="出牌飞行动画">
  <img src="docs/screenshots/wild.png" width="240" alt="万能牌">
  <img src="docs/screenshots/log.png" width="240" alt="可展开日志">
</p>

<p align="center">
  <img src="docs/screenshots/hand-scroll.png" width="240" alt="手牌过多时可左右滑动">
</p>

<p align="center">
  <img src="docs/screenshots/round-over.png" width="240" alt="本局结束">
  <img src="docs/screenshots/multiplayer-home.png" width="240" alt="联机创建房间">
  <img src="docs/screenshots/multiplayer-waiting.png" width="240" alt="联机等待室">
</p>

## 构建与测试

环境要求：JDK 17、Android SDK 35、Gradle 8.9（项目没有 `gradlew` wrapper）。

按本机实际路径设置：

```bash
export JAVA_HOME=<JDK 17 目录>
export ANDROID_HOME=<Android SDK 目录>
export GRADLE=<Gradle 8.9 可执行文件路径>
export BUILD_TOOLS=$ANDROID_HOME/build-tools/35.0.0
```

```bash
cd <项目根目录>

# 36 个单元测试
$GRADLE -p . testDebugUnitTest --console=plain

# Debug APK
$GRADLE -p . assembleDebug --console=plain

# Release APK
$GRADLE -p . assembleRelease --console=plain
```

产物：

```text
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release-unsigned.apk
```

侧载分享用的 release APK 需要先对齐，再用本机 debug keystore 签名：

```bash
cd app/build/outputs/apk/release
$BUILD_TOOLS/zipalign -f -p 4 app-release-unsigned.apk app-release-aligned.apk
$BUILD_TOOLS/apksigner sign \
  --ks ~/.android/debug.keystore \
  --ks-key-alias androiddebugkey \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out Uno-1.0.apk \
  app-release-aligned.apk
$BUILD_TOOLS/apksigner verify --verbose Uno-1.0.apk
```

## WiFi Direct 联机

- 两台手机打开 WLAN、位于同一间屋里即可；不需要路由器或互联网。
- 房主点「WiFi Direct multiplayer」→「Create room & wait」，设置座位、机器人和难度。
- 客人切到「Join room」→「Search nearby」，点搜到的房间加入等待室。
- Android 13+ 需要「附近设备」权限；搜索/加入还需要定位权限和定位服务（系统要求）。
- 房主点「Start game」后所有人进入同一副牌；客人界面会自动使用自己的座位。
- 房主离开会关闭房间；客人断线时由机器人接管其座位。

## 代码结构

```text
engine/Cards.kt            牌、牌堆、出牌合法性
engine/UnoEngine.kt        权威牌局状态机、UNO 抢喊、+4 挑战、脱敏快照
engine/UnoBot.kt           机器人出牌/抢喊/挑战决策
net/WifiDirectController.kt WiFi Direct 建组、DNS-SD 房间广播/搜索
net/Protocol.kt            一行一个 JSON 的联机协议
net/UnoServer.kt / UnoClient.kt  房主 TCP 服务 / 客人连接
net/MultiplayerController.kt     房间、等待室、快照广播、动作路由
GameViewModel.kt           单机/房主驱动、机器人循环、UNO 窗口与挑战计时
GuestViewModel.kt          客人端快照镜像与上行操作
ui/...                    大厅、圆桌、卡片绘制、飞牌动画、联机等待室
```

核心不变量：

1. 房主是唯一权威端；客人不跑引擎逻辑。
2. 网络快照只下发收件人自己的手牌、顶牌和公开信息，`+4` 挑战的同色手牌判定永不下发。
3. 圆桌最多 12 人；所有座位按椭圆角度围绕牌桌，自己在正下方。
4. 剩一张牌且未喊 UNO 的玩家可被抢喊罚抽 2；自己可以在屏幕中央喊 UNO。
5. 打最后一张牌前必须先喊 UNO，防止绕过抢喊机制。
6. +4 挑战必须等目标响应或超时后才能继续。
7. 两人局的反转按「禁止」处理。
8. 飞牌动画在牌离开手牌/座位张数更新后才开始；动画结束前不推进下一个动作或计时器。
9. +2 形成罚抽链：`pendingDraw > 0` 时当前玩家只能出 +2/+4 或摸走累计罚抽；+4 会结束链条并进入挑战。

## 调试钩子（仅 debug 包）

用 adb 广播可以直接检查 UNO 与 +4 的特殊界面：

```bash
adb shell am broadcast -a com.hfq.uno.DEBUG_ONE_BOT
adb shell am broadcast -a com.hfq.uno.DEBUG_ONE_SELF
adb shell am broadcast -a com.hfq.uno.DEBUG_CHALLENGE
adb shell am broadcast -a com.hfq.uno.DEBUG_ROUND_OVER
```

## 许可

见 [LICENSE](LICENSE)。
