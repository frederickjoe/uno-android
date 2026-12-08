package com.hfq.uno.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoType
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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
    val shape = RoundedCornerShape((width.value * 0.115f).dp)
    val borderColor = when {
        selected -> UnoColors.Gold
        playable -> Color(0xFFFFE27A)
        else -> Color(0xFFE9E3D5)
    }
    val borderWidth = if (selected) 3.dp else if (playable) 2.5.dp else 1.dp
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    val frontCard = card.takeIf { faceUp }
    Box(
        modifier
            .size(width = width, height = height)
            .shadow(if (selected) 16.dp else 6.dp, shape, clip = false)
            .clip(shape)
            .background(if (frontCard != null) UnoColors.CardWhite else UnoColors.CardBack)
            .border(borderWidth, borderColor, shape)
            .then(clickModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (frontCard == null) {
            CardBack(width, height)
        } else {
            val cornerLayout = rememberCardText(cardCornerText(frontCard), width, 0.17f)
            val numberLayout = if (frontCard.type == UnoType.NUMBER) {
                rememberCardText(frontCard.number.toString(), width, 0.48f)
            } else {
                null
            }
            Canvas(Modifier.fillMaxSize()) {
                drawColoredFace(if (frontCard.isWild) UnoColors.Wild else unoColor(frontCard.color))
                if (frontCard.isWild) drawWildWhiteOval() else drawSwoosh()
                drawCenterSymbol(frontCard, numberLayout)
                drawCornerIndices(frontCard, cornerLayout)
            }
            if (dimmed) {
                Box(Modifier.fillMaxSize().background(Color(0x24000000)))
            }
        }
    }
}

/** 官方牌面：白卡底 + 内嵌彩面 + 一道斜向白色椭圆描边（swoosh）。 */
private fun DrawScope.drawColoredFace(color: Color) {
    val margin = size.width * 0.055f
    val radius = CornerRadius(size.width * 0.075f)
    val faceSize = Size(size.width - margin * 2f, size.height - margin * 2f)
    drawRoundRect(color, Offset(margin, margin), faceSize, radius)
    // 彩面与白边交界处压一道极淡的暗边，接近印刷卡的层次。
    drawRoundRect(
        color = Color(0x14000000),
        topLeft = Offset(margin, margin),
        size = faceSize,
        cornerRadius = radius,
        style = Stroke(size.width * 0.006f),
    )
}

private fun DrawScope.facePath(): Path {
    val margin = size.width * 0.055f
    val radius = size.width * 0.075f
    return Path().apply {
        addRoundRect(
            RoundRect(
                Rect(margin, margin, size.width - margin, size.height - margin),
                CornerRadius(radius),
                CornerRadius(radius),
                CornerRadius(radius),
                CornerRadius(radius),
            ),
        )
    }
}

private fun DrawScope.drawSwoosh() {
    // 白色椭圆只在彩面内部画，切线落在彩面边缘/内部，不会横穿白边。
    clipPath(facePath()) {
        rotate(-56f) {
            val ovalW = size.width * 1.22f
            val ovalH = size.height * 0.50f
            drawOval(
                color = Color.White,
                topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                size = Size(ovalW, ovalH),
                style = Stroke(width = size.width * 0.050f),
            )
        }
    }
}

/** 万能牌和数字牌共用同一个斜椭圆，只是这里用白色填充。 */
private fun DrawScope.drawWildWhiteOval() {
    clipPath(facePath()) {
        rotate(-56f) {
            val ovalW = size.width * 1.22f
            val ovalH = size.height * 0.50f
            drawOval(
                color = Color.White,
                topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                size = Size(ovalW, ovalH),
            )
        }
    }
}

