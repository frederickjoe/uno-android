package com.hfq.uno.ui

import android.app.Activity
import android.content.Context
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.hfq.uno.R
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.i18n.AppLocale
import com.hfq.uno.i18n.PlayerNames

@Composable
fun LobbyScreen(
    onStart: (name: String, avatar: String, players: Int, difficulty: Difficulty, mode: GameMode) -> Unit,
    onMultiplayer: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(AppLocale.PREFS, Context.MODE_PRIVATE) }
    var name by rememberSaveable {
        val saved = prefs.getString("nickname", "")
        val resolved = PlayerNames.resolveSaved(saved)
        if (resolved != saved) prefs.edit().putString("nickname", resolved).apply()
        mutableStateOf(resolved)
    }
    var avatar by rememberSaveable {
        val saved = prefs.getString("avatar", "😎") ?: "😎"
        mutableStateOf(if (saved in PlayerNames.avatarChoices) saved else "😎")
    }
    var players by rememberSaveable { mutableIntStateOf(prefs.getInt("player_count", 4).coerceIn(2, 12)) }
    var difficultyName by rememberSaveable {
        val saved = prefs.getString("difficulty", Difficulty.NORMAL.name)
        mutableStateOf(if (Difficulty.entries.any { it.name == saved }) saved else Difficulty.NORMAL.name)
    }
    var modeName by rememberSaveable {
        val saved = prefs.getString("mode", GameMode.CLASSIC.name)
        mutableStateOf(
            if (GameMode.entries.any { it.name == saved }) saved ?: GameMode.CLASSIC.name
            else GameMode.CLASSIC.name,
        )
    }
    var language by rememberSaveable { mutableStateOf(AppLocale.savedTag(context)) }
    var showAvatarMenu by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    val difficulty = Difficulty.entries.firstOrNull { it.name == difficultyName } ?: Difficulty.NORMAL
    val mode = GameMode.entries.firstOrNull { it.name == modeName } ?: GameMode.CLASSIC

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF122038), UnoColors.Board, UnoColors.BoardDeep),
                ),
            ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(14.dp))
            UnoLogo()
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.lobby_subtitle),
                color = UnoColors.TextSecondary,
                fontSize = 11.sp,
                letterSpacing = 1.sp,
            )

            Spacer(Modifier.height(12.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(UnoColors.Panel.copy(alpha = 0.94f))
                    .border(1.dp, Color(0x33FFD166), RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SectionLabel(stringResource(R.string.lobby_nickname))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BasicTextField(
                        value = name,
                        onValueChange = { input ->
                            if (input.length <= 12 && !input.contains('\n')) name = input
                        },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = UnoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(UnoColors.Gold),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(UnoColors.PanelLight)
                            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                    // 头像选择收进昵称右侧的弹层，不再平铺一整排。
                    Box {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(UnoColors.PanelLight)
                                .border(1.5.dp, UnoColors.Gold, RoundedCornerShape(10.dp))
                                .clickable { showAvatarMenu = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(text = avatar, fontSize = 21.sp)
                        }
                    }
                }

                SectionLabel(stringResource(R.string.lobby_mode))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    GameMode.entries.forEach { option ->
                        val selected = option == mode
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) UnoColors.Gold.copy(alpha = 0.16f) else UnoColors.PanelLight,
                                )
                                .border(
                                    1.dp,
                                    if (selected) UnoColors.Gold.copy(alpha = 0.7f) else Color(0x12FFFFFF),
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable { modeName = option.name }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = modeLabel(option),
                                color = if (selected) UnoColors.Gold else UnoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = modeDesc(option),
                                color = UnoColors.TextSecondary,
                                fontSize = 9.sp,
                                lineHeight = 12.sp,
                            )
                        }
                    }
                }

                SectionLabel(stringResource(R.string.lobby_players))
                StepSetting(
                    valueText = stringResource(R.string.lobby_players_value, players),
                    onMinus = { if (players > 2) players-- },
                    onPlus = { if (players < 12) players++ },
                )

                SectionLabel(stringResource(R.string.lobby_difficulty))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Difficulty.entries.forEach { option ->
                        val selected = option.name == difficultyName
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) UnoColors.Gold.copy(alpha = 0.16f) else UnoColors.PanelLight)
                                .border(
                                    1.dp,
                                    if (selected) UnoColors.Gold.copy(alpha = 0.7f) else Color(0x12FFFFFF),
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable { difficultyName = option.name }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = difficultyLabel(option),
                                color = if (selected) UnoColors.Gold else UnoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = difficultyDesc(option),
                                color = UnoColors.TextSecondary,
                                fontSize = 9.sp,
                                lineHeight = 12.sp,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(2.dp))
                GoldButton(stringResource(R.string.lobby_start)) {
                    val finalName = name.trim().ifBlank { PlayerNames.random() }
                    prefs.edit()
                        .putString("nickname", finalName)
                        .putString("avatar", avatar)
                        .putInt("player_count", players)
                        .putString("difficulty", difficulty.name)
                        .putString("mode", mode.name)
                        .apply()
                    onStart(finalName, avatar, players, difficulty, mode)
                }
                OutlinedButton(stringResource(R.string.lobby_multiplayer)) {
                    prefs.edit()
                        .putString("nickname", name.trim().ifBlank { PlayerNames.random() })
                        .putString("avatar", avatar)
                        .apply()
                    onMultiplayer()
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = "• " + stringResource(R.string.lobby_rule_unos),
                color = UnoColors.TextSecondary,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                modifier = Modifier.widthIn(max = 460.dp),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "• " + stringResource(R.string.lobby_rule_challenge),
                color = UnoColors.TextSecondary,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                modifier = Modifier.widthIn(max = 460.dp),
            )
        }

        // 左上角设置：放在滚动列之后，保证不被整屏的 Column 抢走点击。
        Box(
            Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 12.dp, top = 8.dp)
                .size(38.dp)
                .clip(CircleShape)
                .background(UnoColors.Panel.copy(alpha = 0.9f))
                .border(1.dp, Color(0x22FFFFFF), CircleShape)
                .clickable { showSettings = true },
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "⚙", color = UnoColors.Gold, fontSize = 18.sp)
        }

        if (showAvatarMenu) {
            AvatarPickerDialog(
                selected = avatar,
                onSelect = {
                    avatar = it
                    showAvatarMenu = false
                },
                onDismiss = { showAvatarMenu = false },
            )
        }

        if (showSettings) {
            Dialog(onDismissRequest = { showSettings = false }) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = 320.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(UnoColors.Panel)
                        .border(1.dp, Color(0x33FFD166), RoundedCornerShape(20.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.lobby_settings),
                        color = UnoColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    SectionLabel(stringResource(R.string.lobby_language))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AppLocale.options.forEach { tag ->
                            val selected = tag == language
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) UnoColors.Gold.copy(alpha = 0.16f) else UnoColors.PanelLight)
                                    .border(
                                        1.dp,
                                        if (selected) UnoColors.Gold.copy(alpha = 0.7f) else Color(0x12FFFFFF),
                                        RoundedCornerShape(10.dp),
                                    )
                                    .clickable {
                                        language = tag
                                        AppLocale.save(context, tag)
                                        (context as? Activity)?.recreate()
                                    }
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = when (tag) {
                                        AppLocale.EN -> stringResource(R.string.language_en)
                                        AppLocale.ZH -> stringResource(R.string.language_zh)
                                        else -> stringResource(R.string.language_system)
                                    },
                                    color = if (selected) UnoColors.Gold else UnoColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                    OutlinedButton(stringResource(R.string.lobby_close)) { showSettings = false }
                }
            }
        }
    }
}

