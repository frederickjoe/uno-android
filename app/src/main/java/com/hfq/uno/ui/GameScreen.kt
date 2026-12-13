package com.hfq.uno.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.window.Dialog
import com.hfq.uno.R
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoType

/** 手牌叠放时每张至少露出的宽度，保证左上角白色牌值仍然看得清。 */
private val MIN_HAND_STEP = 21.dp

/** 真正的椭圆牌桌（CircleShape 在非正方形里会变成胶囊形）。 */
private object TableShape : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val path = Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) }
        return Outline.Generic(path)
    }
}

/** 桌沿辉光用的高亮色：比牌面色更亮更饱和，在深色木边和背景上都看得清。 */
private fun glowColorFor(color: UnoColor): Color = when (color) {
    UnoColor.RED -> Color(0xFFFF5A5A)
    UnoColor.YELLOW -> Color(0xFFFFD54A)
    UnoColor.GREEN -> Color(0xFF4ADE80)
    UnoColor.BLUE -> Color(0xFF5AA2FF)
    UnoColor.WILD -> UnoColors.Gold
}

/** 牌桌外的页面背景跟随当前牌色，蓝色就是原来的深蓝。 */
private fun boardTint(color: UnoColor): List<Color> = when (color) {
    UnoColor.RED -> listOf(Color(0xFF3A141C), Color(0xFF1E0A10), Color(0xFF0E0407))
    UnoColor.YELLOW -> listOf(Color(0xFF3A2D0C), Color(0xFF201906), Color(0xFF0E0A02))
    UnoColor.GREEN -> listOf(Color(0xFF10371F), Color(0xFF081D11), Color(0xFF030E08))
    UnoColor.BLUE, UnoColor.WILD -> listOf(Color(0xFF122039), Color(0xFF08111F), Color(0xFF040A13))
}

/**
 * 桌沿辉光的 Paint/Shader 持有者：着色器只在颜色或尺寸变化时重建，
 * 逐帧只更新旋转矩阵，避免每帧分配。
 */
private class GlowRingShaders {
    val sine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val erase = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    }
    val rotate = android.graphics.Matrix()
    val rect = android.graphics.RectF()
    private var sineKey: Any? = null
    private var eraseKey: Any? = null

    /** 整圈明暗按三条完整正弦曲线分布（cos 采样，三个周期），在 [minAlpha] 与 [peakAlpha] 之间柔和起伏。 */
    fun updateSine(
        color: Color,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        minAlpha: Float,
        peakAlpha: Float,
    ) {
        val key = listOf(color.toArgb(), w, h, minAlpha, peakAlpha)
        if (sineKey == key) return
        sineKey = key
        val n = 96
        val colors = IntArray(n + 1)
        val positions = FloatArray(n + 1)
        for (i in 0..n) {
            val t = i.toFloat() / n
            positions[i] = t
            val s = 0.5f + 0.5f * cos(2.0 * PI * 3 * t).toFloat()
            colors[i] = color.copy(alpha = minAlpha + (peakAlpha - minAlpha) * s).toArgb()
        }
        sine.shader = android.graphics.SweepGradient(cx, cy, colors, positions)
    }

    /**
     * 径向渐变擦除（在按椭圆缩放的画布上画单位圆）：
     * 台面以内全部擦掉；桌沿轮廓处全保留；向外平滑衰减，到光带外沿减到 0。
     * rampPx 是贴着桌沿的内侧软边宽度，让光带内沿柔和地压在木边上。
     */
    fun updateErase(w: Float, h: Float, band: Float, rampPx: Float) {
        if (eraseKey == w to h) return
        eraseKey = w to h
        val rAvg = (w / 2f + h / 2f) / 2f + band
        val rim = (1f - band / rAvg).coerceIn(0.05f, 0.95f)
        val rest = 1f - rim
        val colors = intArrayOf(
            Color.White.toArgb(),
            Color.White.toArgb(),
            Color.White.copy(alpha = 0f).toArgb(),
            Color.White.copy(alpha = 0.35f).toArgb(),
            Color.White.copy(alpha = 0.62f).toArgb(),
            Color.White.copy(alpha = 0.85f).toArgb(),
            Color.White.toArgb(),
            Color.White.toArgb(),
        )
        val stops = floatArrayOf(
            0f,
            (rim - rampPx / rAvg).coerceAtLeast(0f),
            rim,
            rim + 0.22f * rest,
            rim + 0.45f * rest,
            rim + 0.65f * rest,
            rim + 0.85f * rest,
            1f,
        )
        erase.shader = android.graphics.RadialGradient(
            0f, 0f, 1f, colors, stops, android.graphics.Shader.TileMode.CLAMP,
        )
    }
}

/**
 * 沿椭圆/圆形外沿向外发光的动态辉光：整圈都有光，明暗沿圆周按三条正弦曲线分布，
 * 最亮处贴着轮廓、向外渐隐成柔和光晕，随时间绕轮廓旋转，转向跟随出牌方向；
 * 颜色跟随当前牌色。[ovalInset] 用来在更大的画布内缩出真正发光的轮廓（例如按钮）。
 */
@Composable
private fun GlowRing(
    glowColor: Color,
    clockwise: Boolean,
    bandDp: Dp = 15.dp,
    ovalInset: Dp = 0.dp,
    minAlpha: Float = 0.14f,
    peakAlpha: Float = 0.62f,
    modifier: Modifier = Modifier,
) {
    val phase = remember { mutableFloatStateOf(0f) }
    val animatedColor by animateColorAsState(
        targetValue = glowColor,
        animationSpec = tween(durationMillis = 450),
        label = "glowRingColor",
    )
    LaunchedEffect(clockwise) {
        val dir = if (clockwise) 1f else -1f
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val dt = (now - last) / 1_000_000_000f
                    phase.floatValue = (phase.floatValue + 110f * dt * dir).mod(360f)
                }
                last = now
            }
        }
    }
    val shaders = remember { GlowRingShaders() }
    Canvas(modifier) {
        val band = bandDp.toPx() // 光带宽度：从轮廓向外渐隐的范围
        val inset = ovalInset.toPx()
        val w = size.width - inset * 2f
        val h = size.height - inset * 2f
        val cx = size.width / 2f
        val cy = size.height / 2f
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            // 光带向轮廓外延伸 band，层边界和填充椭圆都要外扩，别被画布边界裁掉。
            shaders.rect.set(inset - band, inset - band, inset + w + band, inset + h + band)
            val saveCount = native.saveLayer(shaders.rect, null)
            // 1) 用正弦明暗的 sweep 渐变填满轮廓，再旋转渐变让最亮处绕轮廓转动。
            shaders.updateSine(animatedColor, cx, cy, w, h, minAlpha, peakAlpha)
            shaders.rotate.setRotate(phase.floatValue, cx, cy)
            shaders.sine.shader?.setLocalMatrix(shaders.rotate)
            native.drawOval(shaders.rect, shaders.sine)
            // 2) 径向渐变擦除：轮廓以内和光带外沿都擦掉，只留轮廓向外的一圈柔和光晕。
            shaders.updateErase(w, h, band, 2.dp.toPx())
            native.save()
            native.translate(cx, cy)
            native.scale(w / 2f + band, h / 2f + band)
            native.drawCircle(0f, 0f, 1f, shaders.erase)
            native.restore()
            native.restoreToCount(saveCount)
        }
    }
}