private fun DrawScope.drawCenterSymbol(card: UnoCard, numberLayout: TextLayoutResult?) {
    val center = Offset(size.width / 2f, size.height / 2f)
    when (card.type) {
        UnoType.NUMBER -> numberLayout?.let {
            drawOutlinedText(it, center, outline = size.width * 0.020f)
        }

        UnoType.SKIP -> drawSkipIcon(center, size.width * 0.195f)
        UnoType.REVERSE -> drawReverseIcon(center, size.width * 0.145f)
        UnoType.DRAW_TWO -> drawDrawTwoIcon(center)
        UnoType.WILD -> drawWildColorEllipse(center)
        UnoType.WILD_DRAW_FOUR -> drawDrawFourCenter(center)
    }
}

private fun DrawScope.drawCornerIndices(card: UnoCard, layout: TextLayoutResult) {
    // 只有普通万能牌的迷你四色角标往中间收；+4 的角标保持原样。
    val cornerY = if (card.type == UnoType.WILD) 0.155f else 0.125f
    val topLeft = Offset(size.width * 0.18f, size.height * cornerY)
    val bottomRight = Offset(size.width * 0.82f, size.height * (1f - cornerY))
    if (card.type == UnoType.WILD) {
        drawWildMiniOval(topLeft)
        drawWildMiniOval(bottomRight)
    } else {
        drawOutlinedText(layout, topLeft, outline = size.width * 0.010f)
        drawOutlinedText(layout, bottomRight, outline = size.width * 0.010f, rotation = 180f)
    }
}

/** 白色字 + 向外扩的黑色描边，白色笔画保持完整（居中描边会把细笔画吃空）。 */
private fun DrawScope.drawOutlinedText(
    layout: TextLayoutResult,
    center: Offset,
    outline: Float,
    fill: Color = Color.White,
    rotation: Float = 0f,
) {
    val topLeft = Offset(
        center.x - layout.size.width / 2f,
        center.y - layout.size.height / 2f,
    )
    val drawBlock: DrawScope.() -> Unit = {
        drawTextOutline(layout, topLeft, outline, Color.Black)
        drawText(
            textLayoutResult = layout,
            color = fill,
            topLeft = topLeft,
        )
    }
    if (rotation == 0f) drawBlock() else rotate(rotation, pivot = center) { drawBlock() }
}

/**
 * 把同一段文字向四周平移多份叠成外描边；不用 Stroke，
 * 否则居中描边会把细笔画从里面吃空。
 */
private fun DrawScope.drawTextOutline(
    layout: TextLayoutResult,
    topLeft: Offset,
    radius: Float,
    color: Color,
) {
    OUTLINE_DIRECTIONS.forEach { dir ->
        drawText(
            textLayoutResult = layout,
            color = color,
            topLeft = Offset(topLeft.x + dir.x * radius, topLeft.y + dir.y * radius),
        )
    }
}

private val OUTLINE_DIRECTIONS: List<Offset> = buildList {
    val steps = 16
    for (i in 0 until steps) {
        val angle = i * 2.0 * Math.PI / steps
        add(Offset(cos(angle).toFloat(), sin(angle).toFloat()))
    }
}

/** 禁止：白色圆环 + 白色斜杠，整体一圈黑描边，圆内保留牌底色。 */
private fun DrawScope.drawSkipIcon(center: Offset, radius: Float) {
    // 与数字牌中央牌值的 0.020w 描边保持一致。
    val outline = radius * 0.10f
    val ringWidth = radius * 0.17f
    val innerRadius = radius - outline - ringWidth
    val outer = Path().apply {
        addOval(Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius))
    }
    val inner = Path().apply {
        addOval(
            Rect(
                center.x - innerRadius,
                center.y - innerRadius,
                center.x + innerRadius,
                center.y + innerRadius,
            ),
        )
    }
    val ring = Path().apply { op(outer, inner, PathOperation.Difference) }

    // 斜杠从下左到上右，裁到外圆内再与圆环合并。
    val bar = radius * 0.30f
    val dir = unitVector(1f, -1f)
    val perp = unitVector(1f, 1f)
    val slashRaw = Path().apply {
        val a = center + dir * radius + perp * (bar / 2f)
        val b = center + dir * radius - perp * (bar / 2f)
        val c = center - dir * radius - perp * (bar / 2f)
        val d = center - dir * radius + perp * (bar / 2f)
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        lineTo(c.x, c.y)
        lineTo(d.x, d.y)
        close()
    }
    val slash = Path().apply { op(slashRaw, outer, PathOperation.Intersect) }
    val combined = Path().apply { op(ring, slash, PathOperation.Union) }

    drawPath(
        path = combined,
        color = Color.Black,
        style = Stroke(width = outline * 2f, join = StrokeJoin.Round),
    )
    drawPath(path = combined, color = Color.White)
}

