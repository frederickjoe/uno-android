package com.hfq.uno.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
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

/** 当前是不是 Show'em No Mercy：牌面用更深的颜色、黑边和四角暗角。 */
internal val LocalNoMercy = staticCompositionLocalOf { false }

/** No Mercy 牌面把原色压暗，保留色相。 */
internal fun darken(color: Color, factor: Float = 0.72f): Color =
    Color(color.red * factor, color.green * factor, color.blue * factor, color.alpha)

@Composable
fun UnoCardFace(
    card: UnoCard?,
    modifier: Modifier = Modifier,
    width: Dp = 64.dp,
    height: Dp = 92.dp,
    faceUp: Boolean = true,
    selected: Boolean = false,
    dimmed: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape((width.value * 0.115f).dp)
    val frontCard = card.takeIf { faceUp }
    val mercy = LocalNoMercy.current
    // 牌背的白边直接画在 BackArtwork 里，宽度和正面彩面四周的白边一致。
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        modifier
            .size(width = width, height = height)
            .shadow(if (selected) 16.dp else 6.dp, shape, clip = false)
            .clip(shape)
            .background(if (frontCard != null) UnoColors.CardWhite else UnoColors.CardBack)
            .then(clickModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (frontCard == null) {
            CardBack(width)
        } else {
            val cornerText = cardCornerText(frontCard)
            val reverseDrawFour = frontCard.type == UnoType.WILD_REVERSE_DRAW_FOUR
            val cornerLayout = rememberCardText(
                cornerText,
                width,
                when {
                    reverseDrawFour -> 0.115f
                    cornerText.length >= 3 -> 0.115f
                    else -> 0.17f
                },
                if (reverseDrawFour) FontWeight.Medium else FontWeight.Black,
            )
            val numberLayout = if (frontCard.type == UnoType.NUMBER) {
                rememberCardText(frontCard.number.toString(), width, 0.48f)
            } else {
                null
            }
            val centerText = when (frontCard.type) {
                UnoType.SKIP_EVERYONE -> "⟳" to 0.52f
                else -> null
            }?.let { (text, factor) -> rememberCardText(text, width, factor) }
            Canvas(Modifier.fillMaxSize()) {
                drawColoredFace(
                    color = if (frontCard.isWild) UnoColors.Wild else unoColor(frontCard.color),
                    mercy = mercy,
                )
                if (frontCard.isWild) drawWildWhiteOval(mercy) else drawSwoosh(mercy)
                if (mercy) drawCornerVignette()
                drawCenterSymbol(frontCard, numberLayout, centerText)
                drawCornerIndices(frontCard, cornerLayout, mercy)
            }
            if (dimmed) {
                Box(Modifier.fillMaxSize().background(Color(0x99000000)))
            }
        }
    }
}

/** 官方牌面：白卡底 + 内嵌彩面 + 一道斜向白色椭圆描边（swoosh）。 */
private fun DrawScope.drawColoredFace(color: Color, mercy: Boolean = false) {
    val margin = size.width * 0.055f
    val radius = CornerRadius(size.width * 0.075f)
    val faceSize = Size(size.width - margin * 2f, size.height - margin * 2f)
    // No Mercy：外框改成黑色、彩面整体压暗。
    drawRect(if (mercy) Color(0xFF09090C) else Color.White)
    drawRoundRect(if (mercy) darken(color) else color, Offset(margin, margin), faceSize, radius)
    // 彩面与白边交界处压一道极淡的暗边，接近印刷卡的层次。
    drawRoundRect(
        color = if (mercy) Color(0x44000000) else Color(0x14000000),
        topLeft = Offset(margin, margin),
        size = faceSize,
        cornerRadius = radius,
        style = Stroke(size.width * 0.006f),
    )
}

/** No Mercy 的四角暗角：中心透明，越靠角越黑。 */
private fun DrawScope.drawCornerVignette() {
    val radius = size.width * 1.05f
    drawRect(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.42f to Color.Transparent,
                1f to Color(0x99000000),
            ),
            center = Offset(size.width / 2f, size.height / 2f),
            radius = radius,
        ),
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

