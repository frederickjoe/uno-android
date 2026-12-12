package com.hfq.uno.ui

import android.Manifest
import android.content.Context
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.hfq.uno.MultiplayerViewModel
import com.hfq.uno.R
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.i18n.AppLocale
import com.hfq.uno.i18n.PlayerNames
import com.hfq.uno.net.MpPhase
import com.hfq.uno.net.MpSeatUi

@Composable
fun MultiplayerHomeScreen(vm: MultiplayerViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(AppLocale.PREFS, Context.MODE_PRIVATE) }
    val nickname = remember {
        val saved = prefs.getString("nickname", null)
        val name = PlayerNames.resolveSaved(saved)
        if (name != saved) prefs.edit().putString("nickname", name).apply()
        name
    }
    val avatar = remember { prefs.getString("avatar", "😎") ?: "😎" }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var roomName by rememberSaveable { mutableStateOf(prefs.getString("mp_room_name", "") ?: "") }
    var seats by rememberSaveable { mutableIntStateOf(prefs.getInt("mp_seats", 4).coerceIn(2, 12)) }
    var bots by rememberSaveable { mutableIntStateOf(prefs.getInt("mp_bots", 2).coerceIn(0, 11)) }
    var difficultyName by rememberSaveable {
        val saved = prefs.getString("mp_difficulty", Difficulty.NORMAL.name)
        mutableStateOf(if (Difficulty.entries.any { it.name == saved }) saved else Difficulty.NORMAL.name)
    }
    var turnSeconds by rememberSaveable {
        mutableIntStateOf(prefs.getInt("mp_turn_seconds", 10).coerceIn(5, 60))
    }
    var modeName by rememberSaveable {
        val saved = prefs.getString("mp_mode", GameMode.CLASSIC.name)
        mutableStateOf(
            if (GameMode.entries.any { it.name == saved }) saved ?: GameMode.CLASSIC.name
            else GameMode.CLASSIC.name,
        )
    }
    val difficulty = Difficulty.entries.firstOrNull { it.name == difficultyName } ?: Difficulty.NORMAL
    val mode = GameMode.entries.firstOrNull { it.name == modeName } ?: GameMode.CLASSIC
    val rooms by vm.rooms.collectAsState()
    val peers by vm.peers.collectAsState()
    val error by vm.error.collectAsState()

    val joinEntries = remember(rooms, peers) {
        val seen = mutableSetOf<String>()
        buildList {
            rooms.forEach { r ->
                if (seen.add(r.deviceAddress)) {
                    add(
                        Triple(
                            r.deviceAddress,
                            r.roomName,
                            context.getString(
                                R.string.mp_host_room_line,
                                r.hostName,
                                r.humansJoined + r.bots,
                                r.seats,
                            ),
                        ),
                    )
                }
            }
            peers.forEach { p ->
                if (seen.add(p.deviceAddress)) {
                    add(Triple(p.deviceAddress, p.deviceName, context.getString(R.string.mp_wifi_devices)))
                }
            }
        }
    }

    BackHandler {
        if (vm.phase.value != MpPhase.LOBBY) vm.cancelWaiting() else vm.stopScanning()
        onBack()
    }

    LaunchedEffect(tab) {
        while (tab == 1) {
            vm.refreshRooms()
            kotlinx.coroutines.delay(8000)
        }
    }

    var locationEnabled by remember { mutableStateOf(isLocationOn(context)) }
    var pendingCreate by remember { mutableStateOf(false) }
    val createNow: () -> Unit = {
        val finalName = roomName.trim().ifBlank {
            context.getString(R.string.mp_room_name_value, nickname)
        }
        prefs.edit()
            .putString("mp_room_name", finalName)
            .putInt("mp_seats", seats)
            .putInt("mp_bots", bots)
            .putString("mp_difficulty", difficulty.name)
            .putInt("mp_turn_seconds", turnSeconds)
            .putString("mp_mode", mode.name)
            .apply()
        vm.createRoom(
            roomName = finalName,
            name = nickname.ifBlank { PlayerNames.random() },
            avatar = avatar,
            seats = seats,
            bots = bots,
            difficulty = difficulty,
            turnSeconds = turnSeconds,
            mode = mode,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        locationEnabled = isLocationOn(context)
        val allGranted = grants.values.all { it }
        if (pendingCreate && allGranted) {
            createNow()
        } else if (allGranted && !pendingCreate) {
            vm.startDiscovery()
        }
        pendingCreate = false
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF122038), UnoColors.Board, UnoColors.BoardDeep)),
            ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.common_back),
                    color = UnoColors.Gold,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable {
                            if (vm.phase.value != MpPhase.LOBBY) vm.cancelWaiting() else vm.stopScanning()
                            onBack()
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.mp_title),
                    color = UnoColors.Gold,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(52.dp))
            }
            Spacer(Modifier.height(14.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(UnoColors.Panel.copy(alpha = 0.9f))
                    .border(1.dp, Color(0x33FFD166), RoundedCornerShape(13.dp))
                    .padding(4.dp),
            ) {
                listOf(stringResource(R.string.mp_create_room), stringResource(R.string.mp_join_room))
                    .forEachIndexed { index, label ->
                        val selected = tab == index
                        Box(
                            Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) UnoColors.Gold else Color.Transparent)
                                .clickable { tab = index },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) Color(0xFF241A00) else UnoColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
            }
            Spacer(Modifier.height(14.dp))

            error?.let { msg ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x33E63946))
                        .border(1.dp, Color(0x66E63946), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(text = msg, color = Color(0xFFFFB4AB), fontSize = 12.sp)
                }
                Spacer(Modifier.height(10.dp))
            }

            if (tab == 0) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(UnoColors.Panel.copy(alpha = 0.94f))
                        .border(1.dp, Color(0x33FFD166), RoundedCornerShape(22.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SectionLabel(stringResource(R.string.mp_room_name))
                    BasicTextField(
                        value = roomName,
                        onValueChange = { input ->
                            if (input.length <= 16 && !input.contains('\n')) roomName = input
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = UnoColors.TextPrimary, fontSize = 14.sp),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(UnoColors.Gold),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(UnoColors.PanelLight)
                            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (roomName.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.mp_room_name_value, nickname),
                                        color = UnoColors.TextSecondary.copy(alpha = 0.6f),
                                        fontSize = 13.sp,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )

                    SectionLabel(stringResource(R.string.mp_mode))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GameMode.entries.forEach { option ->
                            val selected = option == mode
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) UnoColors.Gold else UnoColors.PanelLight)
                                    .clickable { modeName = option.name },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = modeLabel(option),
                                    color = if (selected) Color(0xFF241A00) else UnoColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                    Text(
                        text = modeDesc(mode),
                        color = UnoColors.TextSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 2.dp),
                    )

                    SectionLabel(stringResource(R.string.mp_seats))
                    StepSetting(
                        valueText = stringResource(R.string.mp_seats_value, seats),
                        onMinus = {
                            if (seats > 2) {
                                seats--
                                if (bots > seats - 1) bots = seats - 1
                            }
                        },
                        onPlus = { if (seats < 12) seats++ },
                    )
                    SectionLabel(stringResource(R.string.mp_bots))
                    StepSetting(
                        valueText = stringResource(R.string.mp_bots_value, bots),
                        onMinus = { if (bots > 0) bots-- },
                        onPlus = { if (bots < seats - 1) bots++ },
                    )
                    Text(
                        text = stringResource(R.string.mp_seats_left, seats - 1 - bots),
                        color = UnoColors.TextSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                    SectionLabel(stringResource(R.string.mp_bot_difficulty))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Difficulty.entries.forEach { option ->
                            val selected = option.name == difficultyName
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) UnoColors.Gold else UnoColors.PanelLight)
                                    .clickable { difficultyName = option.name },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = difficultyLabel(option),
                                    color = if (selected) Color(0xFF241A00) else UnoColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }

                    SectionLabel(stringResource(R.string.mp_turn_timer))
                    StepSetting(
                        valueText = stringResource(R.string.mp_turn_seconds_value, turnSeconds),
                        onMinus = { turnSeconds = (turnSeconds - 5).coerceAtLeast(5) },
                        onPlus = { turnSeconds = (turnSeconds + 5).coerceAtMost(60) },
                    )
                    Text(
                        text = stringResource(R.string.mp_turn_timer_hint),
                        color = UnoColors.TextSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 2.dp),
                    )

                    Spacer(Modifier.height(4.dp))
                    GoldButton(stringResource(R.string.mp_create_wait)) {
                        val permissions = hostPermissions()
                        val missing = permissions.any {
                            ContextCompat.checkSelfPermission(context, it) !=
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        if (missing) {
                            pendingCreate = true
                            permissionLauncher.launch(permissions.toTypedArray())
                        } else {
                            createNow()
                        }
                    }
                    Text(
                        text = stringResource(R.string.mp_nearby_hint),
                        color = UnoColors.TextSecondary.copy(alpha = 0.8f),
                        fontSize = 10.sp,
                    )
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(UnoColors.Panel.copy(alpha = 0.94f))
                        .border(1.dp, Color(0x33FFD166), RoundedCornerShape(22.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!locationEnabled) {
                        Text(
                            text = stringResource(R.string.mp_location_warning),
                            color = Color(0xFFFFD54F),
                            fontSize = 12.sp,
                        )
                    }
                    GoldButton(stringResource(R.string.mp_search_nearby)) {
                        pendingCreate = false
                        permissionLauncher.launch(hostPermissions().toTypedArray())
                    }
                    Text(
                        text = stringResource(R.string.mp_search_hint),
                        color = UnoColors.TextSecondary.copy(alpha = 0.8f),
                        fontSize = 10.sp,
                    )
                    if (joinEntries.isEmpty()) {
                        Text(
                            text = stringResource(R.string.mp_no_rooms),
                            color = UnoColors.TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(vertical = 10.dp),
                        )
                    } else {
                        joinEntries.forEach { (addr, title, subtitle) ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(UnoColors.PanelLight)
                                    .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
                                    .clickable { vm.joinRoom(addr) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(text = "🎴", fontSize = 20.sp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        color = UnoColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = subtitle,
                                        color = UnoColors.TextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.mp_join),
                                    color = UnoColors.Gold,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MpWaitingScreen(vm: MultiplayerViewModel, onBack: () -> Unit) {
    val roomName by vm.roomName.collectAsState()
    val seatList by vm.seatList.collectAsState()
    val error by vm.error.collectAsState()
    val phase by vm.phase.collectAsState()
    val isHost = phase == MpPhase.HOST_WAITING
    val humans = seatList.count { !it.isBot }

    BackHandler {
        vm.cancelWaiting()
        onBack()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF122038), UnoColors.Board, UnoColors.BoardDeep)),
            ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 110.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.mp_leave),
                    color = UnoColors.Gold,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable {
                            vm.cancelWaiting()
                            onBack()
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = roomName.ifBlank { stringResource(R.string.mp_room_title) },
                    color = UnoColors.Gold,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(44.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (isHost) {
                    stringResource(R.string.mp_waiting_friends)
                } else {
                    stringResource(R.string.mp_joined_waiting)
                },
                color = UnoColors.TextSecondary,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(18.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(UnoColors.Panel.copy(alpha = 0.94f))
                    .border(1.dp, Color(0x33FFD166), RoundedCornerShape(22.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                error?.let { msg ->
                    Text(text = msg, color = Color(0xFFFFB4AB), fontSize = 12.sp)
                }
                seatList.forEach { SeatRowMp(it) }
                if (seatList.none { it.isBot } && isHost) {
                    Text(
                        text = stringResource(R.string.mp_need_players_hint),
                        color = UnoColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        if (isHost) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, UnoColors.BoardDeep)))
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp)
                    .padding(top = 12.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GoldButton(
                    if (humans >= 2) {
                        stringResource(R.string.mp_start_game_players, humans)
                    } else {
                        stringResource(R.string.mp_start_game)
                    },
                ) { vm.hostStartGame() }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.mp_room_closes_hint),
                    color = UnoColors.TextSecondary.copy(alpha = 0.8f),
                    fontSize = 9.sp,
                )
            }
        }
    }
}

@Composable
private fun SeatRowMp(seat: MpSeatUi) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(UnoColors.PanelLight)
            .border(
                1.dp,
                if (seat.isMe) UnoColors.Gold.copy(alpha = 0.6f) else Color(0x22FFFFFF),
                RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = seat.avatar, fontSize = 20.sp)
        Spacer(Modifier.width(10.dp))
        Text(
            text = seat.name,
            color = UnoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (seat.isHost) TagMp(stringResource(R.string.common_host), UnoColors.Gold)
            if (seat.isBot) TagMp(stringResource(R.string.common_robot), Color(0xFF90A4AE))
            if (seat.isMe) TagMp(stringResource(R.string.mp_me), Color(0xFF66BB6A))
        }
    }
}

@Composable
private fun TagMp(text: String, color: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = text, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun hostPermissions(): List<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
}

private fun isLocationOn(context: Context): Boolean {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    return lm?.let {
        runCatching {
            it.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                it.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
    } ?: false
}