/** 圆润的五角星，用于胜场 badge。 */
private object StarShape : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val outer = minOf(size.width, size.height) / 2f
        val inner = outer * 0.55f
        val points = (0 until 10).map { i ->
            val radius = if (i % 2 == 0) outer else inner
            val angle = Math.toRadians(-90.0 + i * 36.0)
            Offset(
                x = cx + (radius * cos(angle)).toFloat(),
                y = cy + (radius * sin(angle)).toFloat(),
            )
        }
        // 在每个顶点两侧各取一点，用二次贝塞尔把尖角磨圆。
        val cut = 0.28f
        fun enter(i: Int): Offset {
            val cur = points[i]
            val prev = points[(i + points.size - 1) % points.size]
            return Offset(cur.x + (prev.x - cur.x) * cut, cur.y + (prev.y - cur.y) * cut)
        }
        fun exit(i: Int): Offset {
            val cur = points[i]
            val next = points[(i + 1) % points.size]
            return Offset(cur.x + (next.x - cur.x) * cut, cur.y + (next.y - cur.y) * cut)
        }
        val path = Path()
        val firstExit = exit(0)
        path.moveTo(firstExit.x, firstExit.y)
        for (i in 1 until points.size) {
            val enter = enter(i)
            path.lineTo(enter.x, enter.y)
            val vertex = points[i]
            val exit = exit(i)
            path.quadraticBezierTo(vertex.x, vertex.y, exit.x, exit.y)
        }
        val firstEnter = enter(0)
        path.lineTo(firstEnter.x, firstEnter.y)
        path.quadraticBezierTo(points[0].x, points[0].y, firstExit.x, firstExit.y)
        path.close()
        return Outline.Generic(path)
    }
}

@Composable
fun GameScreen(
    ui: GameUi,
    onPlayCard: (Int, UnoColor?) -> Unit,
    onDraw: () -> Unit,
    onPass: () -> Unit,
    onCallUno: () -> Unit,
    onCatchUno: (Int) -> Unit,
    onRespondChallenge: (Boolean) -> Unit,
    onSwapTarget: (Int) -> Unit,
    onRouletteColor: (UnoColor) -> Unit,
    onNextRound: () -> Unit,
    onLeave: () -> Unit,
) {
    var selectedIndex by rememberSaveable(ui.roundNumber) { mutableStateOf(-1) }
    var wildIndex by remember { mutableStateOf<Int?>(null) }
    var showLeaveConfirm by remember { mutableStateOf(false) }
    var logExpanded by rememberSaveable { mutableStateOf(false) }
    // 牌堆 / 顶牌在容器里的真实位置：飞牌动画直接落到它们身上，避免布局变化时对不齐。
    var containerOrigin by remember { mutableStateOf(Offset.Zero) }
    var drawPileCenter by remember { mutableStateOf<Offset?>(null) }
    var discardCenter by remember { mutableStateOf<Offset?>(null) }
    // 每个座位头像框里那叠迷你手牌的真实中心，换牌动画从/到这里起飞和落地。
    val seatStackCenters = remember { mutableStateMapOf<Int, Offset>() }
    val density = LocalDensity.current

    BackHandler { showLeaveConfirm = true }

    val playable = remember(ui.myHand, ui.playableIndices, ui.afterDrawSeat, ui.mySeat, ui.afterDrawCardIndex) {
        if (ui.afterDrawSeat == ui.mySeat) {
            if (ui.afterDrawCardIndex in ui.myHand.indices) setOf(ui.afterDrawCardIndex) else emptySet()
        } else {
            ui.playableIndices
        }
    }

    // 页面背景跟随当前牌色；蓝色保持原来的深蓝。
    val tint = boardTint(ui.currentColor)
    val boardTop by animateColorAsState(
        targetValue = tint[0],
        animationSpec = tween(durationMillis = 550),
        label = "boardTop",
    )
    val boardMid by animateColorAsState(
        targetValue = tint[1],
        animationSpec = tween(durationMillis = 550),
        label = "boardMid",
    )
    val boardBottom by animateColorAsState(
        targetValue = tint[2],
        animationSpec = tween(durationMillis = 550),
        label = "boardBottom",
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(boardTop, boardMid, boardBottom)),
            ),
    ) {
        CompositionLocalProvider(LocalNoMercy provides ui.noMercy) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            TopBar(ui = ui, onLeave = { showLeaveConfirm = true })

            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .onGloballyPositioned { containerOrigin = it.positionInRoot() },
            ) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.94f)
                        .fillMaxHeight(0.93f)
                        .shadow(22.dp, TableShape, clip = false),
                ) {
                    // 木质外圈：暖棕渐变 + 金色包边。
                    Box(
                        Modifier
                            .matchParentSize()
                            .clip(TableShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        Color(0xFF3A2418),
                                        Color(0xFF573723),
                                        Color(0xFF241309),
                                        Color(0xFF412A1B),
                                    ),
                                ),
                            )
                            .border(2.dp, Color(0x99E8C27A), TableShape),
                    )
                    // 木边内侧的一圈暗线，做出包边厚度。
                    Box(
                        Modifier
                            .matchParentSize()
                            .padding(3.dp)
                            .border(1.dp, Color(0x552A1608), TableShape),
                    )
                    // 绿色台呢。
                    Box(
                        Modifier
                            .matchParentSize()
                            .padding(13.dp)
                            .clip(TableShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        Color(0xFF2F7D4F),
                                        Color(0xFF1E5A37),
                                        Color(0xFF0E3621),
                                    ),
                                ),
                            ),
                    )
                    // 木边与台呢之间的金色细线。
                    Box(
                        Modifier
                            .matchParentSize()
                            .padding(12.dp)
                            .border(1.dp, Color(0x77FFD166), TableShape),
                    )
                    // 台呢上淡淡的装饰圈。
                    Box(
                        Modifier
                            .matchParentSize()
                            .padding(28.dp)
                            .border(1.dp, Color(0x1AFFFFFF), TableShape),
                    )
                    // 桌沿动态辉光：颜色=当前牌色，转向=出牌方向。
                    GlowRing(
                        glowColor = glowColorFor(ui.currentColor),
                        clockwise = ui.direction > 0,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                // 先画座位环，再画牌桌中央：中央的黄色提示文字永远盖在头像框/迷你手牌上面，
                // 不会出现被两边的迷你牌堆挡住的情况。
                SeatRing(
                    ui = ui,
                    onCatchUno = onCatchUno,
                    containerWidth = maxWidth,
                    containerHeight = maxHeight,
                    onStackCenter = { seat, offset -> seatStackCenters[seat] = offset },
                )
                // 摸牌的飞行层压在中央提示文字下面：罚抽很多张时，
                // 一张张飞向自己的牌不会把黄色提示文字盖住。
                CardFlightLayer(
                    ui = ui,
                    containerWidth = maxWidth,
                    containerHeight = maxHeight,
                    drawPileCenter = drawPileCenter?.toContainerDp(containerOrigin, density),
                    discardCenter = discardCenter?.toContainerDp(containerOrigin, density),
                    stackCenters = seatStackCenters.mapValues { (_, offset) ->
                        offset.toContainerDp(containerOrigin, density)
                    },
                    drawOnly = true,
                )
                CenterTable(
                    ui = ui,
                    onDraw = onDraw,
                    onPileCenters = { draw, discard ->
                        drawPileCenter = draw
                        discardCenter = discard
                    },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(max = 300.dp),
                )
                // 出牌/换牌仍然在中央牌桌上面，出牌落点能准确盖到顶牌。
                CardFlightLayer(
                    ui = ui,
                    containerWidth = maxWidth,
                    containerHeight = maxHeight,
                    drawPileCenter = drawPileCenter?.toContainerDp(containerOrigin, density),
                    discardCenter = discardCenter?.toContainerDp(containerOrigin, density),
                    stackCenters = seatStackCenters.mapValues { (_, offset) ->
                        offset.toContainerDp(containerOrigin, density)
                    },
                    drawOnly = false,
                )
                UnoCallBurst(
                    ui = ui,
                    containerWidth = maxWidth,
                    containerHeight = maxHeight,
                )
                // 左上角日志：收起时只有一行标题，展开可滚动查看整局记录。
                ActionLogPanel(
                    lines = ui.log,
                    expanded = logExpanded,
                    onToggle = { logExpanded = !logExpanded },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 4.dp, top = 4.dp)
                        .zIndex(450f),
                )
            }

            MyArea(
                ui = ui,
                playable = playable,
                selectedIndex = selectedIndex,
                onSelect = { index ->
                    if (index in playable) selectedIndex = index else selectedIndex = -1
                },
                onPlaySelected = {
                    val index = selectedIndex
                    val card = ui.myHand.getOrNull(index)
                    if (card == null) {
                        selectedIndex = -1
                    } else if (card.isWild && card.type != UnoType.WILD_COLOR_ROULETTE) {
                        wildIndex = index
                    } else {
                        onPlayCard(index, null)
                        selectedIndex = -1
                    }
                },
                onDraw = {
                    selectedIndex = -1
                    onDraw()
                },
                onPass = {
                    selectedIndex = -1
                    onPass()
                },
            )
        }

        // 自己剩一张且没喊 UNO：屏幕中央的大按钮。飞行动画期间也保持显示，
        // 否则机器人连续出牌时按钮会不停闪烁，根本点不到。
        if (ui.needsMyUnoCall && !ui.roundOver) {
            // 外层留出光带宽度，按钮本体居中；辉光颜色跟随当前牌色。
            val glowBand = 18.dp
            Box(
                Modifier
                    .align(Alignment.Center)
                    .offset(y = (-24).dp)
                    .size(112.dp + glowBand * 2),
                contentAlignment = Alignment.Center,
            ) {
                GlowRing(
                    glowColor = glowColorFor(ui.currentColor),
                    clockwise = ui.direction > 0,
                    bandDp = glowBand,
                    ovalInset = glowBand,
                    minAlpha = 0.34f,
                    peakAlpha = 1f,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    Modifier
                        .size(112.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(Color(0xFFFF6B6B), UnoColors.Red, Color(0xFF8E1B26)),
                            ),
                        )
                        .border(4.dp, Color(0xFFFFF1B8), CircleShape)
                        .clickable { onCallUno() },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "UNO!",
                            color = Color.White,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Black,
                        )
                        Text(
                            text = stringResource(R.string.game_uno_center),
                            color = Color(0xFFFFE9A3),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        ui.challenge?.let { challenge ->
            if (challenge.targetSeat == ui.mySeat) {
                // 收到 +4：不用弹窗，把接受/挑战按钮固定在屏幕最底下。
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ChallengeSheet(ui, challenge, onRespondChallenge)
                }
            } else {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(UnoColors.Panel.copy(alpha = 0.96f))
                        .border(1.dp, UnoColors.Gold.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = stringResource(R.string.game_challenge_waiting, challenge.targetName),
                        color = UnoColors.TextPrimary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        if (ui.roundOver) {
            RoundOverOverlay(ui = ui, onNextRound = onNextRound, onLeave = { showLeaveConfirm = true })
        }

        // No Mercy：7 换牌 / 颜色轮盘。轮到自己时固定在底部出面板，其他人看到中央等待提示。
        if (ui.pendingSwapSeat == ui.mySeat) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                SwapSheet(ui = ui, onPick = onSwapTarget)
            }
        } else if (ui.pendingSwapSeat >= 0) {
            val chooser = ui.players.firstOrNull { it.seat == ui.pendingSwapSeat }?.name.orEmpty()
            CenterHint(stringResource(R.string.game_swap_waiting, chooser))
        }

        if (ui.rouletteSeat == ui.mySeat) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                RouletteSheet(ui = ui, onPick = onRouletteColor)
            }
        } else if (ui.rouletteSeat >= 0) {
            val chooser = ui.players.firstOrNull { it.seat == ui.rouletteSeat }?.name.orEmpty()
            CenterHint(stringResource(R.string.game_roulette_waiting, chooser))
        }

        ui.toast?.let { text ->
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 180.dp, start = 28.dp, end = 28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xF0222F44))
                    .border(1.dp, Color(0x55FFD166), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(text = text, color = UnoColors.TextPrimary, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
        }

        if (showLeaveConfirm) {
            AlertDialog(
                onDismissRequest = { showLeaveConfirm = false },
                containerColor = UnoColors.Panel,
                title = { Text(stringResource(R.string.common_leave), color = UnoColors.TextPrimary) },
                text = { Text(stringResource(R.string.game_leave_confirm), color = UnoColors.TextSecondary) },
                confirmButton = {
                    TextButton(onClick = {
                        showLeaveConfirm = false
                        onLeave()
                    }) { Text(stringResource(R.string.common_leave), color = UnoColors.Gold) }
                },
                dismissButton = {
                    TextButton(onClick = { showLeaveConfirm = false }) {
                        Text(stringResource(R.string.common_cancel), color = UnoColors.TextSecondary)
                    }
                },
            )
        }
        }
    }

    wildIndex?.let { index ->
        ColorPickerDialog(
            mercy = ui.noMercy,
            onPick = { color ->
                wildIndex = null
                onPlayCard(index, color)
                selectedIndex = -1
            },
            onDismiss = { wildIndex = null },
        )
    }
}