/** 反转：两支白色块状箭头，黑描边，一上右下左。 */
private fun DrawScope.drawReverseIcon(center: Offset, unit: Float, outlineScale: Float = 0.17f) {
    val dir = unitVector(1f, -1f)
    val perp = unitVector(1f, 1f)
    val offset = unit * 0.30f
    val length = unit * 1.95f
    val shaft = unit * 0.44f
    val headW = unit * 0.92f
    val headL = unit * 0.66f
    val outline = unit * outlineScale
    drawArrow(center - perp * offset, dir, length, shaft, headW, headL, outline)
    drawArrow(center + perp * offset, Offset(-dir.x, -dir.y), length, shaft, headW, headL, outline)
}

private fun DrawScope.drawArrow(
    center: Offset,
    dir: Offset,
    length: Float,
    shaft: Float,
    headW: Float,
    headL: Float,
    outline: Float,
) {
    val perp = Offset(-dir.y, dir.x)
    val half = length / 2f
    val tail = center - dir * half
    val tip = center + dir * half
    val neck = tip - dir * headL

    fun point(base: Offset, lateral: Float): Offset = base + perp * lateral

    val path = Path().apply {
        val a = point(tail, shaft / 2f)
        val b = point(neck, shaft / 2f)
        val c = point(neck, headW / 2f)
        val d = point(neck, -headW / 2f)
        val e = point(neck, -shaft / 2f)
        val f = point(tail, -shaft / 2f)
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        lineTo(c.x, c.y)
        lineTo(tip.x, tip.y)
        lineTo(d.x, d.y)
        lineTo(e.x, e.y)
        lineTo(f.x, f.y)
        close()
    }
    drawPath(path, Color.White)
    drawPath(path, Color.Black, style = Stroke(width = outline, join = StrokeJoin.Round, cap = StrokeCap.Round))
}

/** +2：两张叠在一起的白色小卡牌。 */
private fun DrawScope.drawDrawTwoIcon(center: Offset) {
    val cardW = size.width * 0.20f
    val cardH = size.height * 0.26f
    val radius = CornerRadius(cardW * 0.20f)
    val outline = size.width * 0.026f
    val offset = Offset(cardW * 0.36f, -cardH * 0.21f)

    fun drawMiniCard(c: Offset) {
        val topLeft = Offset(c.x - cardW / 2f, c.y - cardH / 2f)
        drawRoundRect(Color.White, topLeft, Size(cardW, cardH), radius)
        drawRoundRect(
            color = Color.Black,
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = radius,
            style = Stroke(outline),
        )
    }

    rotate(-24f, pivot = center) {
        drawMiniCard(center + offset)
        drawMiniCard(center - offset * 0.62f)
    }
}

/** 四色椭圆：斜椭圆整体 -56°，竖向分隔线随椭圆倾斜，横向分隔线保持水平。 */
private fun DrawScope.drawWildColorEllipse(center: Offset) {
    drawTiltedColorOval(
        center = center,
        ovalW = size.width * 1.10f,
        ovalH = size.height * 0.42f,
        separator = size.width * 0.022f,
        rotation = -56f,
        // 主椭圆横长，分隔线沿长轴（左上到右下 -> 右上到左下）。
        splitAlongXAxis = true,
    )
}

