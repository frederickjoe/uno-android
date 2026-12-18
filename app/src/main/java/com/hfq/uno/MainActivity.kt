package com.hfq.uno

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.hfq.uno.i18n.AppLocale
import com.hfq.uno.i18n.TextStore
import com.hfq.uno.net.MpPhase
import com.hfq.uno.ui.GameScreen
import com.hfq.uno.ui.LobbyScreen
import com.hfq.uno.ui.MpWaitingScreen
import com.hfq.uno.ui.MultiplayerHomeScreen
import com.hfq.uno.ui.Screen
import com.hfq.uno.ui.UnoColors
import com.hfq.uno.ui.UnoTheme

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        val localized = AppLocale.wrap(newBase)
        TextStore.install(localized.resources)
        super.attachBaseContext(localized)
    }

    private val vm: GameViewModel by viewModels()
    private val mpVm: MultiplayerViewModel by viewModels()
    private val guestVm: GuestViewModel by viewModels()

    private val isDebug: Boolean by lazy {
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** 仅 debug 包：adb broadcast 触发 UNO/+4 特殊局面，方便真机截图检查。 */
    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                "com.hfq.uno.DEBUG_ONE_SELF" -> vm.debugGiveOneCard(0)
                "com.hfq.uno.DEBUG_ONE_BOT" -> vm.debugGiveOneCard(1)
                "com.hfq.uno.DEBUG_CHALLENGE" -> vm.debugForceChallenge()
                "com.hfq.uno.DEBUG_ROUND_OVER" -> vm.debugFinishRound()
                "com.hfq.uno.DEBUG_WILD" -> vm.debugGiveWildCards()
                "com.hfq.uno.DEBUG_PENALTY" -> vm.debugForcePenalty(
                    total = intent.getIntExtra("total", 2),
                )
                "com.hfq.uno.DEBUG_UNO_BURST" -> vm.debugUnoBurst(
                    seat = intent.getIntExtra("seat", 0),
                    isCatch = intent.getBooleanExtra("catch", false),
                )
                "com.hfq.uno.DEBUG_REMOTE_CATCH" -> vm.debugRemoteCatch(
                    catcherSeat = intent.getIntExtra("catcher", 1),
                    targetSeat = intent.getIntExtra("target", 0),
                )
                "com.hfq.uno.DEBUG_BIG_HAND" -> vm.debugFillHand(
                    seat = intent.getIntExtra("seat", 0),
                    total = intent.getIntExtra("count", 18),
                )
                "com.hfq.uno.DEBUG_NO_MERCY" -> vm.debugNoMercyGame()
                "com.hfq.uno.DEBUG_MERCY_HAND" -> vm.debugMercyHand()
                "com.hfq.uno.DEBUG_SWAP" -> vm.debugSwapChoice(
                    seat = intent.getIntExtra("seat", 0),
                )
                "com.hfq.uno.DEBUG_ROULETTE" -> vm.debugRouletteChoice(
                    seat = intent.getIntExtra("seat", 0),
                )
                "com.hfq.uno.DEBUG_PASS" -> vm.debugPassHands()
                "com.hfq.uno.DEBUG_OUT" -> vm.debugEliminate(
                    seat = intent.getIntExtra("seat", 1),
                )
                "com.hfq.uno.DEBUG_DECK" -> vm.debugTrimDeck(
                    keep = intent.getIntExtra("count", 3),
                )
                // 联机联调：绕过 WiFi Direct 直连本机模拟房主（adb reverse 48232）。
                "com.hfq.uno.DEBUG_CONNECT_GUEST" -> com.hfq.uno.net.Mp.get(application)
                    .debugConnectDirect(intent.getStringExtra("host") ?: "127.0.0.1")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        guestVm.ensureBridge()
        vm.registerAsHostBridge()
        if (isDebug) {
            val filter = IntentFilter().apply {
                addAction("com.hfq.uno.DEBUG_ONE_SELF")
                addAction("com.hfq.uno.DEBUG_ONE_BOT")
                addAction("com.hfq.uno.DEBUG_CHALLENGE")
                addAction("com.hfq.uno.DEBUG_ROUND_OVER")
                addAction("com.hfq.uno.DEBUG_WILD")
                addAction("com.hfq.uno.DEBUG_PENALTY")
                addAction("com.hfq.uno.DEBUG_UNO_BURST")
                addAction("com.hfq.uno.DEBUG_REMOTE_CATCH")
                addAction("com.hfq.uno.DEBUG_BIG_HAND")
                addAction("com.hfq.uno.DEBUG_NO_MERCY")
                addAction("com.hfq.uno.DEBUG_MERCY_HAND")
                addAction("com.hfq.uno.DEBUG_SWAP")
                addAction("com.hfq.uno.DEBUG_ROULETTE")
                addAction("com.hfq.uno.DEBUG_PASS")
                addAction("com.hfq.uno.DEBUG_OUT")
                addAction("com.hfq.uno.DEBUG_DECK")
                addAction("com.hfq.uno.DEBUG_CONNECT_GUEST")
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(debugReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(debugReceiver, filter)
            }
        }

        setContent {
            UnoTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = UnoColors.Board) {
                    val mpPhase by mpVm.phase.collectAsState()
                    var showMpHome by rememberSaveable { mutableStateOf(false) }

                    LaunchedEffect(Unit) { vm.registerAsHostBridge() }
                    LaunchedEffect(mpPhase) {
                        if (mpPhase != MpPhase.LOBBY) showMpHome = false
                    }

                    when (mpPhase) {
                        MpPhase.HOST_GAME -> GameScreen(
                            ui = vm.ui,
                            onPlayCard = vm::playCard,
                            onDraw = vm::drawCard,
                            onPass = vm::pass,
                            onCallUno = vm::callUno,
                            onCatchUno = vm::catchUno,
                            onRespondChallenge = vm::respondChallenge,
                            onSwapTarget = vm::chooseSwapTarget,
                            onRouletteColor = vm::chooseRouletteColor,
                            onNextRound = vm::nextRound,
                            onLeave = vm::leaveToLobby,
                        )

                        MpPhase.GUEST_GAME -> GameScreen(
                            ui = guestVm.ui,
                            onPlayCard = guestVm::playCard,
                            onDraw = guestVm::drawCard,
                            onPass = guestVm::pass,
                            onCallUno = guestVm::callUno,
                            onCatchUno = guestVm::catchUno,
                            onRespondChallenge = guestVm::respondChallenge,
                            onSwapTarget = guestVm::chooseSwapTarget,
                            onRouletteColor = guestVm::chooseRouletteColor,
                            onNextRound = guestVm::nextRound,
                            onLeave = guestVm::leave,
                        )

                        MpPhase.HOST_WAITING, MpPhase.GUEST_WAITING -> MpWaitingScreen(
                            vm = mpVm,
                            onBack = { showMpHome = false },
                        )

                        MpPhase.LOBBY -> {
                            when {
                                vm.ui.screen == Screen.GAME && vm.ui.players.isNotEmpty() -> GameScreen(
                                    ui = vm.ui,
                                    onPlayCard = vm::playCard,
                                    onDraw = vm::drawCard,
                                    onPass = vm::pass,
                                    onCallUno = vm::callUno,
                                    onCatchUno = vm::catchUno,
                                    onRespondChallenge = vm::respondChallenge,
                                    onSwapTarget = vm::chooseSwapTarget,
                                    onRouletteColor = vm::chooseRouletteColor,
                                    onNextRound = vm::nextRound,
                                    onLeave = vm::leaveToLobby,
                                )

                                showMpHome -> MultiplayerHomeScreen(
                                    vm = mpVm,
                                    onBack = { showMpHome = false },
                                )

                                else -> LobbyScreen(
                                    onStart = vm::startGame,
                                    onMultiplayer = { showMpHome = true },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isDebug) runCatching { unregisterReceiver(debugReceiver) }
    }
}