@Composable
private fun TopBar(ui: GameUi, onLeave: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .clip(RoundedCornerShape(9.dp))
                .clickable(onClick = onLeave)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(text = "‹ " + stringResource(R.string.common_leave), color = UnoColors.Gold, fontSize = 13.sp)
        }
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.game_round, ui.roundNumber.coerceAtLeast(1)),
                color = UnoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = (if (ui.direction > 0) {
                    stringResource(R.string.game_direction_clockwise)
                } else {
                    stringResource(R.string.game_direction_counter)
                }) + " · " + stringResource(R.string.game_draw_pile, ui.drawPileCount),
                color = UnoColors.TextSecondary,
                fontSize = 10.sp,
            )
        }
    }
}

private data class RingGeometry(
    val seatW: Dp,
    val seatH: Dp,
    val radiusX: Dp,
    val radiusY: Dp,
)

private fun ringGeometry(containerWidth: Dp, containerHeight: Dp): RingGeometry {
    // 不论几人局都用同一套小尺寸座位卡（10 人桌的大小），避免人数变化时头像框忽大忽小。
    val seatW = 54.dp
    val seatH = 56.dp
    // 牌桌是 94% 宽、93% 高的椭圆；座位环按同一椭圆内缩，四周留出一样的间距。
    val tableRx = containerWidth * 0.47f
    val tableRy = containerHeight * 0.465f
    val gap = 13.dp
    val radiusX = (tableRx - seatW / 2 - gap).coerceAtLeast(40.dp)
    val radiusY = (tableRy - seatH / 2 - gap).coerceAtLeast(40.dp)
    return RingGeometry(seatW, seatH, radiusX, radiusY)
}

/** 某个座位在圆桌上的中心点。自己固定在正下方。 */
private fun seatCenter(
    ui: GameUi,
    containerWidth: Dp,
    containerHeight: Dp,
    seat: Int,
): Pair<Dp, Dp> {
    val count = ui.players.size.coerceAtLeast(1)
    val geometry = ringGeometry(containerWidth, containerHeight)
    val relative = ((seat - ui.mySeat) % count + count) % count
    val angle = Math.toRadians(90.0 + 360.0 * relative / count)
    val x = containerWidth / 2 + geometry.radiusX * cos(angle).toFloat()
    val y = containerHeight / 2 + geometry.radiusY * sin(angle).toFloat()
    return x to y
}

@Composable
private fun SeatRing(
    ui: GameUi,
    onCatchUno: (Int) -> Unit,
    containerWidth: Dp,
    containerHeight: Dp,
    onStackCenter: (Int, Offset) -> Unit = { _, _ -> },
) {
    val count = ui.players.size
    if (count == 0) return
    val geometry = ringGeometry(containerWidth, containerHeight)
    val turnTotalMs = ui.config.turnSeconds.coerceIn(5, 60) * 1000L
    val showTurnTimer = ui.multiplayer && !ui.roundOver && ui.challenge == null
    ui.players.forEach { player ->
        val (centerX, centerY) = seatCenter(ui, containerWidth, containerHeight, player.seat)
        PlayerChip(
            player = player,
            // 房主会晚 100ms 才把 catchable 置真，保证本人的 UNO 按钮先出现。
            catchable = !player.isMe && player.catchable &&
                ui.challenge == null && !ui.roundOver,
            turnRemainingMs = if (showTurnTimer && player.seat == ui.currentSeat) {
                ui.turnRemainingMs
            } else {
                -1L
            },
            turnTotalMs = turnTotalMs,
            modifier = Modifier
                .offset(
                    x = centerX - geometry.seatW / 2,
                    y = centerY - geometry.seatH / 2,
                )
                .width(geometry.seatW),
            onCatchUno = { onCatchUno(player.seat) },
            onStackCenter = { onStackCenter(player.seat, it) },
        )
    }
}