private fun DrawScope.drawTiltedColorOval(
    center: Offset,
    ovalW: Float,
    ovalH: Float,
    separator: Float,
    rotation: Float = -56f,
    splitAlongXAxis: Boolean = true,
) {
    val rect = Rect(
        center.x - ovalW / 2f,
        center.y - ovalH / 2f,
        center.x + ovalW / 2f,
        center.y + ovalH / 2f,
    )
    val ellipse = Path().apply { addOval(rect) }
    val matrix = Matrix().apply {
        translate(center.x, center.y)
        rotateZ(rotation)
        translate(-center.x, -center.y)
    }
    ellipse.transform(matrix)
    // 填充矩形要比画布大，否则旋转后四角会漏出黑边。
    val over = size.width * 2f
    clipPath(ellipse) {
        if (splitAlongXAxis) {
            // 长轴水平：上下两半再按长轴切成红/蓝、黄/绿。
            clipRect(0f, 0f, size.width, center.y) {
                rotate(rotation, pivot = center) {
                    drawRect(UnoColors.Red, Offset(-over, -over), Size(over * 2f, over + center.y))
                    drawRect(UnoColors.Blue, Offset(-over, center.y), Size(over * 2f, over * 2f))
                }
            }
            clipRect(0f, center.y, size.width, size.height) {
                rotate(rotation, pivot = center) {
                    drawRect(UnoColors.Yellow, Offset(-over, -over), Size(over * 2f, over + center.y))
                    drawRect(UnoColors.Green, Offset(-over, center.y), Size(over * 2f, over * 2f))
                }
            }
            // 斜线沿长轴：左下到右上（也就是右上到左下）。
            rotate(rotation, pivot = center) {
                drawLine(Color.White, Offset(-over, center.y), Offset(over, center.y), separator)
            }
        } else {
            // 长轴竖直（角标小椭圆）：左右两半再按长轴切成红/蓝、黄/绿。
            clipRect(0f, 0f, size.width, center.y) {
                rotate(rotation, pivot = center) {
                    drawRect(UnoColors.Red, Offset(-over, -over), Size(over + center.x, over * 2f))
                    drawRect(UnoColors.Blue, Offset(center.x, -over), Size(over * 2f, over * 2f))
                }
            }
            clipRect(0f, center.y, size.width, size.height) {
                rotate(rotation, pivot = center) {
                    drawRect(UnoColors.Yellow, Offset(-over, -over), Size(over + center.x, over * 2f))
                    drawRect(UnoColors.Green, Offset(center.x, -over), Size(over * 2f, over * 2f))
                }
            }
            rotate(rotation, pivot = center) {
                drawLine(Color.White, Offset(center.x, -over), Offset(center.x, over), separator)
            }
        }
        // 横线始终保持水平。
        drawLine(Color.White, Offset(-over, center.y), Offset(over, center.y), separator)
    }
}

/** +4：白色大斜椭圆里叠四张彩色小牌。 */
private fun DrawScope.drawDrawFourCenter(center: Offset) {
    val cardW = size.width * 0.15f
    val cardH = size.height * 0.22f
    val radius = CornerRadius(size.width * 0.022f)
    val outline = size.width * 0.015f
    // 沿斜椭圆长轴排成一条斜线，从后往前画：绿、黄、蓝、红。
    val pieces = listOf(
        Triple(UnoColors.Green, -0.13f, 0.09f),
        Triple(UnoColors.Yellow, 0.125f, -0.09f),
        Triple(UnoColors.Blue, -0.045f, 0.03f),
        Triple(UnoColors.Red, 0.04f, -0.03f),
    )
    pieces.forEach { (color, dx, dy) ->
        val c = Offset(center.x + size.width * dx, center.y + size.height * dy)
        val topLeft = Offset(c.x - cardW / 2f, c.y - cardH / 2f)
        drawRoundRect(color, topLeft, Size(cardW, cardH), radius)
        drawRoundRect(
            color = Color.Black,
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = radius,
            style = Stroke(outline),
        )
    }
}