private fun DrawScope.drawSwoosh(mercy: Boolean = false) {
    // 白色椭圆只在彩面内部画，切线落在彩面边缘/内部，不会横穿白边。
    clipPath(facePath()) {
        rotate(-56f) {
            val ovalW = size.width * 1.22f
            val ovalH = size.height * 0.50f
            drawOval(
                color = if (mercy) Color(0xFF08080A) else Color.White,
                topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                size = Size(ovalW, ovalH),
                style = Stroke(width = size.width * 0.050f),
            )
        }
    }
}

/** 万能牌和数字牌共用同一个斜椭圆；No Mercy 的万能牌中间仍是白色。 */
private fun DrawScope.drawWildWhiteOval(mercy: Boolean = false) {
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

private fun DrawScope.drawCenterSymbol(
    card: UnoCard,
    numberLayout: TextLayoutResult?,
    extraLayout: TextLayoutResult? = null,
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    when (card.type) {
        UnoType.NUMBER -> numberLayout?.let {
            drawOutlinedText(it, center, outline = size.width * 0.020f)
        }

        UnoType.SKIP -> drawSkipIcon(center, size.width * 0.195f)
        UnoType.REVERSE -> drawReverseIcon(center, size.width * 0.230f)
        UnoType.DRAW_TWO -> drawDrawTwoIcon(center)
        UnoType.DRAW_FOUR -> drawDrawFourCenter(center)
        // 中央和角标用同一个字符，开口朝右、顺时针。
        UnoType.SKIP_EVERYONE -> extraLayout?.let {
            drawOutlinedText(it, center, outline = size.width * 0.020f)
        }
        UnoType.DISCARD_ALL -> drawDiscardAllIcon(center, size.width * 0.140f)

        UnoType.WILD -> drawWildColorEllipse(center)
        UnoType.WILD_DRAW_FOUR -> drawDrawFourCenter(center)
        UnoType.WILD_REVERSE_DRAW_FOUR -> {
            // 保留 +4 的四张彩色小牌，再把反转双箭头叠在上面。
            drawDrawFourCenter(center)
            drawReverseIcon(center, size.width * 0.128f)
        }

        UnoType.WILD_DRAW_SIX -> drawMiniCardCluster(center, count = 6)
        UnoType.WILD_DRAW_TEN -> drawMiniCardCluster(center, count = 10)

        UnoType.WILD_COLOR_ROULETTE -> {
            // 官方牌面：白色大椭圆里叠四张哭脸小牌。
            drawRouletteCluster(center, size.width * 0.255f)
        }
    }
}

private fun DrawScope.drawCornerIndices(card: UnoCard, layout: TextLayoutResult, mercy: Boolean) {
    // 普通万能牌的迷你四色角标往中间收；反转牌的双箭头比较高，也往下挪一点。
    val cornerY = when (card.type) {
        UnoType.WILD -> 0.155f
        UnoType.REVERSE -> 0.145f
        else -> 0.125f
    }
    val topLeft = Offset(size.width * 0.18f, size.height * cornerY)
    val bottomRight = Offset(size.width * 0.82f, size.height * (1f - cornerY))
    if (card.type == UnoType.WILD) {
        drawWildMiniOval(topLeft)
        drawWildMiniOval(bottomRight)
    } else if (card.type == UnoType.WILD_COLOR_ROULETTE) {
        // 官方颜色轮盘的角标是四张哭脸小牌叠在一起。
        drawRouletteCluster(topLeft, size.width * 0.058f)
        drawRouletteCluster(bottomRight, size.width * 0.058f)
    } else if (card.type == UnoType.DISCARD_ALL) {
        // 官方弃牌的角标是一小叠牌 + 从牌扇指向牌堆的箭头。
        drawDiscardAllIcon(topLeft, size.width * 0.048f)
        drawDiscardAllIcon(bottomRight, size.width * 0.048f)
    } else if (card.type == UnoType.SKIP_EVERYONE) {
        // 中央和两个角标都直接用同一个 ⟳ 字符。
        drawOutlinedText(layout, topLeft, outline = size.width * 0.010f)
        drawOutlinedText(layout, bottomRight, outline = size.width * 0.010f)
    } else if (card.type == UnoType.WILD_REVERSE_DRAW_FOUR) {
        // 万能反转 +4：小 +4 左边加一个反转双箭头。
        drawReverseDrawFourCorner(topLeft, layout, rotation = 0f)
        drawReverseDrawFourCorner(bottomRight, layout, rotation = 180f)
    } else if (card.type == UnoType.REVERSE) {
        // 反转牌的角标也用中央同一套 S 形双箭头，比中央小一号。
        val unit = size.width * 0.108f
        drawReverseIcon(topLeft, unit)
        drawReverseIcon(bottomRight, unit)
    } else {
        drawOutlinedText(layout, topLeft, outline = size.width * 0.010f)
        drawOutlinedText(layout, bottomRight, outline = size.width * 0.010f, rotation = 180f)
        // No Mercy 的 7 / 0 有自己的特殊作用，小数字下面再画一个对应图标。
        if (mercy && card.type == UnoType.NUMBER && (card.number == 0 || card.number == 7)) {
            val unit = size.width * 0.115f
            if (card.number == 7) {
                drawSwapHandsCornerIcon(topLeft, layout, unit, rotation = 0f)
                drawSwapHandsCornerIcon(bottomRight, layout, unit, rotation = 180f)
            } else {
                drawPassHandsCornerIcon(topLeft, layout, unit, rotation = 0f)
                drawPassHandsCornerIcon(bottomRight, layout, unit, rotation = 180f)
            }
        }
    }
}

/** No Mercy 7 角标：左右分开的双向换牌箭头。 */
private fun DrawScope.drawSwapHandsCornerIcon(
    numberCenter: Offset,
    layout: TextLayoutResult,
    unit: Float,
    rotation: Float,
) {
    val center = Offset(
        numberCenter.x,
        numberCenter.y + layout.size.height / 2f + size.width * 0.025f + unit * 0.24f,
    )
    val headLen = unit * 0.22f
    val headHalf = unit * 0.24f
    val shaft = unit * 0.11f
    val gap = unit * 0.10f
    val outline = unit * 0.11f
    rotate(rotation, pivot = numberCenter) {
        fun arrow(sign: Float) {
            val tipX = center.x + sign * unit * 0.5f
            val baseX = tipX - sign * headLen
            val innerX = center.x + sign * gap
            val path = Path().apply {
                moveTo(tipX, center.y)
                lineTo(baseX, center.y - headHalf)
                lineTo(baseX, center.y - shaft / 2f)
                lineTo(innerX, center.y - shaft / 2f)
                lineTo(innerX, center.y + shaft / 2f)
                lineTo(baseX, center.y + shaft / 2f)
                lineTo(baseX, center.y + headHalf)
                close()
            }
            drawPath(
                path,
                Color.Black,
                style = Stroke(width = outline * 2f, join = StrokeJoin.Round, cap = StrokeCap.Round),
            )
            drawPath(path, Color.White)
        }
        arrow(-1f)
        arrow(1f)
    }
}

/** No Mercy 0 角标：两段圆弧 + 两个箭头，表示所有手牌传给下家。 */
private fun DrawScope.drawPassHandsCornerIcon(
    numberCenter: Offset,
    layout: TextLayoutResult,
    unit: Float,
    rotation: Float,
) {
    val center = Offset(
        numberCenter.x,
        numberCenter.y + layout.size.height / 2f + size.width * 0.025f + unit * 0.36f,
    )
    val radius = unit * 0.34f
    val stroke = unit * 0.11f
    val headLen = unit * 0.20f
    val headHalf = unit * 0.16f
    val outline = unit * 0.11f
    rotate(rotation, pivot = numberCenter) {
        fun ring(start: Float, sweep: Float) {
            val topLeft = Offset(center.x - radius, center.y - radius)
            val arcSize = Size(radius * 2f, radius * 2f)
            drawArc(
                Color.Black, start, sweep, false, topLeft, arcSize,
                style = Stroke(width = stroke * 2f + outline, cap = StrokeCap.Round),
            )
            drawArc(
                Color.White, start, sweep, false, topLeft, arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        fun head(angleDeg: Float) {
            val a = angleDeg * (Math.PI / 180.0)
            val px = center.x + radius * cos(a).toFloat()
            val py = center.y + radius * sin(a).toFloat()
            // drawArc 的正角度是顺时针，终点切线为 (-sin, cos)。
            val tx = -sin(a).toFloat()
            val ty = cos(a).toFloat()
            val nx = cos(a).toFloat()
            val ny = sin(a).toFloat()
            fun triangle(scale: Float, color: Color) {
                val tip = Offset(px + tx * headLen * scale, py + ty * headLen * scale)
                val base = Offset(px - tx * headLen * 0.25f * scale, py - ty * headLen * 0.25f * scale)
                val half = headHalf * scale
                val path = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(base.x + nx * half, base.y + ny * half)
                    lineTo(base.x - nx * half, base.y - ny * half)
                    close()
                }
                drawPath(path, color)
            }
            triangle(1.55f, Color.Black)
            triangle(1f, Color.White)
        }
        ring(40f, 120f)
        ring(220f, 120f)
        head(160f)
        head(340f)
    }
}

/** 万能反转 +4 的角标：左侧反转双箭头 + 更细更小的 +4。 */
private fun DrawScope.drawReverseDrawFourCorner(
    center: Offset,
    layout: TextLayoutResult,
    rotation: Float,
) {
    rotate(rotation, pivot = center) {
        val unit = size.width * 0.080f
        // 双箭头路径的横向范围约为 -0.306u..0.612u。
        val iconW = unit * 0.918f
        val gap = size.width * 0.010f
        val textW = layout.size.width.toFloat()
        val totalW = iconW + gap + textW
        val left = center.x - totalW / 2f
        val iconCenter = Offset(left + unit * 0.306f, center.y)
        val textCenter = Offset(left + iconW + gap + textW / 2f, center.y)
        drawReverseIcon(iconCenter, unit, outlineScale = 0.10f)
        drawOutlinedText(layout, textCenter, outline = size.width * 0.008f)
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

/** 反转：官方牌上的 S 形双箭头，白色填充 + 黑色描边。 */
private fun DrawScope.drawReverseIcon(center: Offset, unit: Float, outlineScale: Float = 0.07f) {
    // 从官方反转牌描下来的单支箭头轮廓（归一化坐标，中心 0,0，y 向下）。
    // 另一支箭头直接旋转 180°，保证完全点对称。
    val shape = floatArrayOf(
        0.0191f, -0.7898f,
        0.0318f, -0.7771f,
        0.0573f, -0.7898f,
        0.6115f, -0.7834f,
        0.5350f, -0.2357f,
        0.5159f, -0.1911f,
        0.3631f, -0.3567f,
        0.0573f, -0.0892f,
        -0.2102f, 0.1146f,
        -0.2675f, 0.0446f,
        -0.3057f, -0.0701f,
        -0.3057f, -0.1338f,
        -0.2675f, -0.2484f,
        -0.1210f, -0.4076f,
        0.1401f, -0.6051f,
        0.0127f, -0.7707f,
        0.0191f, -0.7898f,
    )
    val outline = unit * outlineScale

    fun drawArrow() {
        val path = Path().apply {
            var i = 0
            while (i < shape.size) {
                val x = center.x + shape[i] * unit
                val y = center.y + shape[i + 1] * unit
                if (i == 0) moveTo(x, y) else lineTo(x, y)
                i += 2
            }
            close()
        }
        // 先画加倍的黑色描边，再用白填充盖住内侧，留下干净的外描边。
        drawPath(path, Color.Black, style = Stroke(width = outline * 2f, join = StrokeJoin.Round))
        drawPath(path, Color.White)
    }

    drawArrow()
    rotate(180f, pivot = center) { drawArrow() }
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

    drawMiniCard(center + offset)
    drawMiniCard(center - offset * 0.62f)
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

/**
 * 万能 +6 / +10 的中央图案：和 +4 一样把彩色小牌叠起来。
 * 6 张排成 3×2、10 张排成 5×2，每张略微错位和旋转，形成重叠的牌堆。
 */
private fun DrawScope.drawMiniCardCluster(center: Offset, count: Int) {
    val columns = if (count <= 6) 3 else 5
    val rows = (count + columns - 1) / columns
    val cardW = size.width * if (count <= 6) 0.135f else 0.110f
    val cardH = size.height * if (count <= 6) 0.195f else 0.165f
    val stepX = cardW * if (count <= 6) 0.70f else 0.58f
    val stepY = cardH * if (count <= 6) 0.60f else 0.60f
    val radius = CornerRadius(cardW * 0.18f)
    val outline = (size.width * 0.008f).coerceAtLeast(1f)
    val totalW = (columns - 1) * stepX + cardW
    val totalH = (rows - 1) * stepY + cardH
    val startX = center.x - totalW / 2f
    val startY = center.y - totalH / 2f
    val palette = listOf(UnoColors.Red, UnoColors.Yellow, UnoColors.Blue, UnoColors.Green)
    val angles = floatArrayOf(-11f, 7f, -4f, 9f, -8f, 5f, -10f, 4f, -6f, 8f)
    repeat(count) { index ->
        val col = index % columns
        val row = index / columns
        // 第二排整体错开一点，避免看起来像整齐的表格。
        val stagger = if (row % 2 == 1) stepX * 0.24f else 0f
        val cx = startX + col * stepX + stagger + cardW / 2f
        val cy = startY + row * stepY + cardH / 2f
        val topLeft = Offset(cx - cardW / 2f, cy - cardH / 2f)
        val color = palette[index % palette.size]
        rotate(angles[index % angles.size], pivot = Offset(cx, cy)) {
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
}

/** 颜色轮盘中央/角标的四张哭脸小牌：黄上、红左、蓝右、绿下。 */
private fun DrawScope.drawRouletteCluster(center: Offset, cardW: Float) {
    val cardH = cardW * 0.80f
    drawSadFaceCard(
        center = Offset(center.x + cardW * 0.02f, center.y - cardH * 0.55f),
        cardW = cardW,
        cardH = cardH,
        color = UnoColors.Yellow,
        rotation = -4f,
    )
    drawSadFaceCard(
        center = Offset(center.x - cardW * 0.58f, center.y + cardH * 0.02f),
        cardW = cardW,
        cardH = cardH,
        color = UnoColors.Red,
        rotation = -14f,
    )
    drawSadFaceCard(
        center = Offset(center.x + cardW * 0.60f, center.y + cardH * 0.02f),
        cardW = cardW,
        cardH = cardH,
        color = UnoColors.Blue,
        rotation = 8f,
    )
    drawSadFaceCard(
        center = Offset(center.x, center.y + cardH * 0.60f),
        cardW = cardW,
        cardH = cardH,
        color = UnoColors.Green,
        rotation = -2f,
    )
}

/** 官方弃牌图标：上方一扇白色小牌，下方一叠牌，黑色弯箭头从牌扇指向牌堆。 */
private fun DrawScope.drawDiscardAllIcon(center: Offset, cardW: Float) {
    val cardH = cardW * 1.42f
    val outline = (cardW * 0.10f).coerceAtLeast(1f)
    val radius = CornerRadius(cardW * 0.16f)

    fun whiteCard(cx: Float, cy: Float, angle: Float) {
        rotate(angle, pivot = Offset(cx, cy)) {
            val topLeft = Offset(cx - cardW / 2f, cy - cardH / 2f)
            drawRoundRect(Color.White, topLeft, Size(cardW, cardH), radius)
            drawRoundRect(
                color = Color.Black,
                topLeft = topLeft,
                size = Size(cardW, cardH),
                cornerRadius = radius,
                style = Stroke(outline),
            )
        }
    }

    // 上方扇形展开的四张牌。
    val fanY = center.y - cardH * 0.60f
    repeat(4) { i ->
        val dx = (i - 1.5f) * cardW * 0.42f
        val dy = kotlin.math.abs(i - 1.5f) * cardH * 0.06f
        whiteCard(center.x + dx, fanY + dy, -18f + i * 12f)
    }
    // 左下方一摞牌：从底往上叠，每张露出一点边。
    val stackX = center.x - cardW * 0.52f
    val stackY = center.y + cardH * 0.95f
    repeat(4) { i ->
        whiteCard(
            stackX - i * cardW * 0.04f,
            stackY - i * cardH * 0.13f,
            -6f,
        )
    }

    // 从牌扇右侧绕出去、再弯回牌堆顶部的箭头。
    val start = Offset(center.x + cardW * 0.55f, center.y + cardH * 0.02f)
    val control = Offset(center.x + cardW * 1.25f, center.y + cardH * 0.55f)
    val end = Offset(center.x - cardW * 0.05f, center.y + cardH * 0.45f)
    val curve = Path().apply {
        moveTo(start.x, start.y)
        quadraticBezierTo(control.x, control.y, end.x, end.y)
    }
    val arrowWidth = (cardW * 0.14f).coerceAtLeast(1f)
    // 细白边只用来在深色牌面上提亮，不改变黑色箭头本身。
    drawPath(curve, Color.White, style = Stroke(arrowWidth * 1.35f, cap = StrokeCap.Round))
    drawPath(curve, Color.Black, style = Stroke(arrowWidth, cap = StrokeCap.Round))

    val dir = unitVector(end.x - control.x, end.y - control.y)
    val perp = Offset(-dir.y, dir.x)
    val headLen = cardW * 0.50f
    val headHalf = cardW * 0.30f
    val base = end - dir * headLen
    val head = Path().apply {
        moveTo(end.x, end.y)
        lineTo((base + perp * headHalf).x, (base + perp * headHalf).y)
        lineTo((base - perp * headHalf).x, (base - perp * headHalf).y)
        close()
    }
    drawPath(head, Color.White, style = Stroke(arrowWidth * 0.6f, join = StrokeJoin.Round))
    drawPath(head, Color.Black)
}

/** 单张哭脸小牌：彩色圆角牌 + 黑描边 + 两只眼睛和下弯的嘴。 */
private fun DrawScope.drawSadFaceCard(
    center: Offset,
    cardW: Float,
    cardH: Float,
    color: Color,
    rotation: Float = 0f,
) {
    rotate(rotation, pivot = center) {
        val topLeft = Offset(center.x - cardW / 2f, center.y - cardH / 2f)
        val radius = CornerRadius(cardW * 0.17f)
        drawRoundRect(color, topLeft, Size(cardW, cardH), radius)
        drawRoundRect(
            color = Color.Black,
            topLeft = topLeft,
            size = Size(cardW, cardH),
            cornerRadius = radius,
            style = Stroke(cardW * 0.085f, join = StrokeJoin.Round),
        )
        val eyeRadius = cardW * 0.055f
        val eyeY = center.y - cardH * 0.13f
        val eyeDx = cardW * 0.15f
        drawCircle(Color.Black, eyeRadius, Offset(center.x - eyeDx, eyeY))
        drawCircle(Color.Black, eyeRadius, Offset(center.x + eyeDx, eyeY))
        val mouth = Path().apply {
            val left = center.x - cardW * 0.20f
            val right = center.x + cardW * 0.20f
            val bottom = center.y + cardH * 0.20f
            moveTo(left, bottom)
            quadraticBezierTo(center.x, bottom - cardH * 0.20f, right, bottom)
        }
        drawPath(
            mouth,
            Color.Black,
            style = Stroke(cardW * 0.06f, cap = StrokeCap.Round),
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

/**
 * 牌背图形：黑底 + 红色大椭圆 + 黄色 UNO 字标（黑描边、白外描边）。
 * [compact] 用于头像框里的小牌背：椭圆按比例收小，避免在 14dp 宽度下糊成一整块红。
 */
@Composable
internal fun BackArtwork(width: Dp, compact: Boolean = false) {
    val mercy = LocalNoMercy.current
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
    val mercyLayout = remember(width, measurer) {
        measurer.measure(
            text = AnnotatedString("NO MERCY"),
            style = TextStyle(
                fontSize = (width.value * 0.108f).sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.SansSerif,
                letterSpacing = (width.value * 0.004f).sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
    Canvas(Modifier.fillMaxSize()) {
        val widthPx = size.width
        // 和正面完全一致：白卡底 + 内缩 5.5% 宽的彩面，白边粗细相同。
        val margin = widthPx * 0.055f
        val radius = CornerRadius(widthPx * 0.075f)
        val innerTopLeft = Offset(margin, margin)
        val innerSize = Size(size.width - margin * 2f, size.height - margin * 2f)
        drawRect(if (mercy) Color(0xFF08080A) else UnoColors.CardWhite)
        drawRoundRect(
            if (mercy) Color(0xFF4C0B12) else UnoColors.CardBack,
            innerTopLeft,
            innerSize,
            radius,
        )
        if (mercy) {
            // 暗红色底再加一点由中心向四角的暗角，和 No Mercy 正面呼应。
            drawRect(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.35f to Color.Transparent,
                        1f to Color(0xAA000000),
                    ),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = widthPx * 1.02f,
                ),
            )
        } else {
            val face = Path().apply {
                addRoundRect(
                    RoundRect(
                        Rect(innerTopLeft, innerSize),
                        radius,
                        radius,
                        radius,
                        radius,
                    ),
                )
            }
            // 红椭圆沿用正面 swoosh 的角度；小牌背按比例收一点，避免在头像框里糊成一整块红。
            clipPath(face) {
                rotate(-56f) {
                    val ovalW = widthPx * if (compact) 0.98f else 1.22f
                    val ovalH = size.height * if (compact) 0.42f else 0.50f
                    drawOval(
                        color = UnoColors.Red,
                        topLeft = Offset((size.width - ovalW) / 2f, (size.height - ovalH) / 2f),
                        size = Size(ovalW, ovalH),
                    )
                }
            }
        }
        val center = Offset(size.width / 2f, size.height / 2f)
        if (mercy) {
            // 黑框暗红底：黄色 UNO，下方一行白字黑边的 NO MERCY。
            val unoCenter = Offset(center.x, center.y - size.height * 0.085f)
            val unoTopLeft = Offset(
                unoCenter.x - layout.size.width / 2f,
                unoCenter.y - layout.size.height / 2f,
            )
            rotate(-12f, pivot = unoCenter) {
                drawTextOutline(layout, unoTopLeft, widthPx * 0.028f, Color.White)
                drawTextOutline(layout, unoTopLeft, widthPx * 0.016f, Color.Black)
                drawText(
                    textLayoutResult = layout,
                    color = UnoColors.Yellow,
                    topLeft = unoTopLeft,
                )
            }
            val mercyTopLeft = Offset(
                center.x - mercyLayout.size.width / 2f,
                center.y + size.height * 0.135f - mercyLayout.size.height / 2f,
            )
            drawTextOutline(mercyLayout, mercyTopLeft, widthPx * 0.022f, Color.Black)
            drawText(
                textLayoutResult = mercyLayout,
                color = Color.White,
                topLeft = mercyTopLeft,
            )
        } else {
            val topLeft = Offset(
                center.x - layout.size.width / 2f,
                center.y - layout.size.height / 2f,
            )
            // UNO 字标顺着红椭圆的斜度排布。
            rotate(-32f, pivot = center) {
                drawTextOutline(layout, topLeft, widthPx * 0.030f, Color.White)
                drawTextOutline(layout, topLeft, widthPx * 0.020f, Color(0xFF121212))
                drawText(
                    textLayoutResult = layout,
                    color = UnoColors.Yellow,
                    topLeft = topLeft,
                )
            }
        }
    }
}

@Composable
private fun CardBack(width: Dp) {
    BackArtwork(width)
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
    val mercy = LocalNoMercy.current
    Box(
        modifier
            .size(width, height)
            .clip(shape)
            .background(UnoColors.CardBack)
            // 叠在下面的牌只露白边；最上面那张由 BackArtwork 自己画同等比例的白边和白卡底。
            // No Mercy 的牌背是黑框，叠牌露出的边也改成近黑色。
            .then(
                if (detailed) {
                    Modifier
                } else {
                    Modifier.border(
                        0.9.dp,
                        if (mercy) Color(0xFF08080A) else Color(0xF2FFFFFF),
                        shape,
                    )
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (detailed) {
            BackArtwork(width = width, compact = true)
        } else {
            // 叠在下面的牌虽然只露出左侧一条，也画出同样的黑框 + 牌底色。
            CardBackEdge()
        }
    }
}

/** 叠牌时露出的牌背边缘：只画外框和内层底色，不画椭圆和字标，避免每张牌都做文字测量。 */
@Composable
private fun CardBackEdge() {
    val mercy = LocalNoMercy.current
    Canvas(Modifier.fillMaxSize()) {
        val margin = size.width * 0.055f
        val radius = CornerRadius(size.width * 0.075f)
        drawRect(if (mercy) Color(0xFF08080A) else UnoColors.CardWhite)
        drawRoundRect(
            color = if (mercy) Color(0xFF4C0B12) else UnoColors.CardBack,
            topLeft = Offset(margin, margin),
            size = Size(size.width - margin * 2f, size.height - margin * 2f),
            cornerRadius = radius,
        )
    }
}

@Composable
internal fun rememberCardText(
    text: String,
    width: Dp,
    factor: Float,
    weight: FontWeight = FontWeight.Black,
): TextLayoutResult {
    val measurer = rememberTextMeasurer()
    return remember(text, width, factor, weight, measurer) {
        measurer.measure(
            text = AnnotatedString(text),
            style = TextStyle(
                fontSize = (width.value * factor).sp,
                fontWeight = weight,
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