/**
 * 喊 UNO 的全屏特效：从喊话者的座位飞向桌子中心，边飞边放大，边旋转。
 * 金色描边 + 白色轮廓 + 渐变字，再配光芒、冲击波、彩纸，整层不处理触摸。
 */
@Composable
private fun UnoCallBurst(
    ui: GameUi,
    containerWidth: Dp,
    containerHeight: Dp,
) {
    if (ui.unoBurstId <= 0L) return
    if (ui.players.none { it.seat == ui.unoBurstSeat }) return
    val progress = remember { Animatable(0f) }
    LaunchedEffect(ui.unoBurstId) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 1125, easing = LinearEasing))
    }
    val p = progress.value
    if (p <= 0f || p >= 1f) return

    val start = seatCenter(ui, containerWidth, containerHeight, ui.unoBurstSeat)
    val targetX = containerWidth / 2
    val targetY = containerHeight / 2 - 10.dp
    val move = 1f - (1f - p) * (1f - p) * (1f - p)
    val x = start.first + (targetX - start.first) * move
    val y = start.second + (targetY - start.second) * move
    val scale = 0.26f + 1.26f * move
    val alpha = when {
        p < 0.08f -> p / 0.08f
        p < 0.58f -> 1f
        else -> (1f - p) / 0.42f
    }.coerceIn(0f, 1f) * 0.9f
    val rotation = -14f + 22f * p

    val isCatch = ui.unoBurstCatch
    val burstText = if (isCatch) {
        stringResource(R.string.game_uno_catch_burst)
    } else {
        "UNO!"
    }
    val burstFontSize = if (isCatch) 62.sp else 84.sp

    val density = LocalDensity.current
    val centerPx = with(density) { Offset(x.toPx(), y.toPx()) }
    val minPx = with(density) { minOf(containerWidth, containerHeight).toPx() }
    val gold = Color(0xFFFFD166)
    // 抢喊用青蓝色系，和普通喊 UNO 的金红色一眼区分。
    val accent = if (isCatch) Color(0xFF40E0FF) else Color(0xFFFF5252)
    val glowColor = if (isCatch) accent else gold
    val confetti = listOf(
        accent, Color(0xFFFFD54F), Color(0xFF69F0AE),
        Color(0xFF40C4FF), Color(0xFFFFF8E1),
    )

    Canvas(Modifier.fillMaxSize()) {
        if (minPx <= 0f) return@Canvas
        // 背后的暖光。
        val glowRadius = minPx * (0.12f + 0.40f * move)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(glowColor.copy(alpha = 0.55f), Color.Transparent),
                center = centerPx,
                radius = glowRadius,
            ),
            radius = glowRadius,
            center = centerPx,
            alpha = alpha,
        )
        // 前 35% 的白色冲击波。
        if (p < 0.35f) {
            val q = p / 0.35f
            drawCircle(
                color = Color.White,
                radius = minPx * (0.10f + 0.52f * q),
                center = centerPx,
                style = Stroke(width = 7.dp.toPx() * (1f - q)),
                alpha = alpha * (1f - q) * 0.75f,
            )
        }
        // 旋转光芒。
        val rayCount = 18
        val inner = minPx * (0.05f + 0.24f * move)
        val outer = minPx * (0.17f + 0.34f * move)
        for (i in 0 until rayCount) {
            val angle = Math.toRadians(i * 360.0 / rayCount + p * 150.0)
            drawLine(
                color = if (i % 2 == 0) Color(0xFFFFF3C4) else if (isCatch) accent else gold,
                start = Offset(
                    centerPx.x + (inner * cos(angle)).toFloat(),
                    centerPx.y + (inner * sin(angle)).toFloat(),
                ),
                end = Offset(
                    centerPx.x + (outer * cos(angle)).toFloat(),
                    centerPx.y + (outer * sin(angle)).toFloat(),
                ),
                strokeWidth = 3.5.dp.toPx() * (1f - 0.45f * p),
                cap = StrokeCap.Round,
                alpha = alpha * 0.55f,
            )
        }
        // 两圈扩散光环。
        repeat(2) { k ->
            val rp = ((p + k * 0.28f) % 1f)
            drawCircle(
                color = if (isCatch) accent else gold,
                radius = minPx * (0.08f + 0.52f * rp),
                center = centerPx,
                style = Stroke(width = 3.dp.toPx() * (1f - rp)),
                alpha = alpha * (1f - rp) * 0.7f,
            )
        }
        // 彩色纸屑，向外炸开。
        val spread = minPx * (0.08f + 0.48f * move)
        repeat(20) { i ->
            val angle = Math.toRadians(i * 137.5 + p * 55.0)
            val dist = spread * (0.72f + ((i * 37) % 23) / 23f * 0.55f)
            val px = centerPx.x + (dist * cos(angle)).toFloat()
            val py = centerPx.y + (dist * sin(angle)).toFloat()
            val w = (3f + (i % 4) * 1.6f).dp.toPx() * (1f - 0.25f * p)
            rotate(degrees = i * 37f + p * 420f, pivot = Offset(px, py)) {
                drawRect(
                    color = confetti[i % confetti.size],
                    topLeft = Offset(px - w / 2f, py - w * 0.35f),
                    size = Size(w, w * 0.72f),
                    alpha = alpha * 0.9f,
                )
            }
        }
    }

    val strokeWhite = with(density) { 4.dp.toPx() }
    val strokeGlow = with(density) { 11.dp.toPx() }
    // 三层字：外发光、白色轮廓、渐变填充。
    BurstWord(
        text = burstText, fontSize = burstFontSize,
        x = x, y = y, scale = scale, rotation = rotation, alpha = alpha * 0.55f,
        color = glowColor, strokePx = strokeGlow,
    )
    BurstWord(
        text = burstText, fontSize = burstFontSize,
        x = x, y = y, scale = scale, rotation = rotation, alpha = alpha * 0.92f,
        color = Color.White, strokePx = strokeWhite,
    )
    BurstWord(
        text = burstText, fontSize = burstFontSize,
        x = x, y = y, scale = scale, rotation = rotation, alpha = alpha,
        brush = Brush.linearGradient(
            if (isCatch) {
                listOf(Color(0xFFF2FFFF), Color(0xFF9FF6FF), Color(0xFF38B6FF))
            } else {
                listOf(Color(0xFFFFFDF2), Color(0xFFFFE082), Color(0xFFFF8A65))
            },
        ),
        shadow = Shadow(Color(0xCC4A0010), Offset(0f, 7f), 18f),
    )
}

/** UNO! 特效里的一层文字，三层叠在一起形成描边和渐变。 */
@Composable
private fun BurstWord(
    text: String,
    fontSize: TextUnit,
    x: Dp,
    y: Dp,
    scale: Float,
    rotation: Float,
    alpha: Float,
    color: Color = Color.Unspecified,
    brush: Brush? = null,
    strokePx: Float? = null,
    shadow: Shadow? = null,
) {
    val drawStyle = strokePx?.let { Stroke(width = it) }
    val style = if (brush != null) {
        TextStyle(
            brush = brush,
            fontSize = fontSize,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp,
            drawStyle = drawStyle,
            shadow = shadow,
        )
    } else {
        TextStyle(
            color = color,
            fontSize = fontSize,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp,
            drawStyle = drawStyle,
            shadow = shadow,
        )
    }
    Text(
        text = text,
        modifier = Modifier
            .offset(x = x, y = y)
            .graphicsLayer {
                translationX = -size.width / 2f
                translationY = -size.height / 2f
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
                rotationZ = rotation
            },
        style = style,
    )
}

@Composable
private fun CardFlightLayer(
    ui: GameUi,
    containerWidth: Dp,
    containerHeight: Dp,
    drawPileCenter: DpOffset? = null,
    discardCenter: DpOffset? = null,
    stackCenters: Map<Int, DpOffset> = emptyMap(),
    drawOnly: Boolean = false,
) {
    val flights = ui.flights.filter { (it.kind == FlightKind.DRAW) == drawOnly }
    if (flights.isEmpty()) return
    flights.forEach { flight ->
        CardFlight(
            ui = ui,
            flight = flight,
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            drawPileCenter = drawPileCenter,
            discardCenter = discardCenter,
            stackCenters = stackCenters,
        )
    }
}