/** 万能牌左上/右下角的迷你四色椭圆，跟着主斜椭圆一起倾斜。 */
private fun DrawScope.drawWildMiniOval(center: Offset) {
    val ovalW = size.width * 0.11f
    val ovalH = size.height * 0.145f
    rotate(34f, pivot = center) {
        drawOval(
            color = Color.White,
            topLeft = Offset(center.x - ovalW * 0.62f, center.y - ovalH * 0.62f),
            size = Size(ovalW * 1.24f, ovalH * 1.24f),
        )
    }
    drawTiltedColorOval(
        center = center,
        ovalW = ovalW,
        ovalH = ovalH,
        separator = size.width * 0.008f,
        rotation = 34f,
        // 角标小椭圆竖长，长轴转到大斜椭圆同一角度。
        splitAlongXAxis = false,
    )
}

/** 牌背：黑底 + 红色大椭圆 + 黄色 UNO 字标（黑描边、白外描边）。 */
@Composable
private fun CardBack(width: Dp, height: Dp) {
    val measurer = rememberTextMeasurer()
    val layout = remember(width, measurer) {
        measurer.measure(
            text = AnnotatedString("UNO"),
            style = TextStyle(
                fontSize = (width.value * 0.34f).sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.SansSerif,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
    Canvas(Modifier.fillMaxSize()) {
        rotate(-40f) {
            val ovalW = size.width * 1.5f
            val ovalH = size.height * 0.52f
            drawOval(
                color = UnoColors.Red,
                topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                size = Size(ovalW, ovalH),
            )
        }
        val center = Offset(size.width / 2f, size.height / 2f)
        val topLeft = Offset(
            center.x - layout.size.width / 2f,
            center.y - layout.size.height / 2f,
        )
        rotate(-8f, pivot = center) {
            drawTextOutline(layout, topLeft, size.width * 0.030f, Color.White)
            drawTextOutline(layout, topLeft, size.width * 0.020f, Color(0xFF121212))
            drawText(
                textLayoutResult = layout,
                color = UnoColors.Yellow,
                topLeft = topLeft,
            )
        }
    }
}

/** 小牌背：黑底 + 红椭圆 + 黄色 UNO，按比例缩小真实牌背。 */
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
            Canvas(Modifier.fillMaxSize()) {
                rotate(-40f) {
                    val ovalW = size.width * 1.5f
                    val ovalH = size.height * 0.52f
                    drawOval(
                        color = UnoColors.Red,
                        topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                        size = Size(ovalW, ovalH),
                    )
                }
            }
            Text(
                text = "UNO",
                color = UnoColors.Yellow,
                fontSize = (width.value * 0.32f).sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                softWrap = false,
                style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                modifier = Modifier
                    .offset(x = (width.value * 0.04f).dp, y = (-width.value * 0.18f).dp)
                    .rotate(-8f),
            )
        }
    }
}

@Composable
internal fun rememberCardText(text: String, width: Dp, factor: Float): TextLayoutResult {
    val measurer = rememberTextMeasurer()
    return remember(text, width, factor, measurer) {
        measurer.measure(
            text = AnnotatedString(text),
            style = TextStyle(
                fontSize = (width.value * factor).sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.SansSerif,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun unitVector(x: Float, y: Float): Offset {
    val length = sqrt(x * x + y * y)
    return Offset(x / length, y / length)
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

/** 万能牌的四色斜椭圆；主界面 logo 也复用这套图案。 */
@Composable
internal fun WildOval(modifier: Modifier = Modifier) {
    Canvas(modifier) {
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
                drawRect(UnoColors.Blue, Offset(left + halfW, top), Size(halfW, halfH))
                drawRect(UnoColors.Yellow, Offset(left, top + halfH), Size(halfW, halfH))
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
