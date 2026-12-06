package com.hfq.uno.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoType

@Composable
fun UnoCardFace(
    card: UnoCard?,
    modifier: Modifier = Modifier,
    width: Dp = 64.dp,
    height: Dp = 92.dp,
    faceUp: Boolean = true,
    selected: Boolean = false,
    playable: Boolean = false,
    dimmed: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape((width.value * 0.14f).dp)
    val borderColor = when {
        selected -> UnoColors.Gold
        playable -> Color(0xFFFFF1B8)
        else -> Color(0xCCFFFFFF)
    }
    val borderWidth = if (selected) 3.5.dp else if (playable) 3.dp else 2.dp
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        modifier
            .size(width = width, height = height)
            .shadow(if (selected) 14.dp else 5.dp, shape)
            .clip(shape)
            .background(if (faceUp) cardBackground(card) else UnoColors.CardBack)
            .border(borderWidth, borderColor, shape)
            .then(clickModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (!faceUp || card == null) {
            CardBack(width, height)
        } else {
            if (card.isWild) {
                WildFace(card, width)
            } else {
                ColoredFace(card, width)
            }
            // 左上角小号白色牌值：手牌堆叠时只露出左侧一条也能看清。
            Text(
                text = cardCornerText(card),
                color = Color.White,
                fontSize = (width.value * 0.17f).sp,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(y = (-width.value * 0.055f).dp)
                    .padding(start = (width.value * 0.08f).dp, top = (height.value * 0.04f).dp),
            )
            if (dimmed) {
                Box(Modifier.fillMaxSize().background(Color(0x66000000)))
            }
        }
    }
}

@Composable
private fun CardBack(width: Dp, height: Dp) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(width * 0.10f)) {
            rotate(-18f) {
                drawOval(
                    color = UnoColors.Red,
                    topLeft = Offset(size.width * 0.12f, size.height * 0.22f),
                    size = Size(size.width * 0.76f, size.height * 0.56f),
                )
            }
        }
        Text(
            text = "UNO",
            color = UnoColors.CardWhite,
            fontSize = (width.value * 0.22f).sp,
            fontWeight = FontWeight.Black,
            fontFamily = FontFamily.SansSerif,
            letterSpacing = 1.sp,
        )
    }
}

@Composable
private fun ColoredFace(card: UnoCard, width: Dp) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        DiagonalWhiteOval()
        Text(
            text = cardFaceText(card),
            color = unoColor(card.color),
            fontSize = when (card.type) {
                UnoType.NUMBER -> (width.value * 0.44f).sp
                UnoType.SKIP, UnoType.REVERSE -> (width.value * 0.40f).sp
                else -> (width.value * 0.34f).sp
            },
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            fontFamily = FontFamily.SansSerif,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

@Composable
private fun WildFace(card: UnoCard, width: Dp) {
    // 万能牌：黑色牌面，中间斜椭圆由四个颜色完整铺满。
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            rotate(-45f) {
                val ovalW = size.width * 1.04f
                val ovalH = size.height * 0.50f
                val left = (size.width - ovalW) / 2f
                val top = (size.height - ovalH) / 2f
                val ellipse = Path().apply {
                    addOval(Rect(left, top, left + ovalW, top + ovalH))
                }
                clipPath(ellipse) {
                    val halfW = ovalW / 2f
                    val halfH = ovalH / 2f
                    drawRect(UnoColors.Red, Offset(left, top), Size(halfW, halfH))
                    drawRect(UnoColors.Yellow, Offset(left + halfW, top), Size(halfW, halfH))
                    drawRect(UnoColors.Blue, Offset(left, top + halfH), Size(halfW, halfH))
                    drawRect(UnoColors.Green, Offset(left + halfW, top + halfH), Size(halfW, halfH))
                }
                drawOval(
                    color = UnoColors.CardWhite,
                    topLeft = Offset(left, top),
                    size = Size(ovalW, ovalH),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}

/** 中间白色椭圆：长轴从左下到右上。 */
@Composable
private fun DiagonalWhiteOval() {
    Canvas(Modifier.fillMaxSize()) {
        rotate(-45f) {
            val ovalW = size.width * 1.04f
            val ovalH = size.height * 0.50f
            drawOval(
                color = UnoColors.CardWhite,
                topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                size = Size(ovalW, ovalH),
            )
        }
    }
}

private fun cardBackground(card: UnoCard?): Color =
    if (card == null) UnoColors.CardBack else unoColor(card.color)

/** 小牌背：白边 + 深色底 + 红色斜圈 + UNO，按比例缩小真实牌背。 */
@Composable
fun MiniCardBack(
    modifier: Modifier = Modifier,
    width: Dp = 14.dp,
    height: Dp = 20.dp,
    detailed: Boolean = true,
) {
    val shape = RoundedCornerShape((width.value * 0.14f).dp)
    Box(
        modifier
            .size(width, height)
            .clip(shape)
            .background(UnoColors.CardBack)
            .border(0.7.dp, Color(0xF2FFFFFF), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (detailed) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .padding(width * 0.08f),
            ) {
                rotate(-18f) {
                    drawOval(
                        color = UnoColors.Red,
                        topLeft = Offset(size.width * 0.10f, size.height * 0.20f),
                        size = Size(size.width * 0.80f, size.height * 0.60f),
                    )
                }
            }
            Text(
                text = "UNO",
                color = UnoColors.CardWhite,
                fontSize = (width.value * 0.28f).sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                softWrap = false,
                style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                modifier = Modifier.offset(y = (-width.value * 0.02f).dp),
            )
        }
    }
}

@Composable
fun ColorDot(color: UnoColor, size: Dp = 16.dp) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(50))
            .background(unoColor(color))
            .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(50)),
    )
}