@Composable
private fun CardFlight(
    ui: GameUi,
    flight: CardFlightUi,
    containerWidth: Dp,
    containerHeight: Dp,
    drawPileCenter: DpOffset?,
    discardCenter: DpOffset?,
    stackCenters: Map<Int, DpOffset> = emptyMap(),
) {
    val cardW = 46.dp
    val cardH = 68.dp
    val miniW = 12.dp
    val miniH = 16.dp
    // 出牌飞行结束时正好和弃牌堆顶牌一样大，落点是无缝接上的。
    val targetW = 66.dp
    val targetH = 96.dp
    val progress = remember(flight.id) { Animatable(0f) }
    // 渐隐用线性时间轴单独驱动：飞行的 p 带缓动，末尾走得很快，直接拿 p 算透明度看不出淡出。
    val fadeProgress = remember(flight.id) { Animatable(0f) }
    LaunchedEffect(flight.id) {
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = CardFlightTiming.durationMs(flight).toInt(),
                easing = FastOutSlowInEasing,
            ),
        )
    }
    LaunchedEffect(flight.id) {
        fadeProgress.snapTo(0f)
        fadeProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = CardFlightTiming.durationMs(flight).toInt(),
                easing = LinearEasing,
            ),
        )
    }
    val (seatX, seatY) = seatCenter(ui, containerWidth, containerHeight, flight.seat)
    val (toSeatX, toSeatY) = if (flight.kind == FlightKind.SWAP && flight.toSeat >= 0) {
        seatCenter(ui, containerWidth, containerHeight, flight.toSeat)
    } else {
        seatX to seatY
    }
    // 牌堆和顶牌的真实中心由 CenterTable 量出来；没量到之前用布局计算值兜底。
    val drawCenter = drawPileCenter ?: DpOffset(
        x = containerWidth / 2 - 40.dp,
        y = containerHeight / 2 - 19.dp,
    )
    val discardTarget = discardCenter ?: DpOffset(
        x = containerWidth / 2 + 36.dp,
        y = containerHeight / 2 - 19.dp,
    )
    val fromCenter = when (flight.kind) {
        FlightKind.PLAY -> DpOffset(seatX, seatY)
        FlightKind.DRAW -> drawCenter
        FlightKind.SWAP -> stackCenters[flight.seat] ?: DpOffset(seatX, seatY)
    }
    val toCenter = when (flight.kind) {
        FlightKind.PLAY -> discardTarget
        FlightKind.DRAW -> DpOffset(seatX, seatY)
        FlightKind.SWAP -> stackCenters[flight.toSeat] ?: DpOffset(toSeatX, toSeatY)
    }
    val p = progress.value
    // 出牌：从座位上的小卡片一路长大到和顶牌同尺寸。
    val w = when (flight.kind) {
        FlightKind.PLAY -> cardW + (targetW - cardW) * p
        FlightKind.SWAP -> miniW
        FlightKind.DRAW -> cardW
    }
    val h = when (flight.kind) {
        FlightKind.PLAY -> cardH + (targetH - cardH) * p
        FlightKind.SWAP -> miniH
        FlightKind.DRAW -> cardH
    }
    val cx = fromCenter.x + (toCenter.x - fromCenter.x) * p
    val cyBase = fromCenter.y + (toCenter.y - fromCenter.y) * p
    val lift = when (flight.kind) {
        FlightKind.PLAY -> 26.dp
        FlightKind.DRAW -> 14.dp
        // 换牌走直线：从一手牌的位置直接落到另一手牌的位置，不额外加弧线。
        FlightKind.SWAP -> 0.dp
    }
    val cy = cyBase - lift * sin(PI * p).toFloat()
    // 摸牌/罚抽落到玩家手里、换牌落到目标座位时渐隐，不要在最后一帧突然消失；
    // 出牌要保持不透明地压在顶牌上。
    // 用线性时间轴算：最后 38% 的时间里从 1 淡到 0，收得自然又不至于飞一半就变透明。
    val flightAlpha = if (flight.kind == FlightKind.DRAW) {
        ((1f - fadeProgress.value) / 0.38f).coerceIn(0f, 1f)
    } else {
        1f
    }
    // 渐隐必须逐个子元素加 alpha：给整层加 alpha 会生成和布局同尺寸的离屏层，
    // 把叠放的牌背探出的部分裁掉。
    val fadeModifier = Modifier.graphicsLayer { alpha = flightAlpha }
    Box(
        Modifier
            .offset(x = cx - w / 2, y = cy - h / 2)
            .zIndex(500f),
    ) {
        when (flight.kind) {
            FlightKind.PLAY -> UnoCardFace(
                card = flight.card,
                width = w,
                height = h,
                faceUp = true,
                selected = true,
            )

            FlightKind.DRAW -> UnoCardFace(
                card = null,
                width = cardW,
                height = cardH,
                faceUp = false,
                modifier = fadeModifier,
            )

            // 换牌直接把头像框里的迷你手牌搬走：大小、间距、叠法都和 CardCountStack 完全一致。
            FlightKind.SWAP -> {
                val count = flight.count.coerceAtLeast(1)
                // 座位卡 54dp 减去左右各 4dp padding 就是头像框里牌位的可用宽度。
                val slotW = 54.dp - 8.dp
                val step = if (count <= 1) {
                    0.dp
                } else {
                    ((slotW - miniW) / (count - 1)).coerceIn(0.dp, 4.dp)
                }
                val fanWidth = step * (count - 1)
                repeat(count) { index ->
                    MiniCardBack(
                        width = miniW,
                        height = miniH,
                        detailed = index == count - 1,
                        modifier = Modifier
                            .offset(x = step * index - fanWidth / 2)
                            .then(fadeModifier),
                    )
                }
            }
        }
    }
}

/** 用缩小的牌背叠放表示其他玩家的手牌数，代替“x 张牌”文字。 */
@Composable
private fun CardCountStack(
    count: Int,
    highlight: Boolean,
    modifier: Modifier = Modifier,
) {
    // 没有牌（含换牌起飞中）也保留牌位高度，头像框不会突然变扁。
    if (count <= 0) {
        Spacer(modifier.height(16.dp))
        return
    }
    val cardW = 12.dp
    val cardH = 16.dp
    BoxWithConstraints(
        modifier.height(cardH),
        contentAlignment = Alignment.CenterStart,
    ) {
        val step = if (count <= 1) {
            0.dp
        } else {
            ((maxWidth - cardW) / (count - 1)).coerceIn(0.dp, 4.dp)
        }
        val totalW = cardW + step * (count - 1)
        val startX = ((maxWidth - totalW) / 2).coerceAtLeast(0.dp)
        repeat(count) { index ->
            MiniCardBack(
                width = cardW,
                height = cardH,
                detailed = index == count - 1,
                modifier = Modifier
                    .offset(x = startX + step * index)
                    .then(
                        if (highlight) {
                            Modifier.border(
                                0.8.dp,
                                UnoColors.Gold,
                                RoundedCornerShape((cardW.value * 0.14f).dp),
                            )
                        } else {
                            Modifier
                        },
                    ),
            )
        }
    }
}

/**
 * 淘汰印章：中空红色描边 + 做旧缺口 + 微微倾斜，直接盖在头像上，不额外占高度。
 * 造型参考德州扑克的出局章。
 */