@Composable
private fun UnoLogo() {
    // 主界面 logo 直接复用牌背：黑底 + 红色斜椭圆 + 黄色 UNO。
    val width = 78.dp
    val height = 104.dp
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .size(width = width, height = height)
            .shadow(14.dp, shape)
            .clip(shape)
            .background(UnoColors.CardBack),
    ) {
        BackArtwork(width = width)
    }
}

@Composable
private fun AvatarPickerDialog(
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(UnoColors.Panel)
                .border(1.dp, Color(0x33FFD166), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lobby_avatar),
                    color = UnoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(text = selected, fontSize = 24.sp)
            }
            val density = LocalDensity.current
            val scrollState = rememberScrollState()
            // 打开时把当前头像滚到可见位置，免得选完再打开看不到高亮。
            LaunchedEffect(selected, scrollState.maxValue) {
                if (scrollState.maxValue <= 0) return@LaunchedEffect
                val row = (PlayerNames.avatarChoices.indexOf(selected).coerceAtLeast(0)) / 6
                val target = with(density) { ((row - 2).coerceAtLeast(0) * 41).dp.roundToPx() }
                scrollState.scrollTo(target.coerceAtMost(scrollState.maxValue))
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerNames.avatarChoices.chunked(6).forEach { rowAvatars ->
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        rowAvatars.forEach { emoji ->
                            val isSelected = emoji == selected
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) UnoColors.Gold.copy(alpha = 0.22f)
                                        else UnoColors.PanelLight,
                                    )
                                    .border(
                                        if (isSelected) 1.5.dp else 1.dp,
                                        if (isSelected) UnoColors.Gold else Color(0x16FFFFFF),
                                        RoundedCornerShape(10.dp),
                                    )
                                    .clickable { onSelect(emoji) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = emoji, fontSize = 19.sp)
                            }
                        }
                    }
                }
            }
            OutlinedButton(stringResource(R.string.lobby_close), onDismiss)
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text = text,
        color = UnoColors.Gold,
        fontSize = 11.sp,
        letterSpacing = 1.5.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun StepSetting(valueText: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = valueText,
            color = UnoColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        StepButton("−", onMinus)
        Spacer(Modifier.width(10.dp))
        StepButton("+", onPlus)
    }
}

@Composable
fun StepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(UnoColors.PanelLight)
            .border(1.dp, Color(0x22FFFFFF), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = UnoColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun GoldButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0xFFFFE9A3), UnoColors.Gold, Color(0xFFE0A800)),
                ),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = Color(0xFF241A00),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
        )
    }
}

@Composable
fun OutlinedButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(UnoColors.PanelLight)
            .border(1.dp, UnoColors.Gold.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = UnoColors.Gold,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            textAlign = TextAlign.Center,
        )
    }
}
