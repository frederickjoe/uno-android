package com.hfq.uno.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode

/** 左右切换的分段 tab：选中项金色高亮，其余透明排在深色底槽里。 */
@Composable
private fun SegmentedSwitch(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(UnoColors.PanelLight)
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val active = index == selectedIndex
            Box(
                Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) UnoColors.Gold else Color.Transparent)
                    .clickable { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (active) Color(0xFF241A00) else UnoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                )
            }
        }
    }
}

/** 游戏模式：经典 / 毫不留情。 */
@Composable
fun ModeSwitch(
    selected: GameMode,
    onSelect: (GameMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = GameMode.entries
    SegmentedSwitch(
        labels = entries.map { modeLabel(it) },
        selectedIndex = entries.indexOf(selected).coerceAtLeast(0),
        onSelect = { onSelect(entries[it]) },
        modifier = modifier,
    )
}

/** 机器人难度：轻松 / 标准 / 高手。 */
@Composable
fun DifficultySwitch(
    selected: Difficulty,
    onSelect: (Difficulty) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = Difficulty.entries
    SegmentedSwitch(
        labels = entries.map { difficultyLabel(it) },
        selectedIndex = entries.indexOf(selected).coerceAtLeast(0),
        onSelect = { onSelect(entries[it]) },
        modifier = modifier,
    )
}