@Composable
private fun EliminatedStamp(modifier: Modifier = Modifier) {
    val ink = Color(0xFFC0473C)
    val scale = remember { Animatable(1.9f) }
    val alpha = remember { Animatable(0f) }
    val spin = remember { Animatable(-30f) }
    LaunchedEffect(Unit) {
        launch { alpha.animateTo(1f, tween(110)) }
        launch { spin.animateTo(-14f, tween(320, easing = FastOutSlowInEasing)) }
        // 先加速压下，轻微压扁回弹一下，再落定，模拟盖章的「啪」一下。
        scale.animateTo(
            targetValue = 1f,
            animationSpec = keyframes {
                durationMillis = 360
                1.9f at 0
                0.90f at 220 using FastOutLinearInEasing
                1.05f at 290
                1f at 360
            },
        )
    }
    Box(
        modifier
            .wrapContentSize(Alignment.Center, unbounded = true)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                rotationZ = spin.value
                this.alpha = alpha.value
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                // 做旧：在描边和笔画边缘挖掉一些小缺口，像真的盖上去的章。
                val unit = size.minDimension
                fun speck(px: Float, py: Float, r: Float, a: Float) {
                    drawCircle(
                        color = Color.Black,
                        radius = unit * r,
                        center = Offset(size.width * px, size.height * py),
                        alpha = a,
                        blendMode = BlendMode.DstOut,
                    )
                }
                // 缺口主要落在描边上，笔画里只点两个很小的，保证还能读清。
                speck(0.05f, 0.16f, 0.050f, 0.95f)
                speck(0.50f, 0.03f, 0.035f, 0.90f)
                speck(0.95f, 0.32f, 0.045f, 0.90f)
                speck(0.72f, 0.97f, 0.040f, 0.90f)
                speck(0.03f, 0.72f, 0.032f, 0.90f)
                speck(0.36f, 0.55f, 0.020f, 0.65f)
                speck(0.64f, 0.42f, 0.018f, 0.60f)
                drawLine(
                    color = Color.Black,
                    start = Offset(size.width * 0.76f, size.height * 0.04f),
                    end = Offset(size.width * 0.97f, size.height * 0.26f),
                    strokeWidth = unit * 0.020f,
                    alpha = 0.55f,
                    blendMode = BlendMode.DstOut,
                )
            }
            .border(1.5.dp, ink, RoundedCornerShape(3.dp))
            .padding(horizontal = 4.dp, vertical = 1.5.dp),
    ) {
        Text(
            text = stringResource(R.string.game_eliminated),
            color = ink,
            fontSize = 9.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            style = TextStyle(
                shadow = Shadow(Color(0xA6000000), Offset(0.8f, 0.8f), 0f),
            ),
        )
    }
}

@Composable
private fun PlayerChip(
    player: PlayerUi,
    catchable: Boolean,
    modifier: Modifier,
    turnRemainingMs: Long = -1L,
    turnTotalMs: Long = 0L,
    onCatchUno: () -> Unit,
    onStackCenter: (Offset) -> Unit = {},
) {
    val showTurnArc = player.isTurn && turnRemainingMs >= 0L && turnTotalMs > 0L
    val ring = when {
        catchable -> UnoColors.Danger
        player.isTurn && !showTurnArc -> UnoColors.Gold
        else -> Color(0x22FFFFFF)
    }
    Box(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (catchable) UnoColors.Danger.copy(alpha = 0.45f) else Color.Transparent,
                )
                .border(
                    if (catchable || (player.isTurn && !showTurnArc)) 2.dp else 1.dp,
                    ring,
                    RoundedCornerShape(14.dp),
                )
                .clickable(enabled = catchable, onClick = onCatchUno),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 淘汰/离线都盖在头像上，不额外占一行，头像框高度才不会变。
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = player.avatar,
                        fontSize = 19.sp,
                        modifier = if (player.out) {
                            Modifier.graphicsLayer { alpha = 0.5f }
                        } else {
                            Modifier
                        },
                    )
                    if (player.out) {
                        EliminatedStamp()
                    }
                    if (!player.connected) {
                        Text(
                            text = stringResource(R.string.common_offline),
                            color = Color.White,
                            fontSize = 7.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 5.dp, y = (-3).dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color(0xCC000000))
                                .padding(horizontal = 2.dp),
                        )
                    }
                }
                Text(
                    text = player.name,
                    color = UnoColors.TextPrimary,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                CardCountStack(
                    count = player.cardCount,
                    highlight = player.cardCount == 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .onGloballyPositioned { onStackCenter(it.centerInRoot()) },
                )
            }

            if (catchable) {
                // 剩一张且没喊 UNO：整块头像框变红，盖上半透明 UNO 水印，整块可点抢喊。
                Box(
                    Modifier
                        .matchParentSize()
                        .clip(RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Text(
                        text = "UNO",
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }

        if (showTurnArc) {
            TurnCountdownArc(
                remainingMs = turnRemainingMs,
                totalMs = turnTotalMs,
                modifier = Modifier.matchParentSize(),
            )
        }

        // 获胜数做成右上角的小金牌，画在框外沿，不参与头像框的高度计算。
        if (player.roundWins > 0) {
            WinsBadge(
                wins = player.roundWins,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 5.dp, y = (-6).dp),
            )
        }
    }
}

@Composable
private fun TurnCountdownArc(
    remainingMs: Long,
    totalMs: Long,
    modifier: Modifier = Modifier,
) {
    var progress by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(remainingMs, totalMs) {
        val initial = (remainingMs.toFloat() / totalMs).coerceIn(0f, 1f)
        val started = SystemClock.elapsedRealtime()
        progress = initial
        while (progress > 0f) {
            withFrameNanos { }
            val elapsed = (SystemClock.elapsedRealtime() - started).toFloat()
            progress = (initial - elapsed / totalMs).coerceAtLeast(0f)
        }
    }
    Canvas(modifier) {
        val stroke = 2.dp.toPx()
        val inset = stroke / 2f
        val radius = 14.dp.toPx() - inset
        val corner = CornerRadius(radius, radius)
        val rect = Rect(inset, inset, size.width - inset, size.height - inset)
        // 底轨：让金边缩短后仍能看到头像框边界。
        drawRoundRect(
            color = UnoColors.Gold.copy(alpha = 0.22f),
            topLeft = rect.topLeft,
            size = rect.size,
            cornerRadius = corner,
            style = Stroke(width = stroke),
        )
        if (progress <= 0f) return@Canvas
        val path = Path().apply { addRoundRect(RoundRect(rect, corner)) }
        val measure = PathMeasure().apply { setPath(path, false) }
        val length = measure.length
        if (length <= 0f) return@Canvas
        val visible = Path()
        measure.getSegment(0f, length * progress.coerceIn(0f, 1f), visible, true)
        drawPath(
            path = visible,
            color = UnoColors.Gold,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun WinsBadge(wins: Int, modifier: Modifier = Modifier) {
    // 五角星金牌 badge：白色胜场数居中，和头像框的高度完全解耦。
    Box(
        modifier = modifier
            .size(20.dp)
            .clip(StarShape)
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFFFFF0BE), UnoColors.Gold, Color(0xFFD99A00)),
                ),
            )
            .border(1.dp, Color(0xFF8A6200), StarShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = wins.toString(),
            color = Color.White,
            fontSize = 7.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            style = TextStyle(
                shadow = Shadow(Color(0xCC3A2800), Offset(0.5f, 1f), 2f),
            ),
        )
    }
}

@Composable
private fun CenterTable(
    ui: GameUi,
    onDraw: () -> Unit,
    onPileCenters: ((drawPile: Offset, discard: Offset) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var drawPileAnchor by remember { mutableStateOf<Offset?>(null) }
    var discardAnchor by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(drawPileAnchor, discardAnchor) {
        val draw = drawPileAnchor ?: return@LaunchedEffect
        val discard = discardAnchor ?: return@LaunchedEffect
        onPileCenters?.invoke(draw, discard)
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 牌堆
                Box(
                    Modifier
                        .width(58.dp)
                        .height(84.dp)
                        .onGloballyPositioned { drawPileAnchor = it.centerInRoot() }
                        .clickable(enabled = ui.canDraw, onClick = onDraw),
                    contentAlignment = Alignment.Center,
                ) {
                    UnoCardFace(card = null, width = 52.dp, height = 76.dp, faceUp = false)
                    if (ui.canDraw) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .offset(y = 7.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(UnoColors.Gold)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.game_draw),
                                color = Color(0xFF241A00),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                // 弃牌顶牌；联机客人播放“飞向中央”的动画时先隐藏新顶牌，避免目的地提前出现一张同样的牌。
                val top = ui.topCard.takeUnless {
                    ui.guest && ui.animating && ui.flights.any { f -> f.kind == FlightKind.PLAY }
                }
                // 固定 66x96 的槽位：无论有没有顶牌都在，飞牌动画用它作为落点。
                Box(
                    Modifier
                        .size(66.dp, 96.dp)
                        .onGloballyPositioned { discardAnchor = it.centerInRoot() },
                ) {
                    if (top != null) {
                        UnoCardFace(
                            card = top,
                            width = 66.dp,
                            height = 96.dp,
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = when {
                    ui.challenge != null -> stringResource(R.string.game_waiting_challenge)
                    ui.roundOver -> ""
                    ui.pendingDraw > 0 && ui.isMyTurn -> if (ui.noMercy) {
                        stringResource(
                            R.string.game_penalty_mine_mercy,
                            ui.pendingDraw,
                            ui.pendingDrawValue,
                        )
                    } else {
                        stringResource(R.string.game_penalty_mine, ui.pendingDraw)
                    }
                    ui.pendingDraw > 0 -> stringResource(
                        R.string.game_penalty_waiting,
                        ui.players.firstOrNull { it.seat == ui.currentSeat }?.name.orEmpty(),
                        ui.pendingDraw,
                    )
                    ui.hasChoicePending -> stringResource(R.string.game_your_turn)
                    ui.mustPlayDrawn -> stringResource(R.string.error_must_play_drawn)
                    ui.isMyTurn && ui.afterDrawSeat == ui.mySeat -> stringResource(R.string.game_drawn_playable)
                    ui.isMyTurn -> stringResource(R.string.game_your_turn)
                    else -> stringResource(
                        R.string.game_waiting_turn,
                        ui.players.firstOrNull { it.seat == ui.currentSeat }?.name.orEmpty(),
                    )
                },
                color = if (ui.isMyTurn) UnoColors.Gold else UnoColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = if (ui.isMyTurn) FontWeight.Bold else FontWeight.Normal,
                // 摸牌飞牌从文字下方经过；加一点阴影，文字始终清楚。
                style = TextStyle(
                    shadow = Shadow(
                        color = Color(0xB3000000),
                        offset = Offset(1.2f, 1.6f),
                        blurRadius = 2f,
                    ),
                ),
                textAlign = TextAlign.Center,
                // 固定两行高度：说明文字换行时不会把上面的牌堆和顶牌顶上去。
                // 宽度收在左右座位卡之间（12 人局约 204dp），长文案宁可换行也不压到迷你牌堆。
                modifier = Modifier.widthIn(max = 190.dp),
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // 预留一行日志的高度：第一张牌打出、日志出现时不会把上面的牌堆顶上去。
            Spacer(Modifier.height(3.dp))
            Text(
                text = ui.log.lastOrNull().orEmpty().ifBlank { " " },
                color = UnoColors.TextSecondary.copy(alpha = 0.8f),
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 控件中心在根窗口坐标系里的位置。 */
private fun LayoutCoordinates.centerInRoot(): Offset =
    positionInRoot() + Offset(size.width / 2f, size.height / 2f)

/** 把根坐标里的中心点换算成相对动画容器左上角的 Dp 偏移。 */
private fun Offset.toContainerDp(origin: Offset, density: Density): DpOffset {
    val p = this - origin
    return with(density) { DpOffset(p.x.toDp(), p.y.toDp()) }
}

@Composable
private fun MyArea(
    ui: GameUi,
    playable: Set<Int>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onPlaySelected: () -> Unit,
    onDraw: () -> Unit,
    onPass: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val cardWidth = 62.dp
        val cardHeight = 88.dp
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(cardHeight + 18.dp)
                .padding(vertical = 2.dp),
            contentAlignment = Alignment.TopStart,
        ) {
            val count = ui.myHand.size
            if (count == 0) {
                Text(text = "·", color = UnoColors.TextSecondary, fontSize = 18.sp)
            } else {
                // 叠牌：每张只露出左侧一条，最后一张完整显示。
                // 压紧到「左上角牌值刚好还能看清」就不再继续挤，改成整排可左右滑动，
                // 避免牌多时一张张糊成同一条边。
                val step = if (count <= 1) {
                    0.dp
                } else {
                    ((maxWidth - cardWidth) / (count - 1)).coerceIn(MIN_HAND_STEP, 30.dp)
                }
                val totalWidth = cardWidth + step * (count - 1)
                val needsScroll = totalWidth > maxWidth
                val scrollState = rememberScrollState()
                val contentStart = if (needsScroll) 0.dp else ((maxWidth - totalWidth) / 2).coerceAtLeast(0.dp)

                // 选中被滑出屏幕的牌时，自动把它滚回可视区域。
                val density = LocalDensity.current
                LaunchedEffect(selectedIndex, needsScroll, count) {
                    if (needsScroll && selectedIndex in 0 until count) {
                        with(density) {
                            val target = step * selectedIndex - (maxWidth - cardWidth) / 2
                            scrollState.animateScrollTo(
                                target.roundToPx().coerceIn(0, (totalWidth - maxWidth).roundToPx()),
                            )
                        }
                    }
                }

                val handModifier = if (needsScroll) {
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                } else {
                    Modifier.fillMaxWidth()
                }
                Box(handModifier) {
                    Box(
                        Modifier
                            .width(totalWidth)
                            .height(cardHeight + 16.dp)
                            .offset(x = contentStart),
                    ) {
                        ui.myHand.forEachIndexed { index, card ->
                            val isPlayable = index in playable
                            val isSelected = index == selectedIndex
                            UnoCardFace(
                                card = card,
                                width = cardWidth,
                                height = cardHeight,
                                selected = isSelected,
                                dimmed = !isPlayable && ui.isMyTurn && !ui.animating,
                                onClick = { onSelect(index) },
                                modifier = Modifier
                                    .offset(
                                        x = step * index,
                                        y = if (isSelected) (-14).dp else 0.dp,
                                    )
                                    .zIndex(if (isSelected) 100f + index else index.toFloat()),
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // 固定高度的动作区：按钮出现/消失时不能让牌桌高度跳动。
        Box(
            Modifier
                .fillMaxWidth()
                .height(44.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (ui.isMyTurn && !ui.roundOver && !ui.animating) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionButton(
                        text = stringResource(R.string.game_play),
                        enabled = selectedIndex in playable && !ui.animating,
                        modifier = Modifier.weight(1.2f),
                        primary = true,
                        onClick = onPlaySelected,
                    )
                    if (ui.afterDrawSeat == ui.mySeat && !ui.noMercy) {
                        ActionButton(
                            text = stringResource(R.string.game_pass),
                            enabled = true,
                            modifier = Modifier.weight(0.8f),
                            onClick = onPass,
                        )
                        ActionButton(
                            text = stringResource(R.string.game_draw),
                            enabled = false,
                            modifier = Modifier.weight(0.8f),
                            onClick = {},
                        )
                    } else {
                        ActionButton(
                            text = if (ui.pendingDraw > 0) {
                                stringResource(R.string.game_draw_penalty, ui.pendingDraw)
                            } else {
                                stringResource(R.string.game_draw)
                            },
                            enabled = true,
                            modifier = Modifier.weight(0.8f),
                            onClick = onDraw,
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.game_playable_hint),
                    color = UnoColors.TextSecondary.copy(alpha = 0.7f),
                    fontSize = 9.sp,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun ActionButton(
    text: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val background = when {
        !enabled -> Brush.horizontalGradient(
            listOf(UnoColors.PanelLight.copy(alpha = 0.55f), UnoColors.PanelLight.copy(alpha = 0.55f)),
        )

        primary -> Brush.horizontalGradient(
            listOf(Color(0xFFFFE9A3), UnoColors.Gold, Color(0xFFE0A800)),
        )

        else -> Brush.horizontalGradient(listOf(UnoColors.PanelLight, UnoColors.Panel))
    }
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(background)
            .border(
                1.dp,
                if (primary && enabled) Color.Transparent else Color(0x22FFFFFF),
                RoundedCornerShape(13.dp),
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> UnoColors.TextSecondary.copy(alpha = 0.45f)
                primary -> Color(0xFF241A00)
                else -> UnoColors.TextPrimary
            },
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun BoxScope.CenterHint(text: String) {
    Box(
        Modifier
            .align(Alignment.Center)
            .padding(horizontal = 32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(UnoColors.Panel.copy(alpha = 0.96f))
            .border(1.dp, UnoColors.Gold.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Text(
            text = text,
            color = UnoColors.TextPrimary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SwapSheet(ui: GameUi, onPick: (Int) -> Unit) {
    val candidates = ui.players.filter { !it.out && it.seat != ui.mySeat }
    Column(
        Modifier
            .fillMaxWidth()
            .widthIn(max = 480.dp)
            .shadow(18.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(UnoColors.Panel)
            .border(2.dp, UnoColors.Gold.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = stringResource(R.string.game_swap_title),
            color = UnoColors.Gold,
            fontSize = 15.sp,
            fontWeight = FontWeight.Black,
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 210.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(candidates.size) { index ->
                val p = candidates[index]
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(UnoColors.PanelLight)
                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
                        .clickable { onPick(p.seat) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = p.avatar, fontSize = 20.sp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = p.name,
                        color = UnoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.game_cards, p.cardCount),
                        color = UnoColors.TextSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RouletteSheet(ui: GameUi, onPick: (UnoColor) -> Unit) {
    val sourceName = ui.players.firstOrNull { it.seat == ui.rouletteSourceSeat }?.name.orEmpty()
    val mercy = ui.noMercy
    Column(
        Modifier
            .fillMaxWidth()
            .widthIn(max = 480.dp)
            .shadow(18.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(UnoColors.Panel)
            .border(2.dp, UnoColors.Gold.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 四色小轮盘，和挑战面板的圆点图标同样大小。
            val wheel = listOf(
                UnoColor.RED,
                UnoColor.YELLOW,
                UnoColor.GREEN,
                UnoColor.BLUE,
                UnoColor.RED,
            ).map { color ->
                val base = unoColor(color)
                if (mercy) darken(base, 0.82f) else base
            }
            Box(
                Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Brush.sweepGradient(wheel))
                    .border(1.5.dp, Color(0xAAFFFFFF), CircleShape),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.game_roulette_name),
                color = UnoColors.Gold,
                fontSize = 17.sp,
                fontWeight = FontWeight.Black,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = stringResource(R.string.game_roulette_badge),
                color = UnoColors.Danger,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = stringResource(R.string.game_roulette_from, sourceName),
            color = UnoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.game_roulette_hint),
            color = UnoColors.TextSecondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UnoColor.playableColors.forEach { color ->
                RouletteColorChip(
                    color = color,
                    mercy = mercy,
                    modifier = Modifier.weight(1f),
                    onClick = { onPick(color) },
                )
            }
        }
    }
}

@Composable
private fun RouletteColorChip(
    color: UnoColor,
    mercy: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val base = unoColor(color)
    val fill = if (mercy) {
        Brush.radialGradient(listOf(darken(base, 0.86f), darken(base, 0.46f)))
    } else {
        androidx.compose.ui.graphics.SolidColor(base)
    }
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(UnoColors.PanelLight)
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(fill)
                    .border(
                        1.5.dp,
                        if (mercy) Color(0x66FFFFFF) else Color(0xAAFFFFFF),
                        CircleShape,
                    ),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = colorName(color),
                color = UnoColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun ChallengeSheet(
    ui: GameUi,
    challenge: ChallengeUi,
    onRespond: (Boolean) -> Unit,
) {
    // 非 modal 的底部面板：不遮暗牌桌，接受/挑战按钮固定在屏幕最底下。
    Column(
        Modifier
            .fillMaxWidth()
            .widthIn(max = 480.dp)
            .shadow(18.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(UnoColors.Panel)
            .border(2.dp, UnoColors.Gold.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ColorDot(challenge.chosenColor, 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.game_challenge_title),
                color = UnoColors.Gold,
                fontSize = 17.sp,
                fontWeight = FontWeight.Black,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = stringResource(R.string.game_challenge_penalty, challenge.penalty),
                color = UnoColors.Danger,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(
                R.string.game_challenge_body,
                challenge.sourceName,
                challenge.targetName,
            ),
            color = UnoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(
                R.string.game_challenge_hint,
                challenge.sourceName,
                colorName(challenge.previousColor),
                challenge.penalty,
                challenge.penalty + 2,
            ),
            color = UnoColors.TextSecondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionButton(
                text = stringResource(R.string.game_accept, challenge.penalty),
                enabled = !ui.animating,
                modifier = Modifier.weight(1f),
                onClick = { onRespond(false) },
            )
            ActionButton(
                text = stringResource(R.string.game_challenge),
                enabled = !ui.animating,
                modifier = Modifier.weight(1f),
                primary = true,
                onClick = { onRespond(true) },
            )
        }
    }
}

@Composable
private fun RoundOverOverlay(ui: GameUi, onNextRound: () -> Unit, onLeave: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x99040A13)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(horizontal = 32.dp)
                .widthIn(max = 380.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(UnoColors.Panel)
                .border(2.dp, UnoColors.Gold.copy(alpha = 0.75f), RoundedCornerShape(24.dp))
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = "🏆", fontSize = 40.sp)
            Text(
                text = stringResource(R.string.game_round_win, ui.winnerName, ui.roundNumber),
                color = UnoColors.Gold,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            val winner = ui.players.firstOrNull { it.seat == ui.winnerSeat }
            if (winner != null) {
                Text(
                    text = "${winner.avatar} ${winner.name} · " +
                        stringResource(R.string.game_round_wins_short, winner.roundWins),
                    color = UnoColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(18.dp))
            GoldButton(text = stringResource(R.string.game_next_round), onClick = onNextRound)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(text = stringResource(R.string.common_leave), onClick = onLeave)
        }
    }
}

@Composable
private fun ActionLogPanel(
    lines: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(expanded, lines.size) {
        if (expanded && lines.isNotEmpty()) {
            withFrameNanos { }
            listState.scrollToItem(lines.lastIndex)
        }
    }

    Column(
        modifier
            .then(if (expanded) Modifier.width(258.dp) else Modifier)
            .clip(RoundedCornerShape(11.dp))
            .background(Color(0xC0000000))
            .border(1.dp, Color(0x44FFD166), RoundedCornerShape(11.dp)),
    ) {
        Row(
            Modifier
                .then(if (expanded) Modifier.fillMaxWidth() else Modifier)
                .clickable(onClick = onToggle)
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "📜", fontSize = 10.sp)
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.game_log),
                color = UnoColors.Gold,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (expanded) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.game_log_collapse),
                    color = UnoColors.TextSecondary,
                    fontSize = 8.5.sp,
                )
                Spacer(Modifier.width(2.dp))
            }
            Text(
                text = if (expanded) "▾" else "▴",
                color = UnoColors.TextSecondary,
                fontSize = 10.sp,
            )
        }

        if (expanded) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0x22FFFFFF)),
            )
            if (lines.isEmpty()) {
                Text(
                    text = stringResource(R.string.game_log_empty),
                    color = UnoColors.TextSecondary,
                    fontSize = 9.5.sp,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 232.dp),
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp),
                ) {
                    items(lines.size) { index ->
                        val line = lines[index]
                        if (line.isEmpty()) {
                            Spacer(Modifier.height(9.dp))
                        } else {
                            Text(
                                text = line,
                                color = UnoColors.TextSecondary,
                                fontSize = 9.5.sp,
                                lineHeight = 12.5.sp,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorPickerDialog(
    mercy: Boolean,
    onPick: (UnoColor) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(UnoColors.Panel)
                .border(1.dp, Color(0x55FFD166), RoundedCornerShape(22.dp))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.game_select_color),
                color = UnoColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UnoColor.playableColors.forEach { color ->
                    val base = unoColor(color)
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(
                                if (mercy) {
                                    Brush.radialGradient(
                                        listOf(darken(base, 0.86f), darken(base, 0.46f)),
                                    )
                                } else {
                                    androidx.compose.ui.graphics.SolidColor(base)
                                },
                            )
                            .border(
                                2.dp,
                                if (mercy) Color(0x66FFFFFF) else Color(0xAAFFFFFF),
                                CircleShape,
                            )
                            .clickable { onPick(color) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = colorName(color),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(
                                shadow = if (mercy) {
                                    Shadow(Color(0xCC000000), Offset(0f, 1f), 3f)
                                } else {
                                    null
                                },
                            ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = UnoColors.TextSecondary)
            }
        }
    }
}
