package com.polyrythm.ui.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.polyrythm.engine.*
import com.polyrythm.ui.theme.LightPolyPalette
import com.polyrythm.ui.theme.PolyColors
import com.polyrythm.ui.theme.PolyPalette
import kotlin.math.*

data class ActiveRipple(
    val ringId: Int,
    val stepIndex: Int,
    val createdMs: Long,
    val velocity: Float,
    val isSuppressed: Boolean
)

data class ActiveBridge(
    val points: List<Pair<Int, Int>>, // (ringId, stepIndex)
    val createdMs: Long
)

/**
 * Renders a static 128x128 polygon thumbnail for the 4-slot Scene Switcher (§4).
 */
fun renderSceneThumbnailBitmap(
    scene: SceneState,
    ringCount: Int,
    sizePx: Int = 128,
    palette: PolyPalette = LightPolyPalette
): ImageBitmap {
    val bmp = ImageBitmap(sizePx, sizePx)
    val canvas = Canvas(bmp)
    val drawScope = CanvasDrawScope()
    drawScope.draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = Size(sizePx.toFloat(), sizePx.toFloat())
    ) {
        drawRect(palette.paperBg)
        val s = sizePx * 0.88f
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val count = ringCount.coerceIn(1, scene.rings.size)
        val rInner = 0.20f * s
        val rOuter = 0.46f * s

        for (i in 0 until count) {
            val ring = scene.rings[i]
            val radius = if (count == 1) rOuter else rInner + (rOuter - rInner) * (i.toFloat() / (count - 1))
            val color = palette.ringAccents[i % palette.ringAccents.size]
                .copy(alpha = if (ring.isMuted) 0.25f else 0.9f)
            val pat = Bjorklund.patternForRing(ring)
            val pts = ArrayList<Offset>()
            for (j in pat.indices) {
                if (pat[j]) {
                    val angle = (-PI / 2.0 + (2.0 * PI * j) / pat.size).toFloat()
                    pts.add(Offset(cx + cos(angle) * radius, cy + sin(angle) * radius))
                }
            }
            if (pts.size >= 2) {
                val path = Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    for (p in 1 until pts.size) lineTo(pts[p].x, pts[p].y)
                    if (pts.size > 2) close()
                }
                drawPath(path, color = color, style = Stroke(width = 2.5f))
            } else if (pts.size == 1) {
                drawLine(color, Offset(cx, cy), pts[0], strokeWidth = 2.5f)
            }
        }
    }
    return bmp
}

@Composable
fun PolyrhythmCanvas(
    state: SequencerState,
    settings: AppSettings,
    ringPhases: FloatArray,
    waveform64: FloatArray,
    ripples: List<ActiveRipple>,
    bridges: List<ActiveBridge>,
    nowMs: Long,
    isDimmed: Boolean,
    onWakeFromDim: () -> Unit,
    onSelectRing: (Int) -> Unit,
    onToggleMute: (Int) -> Unit,
    onToggleManualNode: (Int, Int) -> Unit,
    onDeltaRotation: (Int, Int) -> Unit,
    onDeltaPulses: (Int, Int) -> Unit,
    onLongPressRing: (Int, Offset) -> Unit,
    onTwoFingerTap: () -> Unit,
    onFingerStateChanged: (Boolean) -> Unit,
    onDragAxisChanged: (Int, GestureGeometry.DragAxis) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val touchSlopPx = viewConfig.touchSlop
    val hitBandPx = with(density) { 26.dp.toPx() }
    val minRadialStepPx = with(density) { 16.dp.toPx() }
    val minTangentialArcPx = with(density) { 14.dp.toPx() }

    val activeScene = state.scenes.getOrNull(state.activeSceneIndex) ?: return
    val morphScene = state.morphTargetSceneIndex?.let { state.scenes.getOrNull(it) }
    val effectiveScene = remember(activeScene, morphScene, state.morphAmount, state.bpm) {
        SceneMorph.resolveScene(activeScene, morphScene, state.morphAmount, state.bpm)
    }
    val ringCount = state.ringCount.coerceIn(1, minOf(6, effectiveScene.rings.size))

    var canvasSize by remember { mutableStateOf(Size.Zero) }
    var lastTapTimeMs by remember { mutableStateOf(0L) }
    var lastTapRing by remember { mutableStateOf(-1) }
    var activeDragRing by remember { mutableStateOf(-1) }
    var activeDragAxis by remember { mutableStateOf(GestureGeometry.DragAxis.NONE) }

    val latestState by rememberUpdatedState(state)
    val latestEffective by rememberUpdatedState(effectiveScene)
    val latestDimmed by rememberUpdatedState(isDimmed)
    val palette = PolyColors.palette

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(ringCount) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onFingerStateChanged(true)

                    if (latestDimmed) {
                        onWakeFromDim()
                        // Consume wake touch so pocket brushes cannot edit a ring (§3)
                        do {
                            val ev = awaitPointerEvent(PointerEventPass.Main)
                        } while (ev.changes.any { it.pressed })
                        activeDragRing = -1
                    activeDragAxis = GestureGeometry.DragAxis.NONE
                    onDragAxisChanged(-1, GestureGeometry.DragAxis.NONE)
                    onFingerStateChanged(false)
                        return@awaitEachGesture
                    }

                    val s = minOf(canvasSize.width, canvasSize.height) - with(density) { 24.dp.toPx() }
                    val cx = canvasSize.width / 2f
                    val cy = canvasSize.height / 2f
                    val rInner = 0.22f * s
                    val rOuter = 0.46f * s
                    val radii = FloatArray(ringCount) { i ->
                        if (ringCount == 1) rOuter else rInner + (rOuter - rInner) * (i.toFloat() / (ringCount - 1))
                    }

                    val hitRing = GestureGeometry.hitTestRing(
                        down.position.x,
                        down.position.y,
                        cx,
                        cy,
                        radii,
                        hitBandPx
                    )

                    val startPos = down.position
                    val startTime = System.currentTimeMillis()
                    var axis = GestureGeometry.DragAxis.NONE
                    var accumRadial = 0f
                    var accumAngle = 0f
                    var lastAngle = GestureGeometry.angleFromCenter(startPos.x, startPos.y, cx, cy)
                    var lastRadius = GestureGeometry.radiusFromCenter(startPos.x, startPos.y, cx, cy)
                    var longPressTriggered = false
                    var twoFingerDetected = false

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            twoFingerDetected = true
                        }
                        if (pressed.isEmpty()) break

                        val cur = pressed.first()
                        val elapsed = System.currentTimeMillis() - startTime
                        if (hitRing >= 0 && axis == GestureGeometry.DragAxis.NONE && !longPressTriggered && !twoFingerDetected) {
                            val dist = hypot(cur.position.x - startPos.x, cur.position.y - startPos.y)
                            if (dist < touchSlopPx && elapsed >= 400L) {
                                longPressTriggered = true
                                onLongPressRing(hitRing, cur.position)
                            } else if (dist > touchSlopPx) {
                                axis = GestureGeometry.classifyDragAxis(
                                    startPos.x, startPos.y,
                                    cur.position.x, cur.position.y,
                                    cx, cy, touchSlopPx
                                )
                                activeDragRing = hitRing
                                activeDragAxis = axis
                                onDragAxisChanged(hitRing, axis)
                            }
                        }

                        if (hitRing >= 0 && axis != GestureGeometry.DragAxis.NONE && !twoFingerDetected) {
                            val ring = latestEffective.rings[hitRing].ring
                            if (axis == GestureGeometry.DragAxis.RADIAL_K) {
                                val rNow = GestureGeometry.radiusFromCenter(cur.position.x, cur.position.y, cx, cy)
                                accumRadial += (rNow - lastRadius)
                                lastRadius = rNow
                                if (abs(accumRadial) >= minRadialStepPx) {
                                    val steps = (accumRadial / minRadialStepPx).toInt()
                                    accumRadial -= steps * minRadialStepPx
                                    onDeltaPulses(hitRing, steps)
                                }
                            } else if (axis == GestureGeometry.DragAxis.TANGENTIAL_R) {
                                val aNow = GestureGeometry.angleFromCenter(cur.position.x, cur.position.y, cx, cy)
                                var dA = aNow - lastAngle
                                if (dA > PI) dA -= (2.0 * PI).toFloat()
                                if (dA < -PI) dA += (2.0 * PI).toFloat()
                                lastAngle = aNow
                                accumAngle += dA
                                val stepAngle = maxOf(
                                    (2.0 * PI / ring.steps.coerceAtLeast(1)).toFloat(),
                                    minTangentialArcPx / radii[hitRing].coerceAtLeast(1f)
                                )
                                if (abs(accumAngle) >= stepAngle) {
                                    val steps = (accumAngle / stepAngle).toInt()
                                    accumAngle -= steps * stepAngle
                                    onDeltaRotation(hitRing, steps)
                                }
                            }
                        }
                        cur.consume()
                    }

                    activeDragRing = -1
                    activeDragAxis = GestureGeometry.DragAxis.NONE
                    onDragAxisChanged(-1, GestureGeometry.DragAxis.NONE)
                    onFingerStateChanged(false)
                    if (twoFingerDetected) {
                        onTwoFingerTap()
                        return@awaitEachGesture
                    }

                    val elapsed = System.currentTimeMillis() - startTime
                    if (hitRing >= 0 && axis == GestureGeometry.DragAxis.NONE && !longPressTriggered && elapsed < 250L) {
                        val nowTap = System.currentTimeMillis()
                        if (hitRing == lastTapRing && nowTap - lastTapTimeMs < 300L) {
                            onToggleMute(hitRing)
                            lastTapTimeMs = 0L
                        } else {
                            if (latestState.selectedRingId == hitRing &&
                                latestEffective.rings[hitRing].ring.patternSource == PatternSource.MANUAL
                            ) {
                                // Tap nearest node to toggle in MANUAL mode (§5)
                                val ring = latestEffective.rings[hitRing].ring
                                val a = GestureGeometry.angleFromCenter(startPos.x, startPos.y, cx, cy)
                                val normA = ((a + (PI / 2.0)).toFloat() + (2.0 * PI).toFloat()) % (2.0 * PI).toFloat()
                                val stepIdx = ((normA / (2.0 * PI).toFloat()) * ring.steps).roundToInt() % ring.steps
                                onToggleManualNode(hitRing, stepIdx)
                            } else {
                                onSelectRing(hitRing)
                            }
                            lastTapTimeMs = nowTap
                            lastTapRing = hitRing
                        }
                    }
                }
            }
    ) {
        canvasSize = size
        val s = minOf(size.width, size.height) - 24.dp.toPx()
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rHub = 0.14f * s
        val rInner = 0.22f * s
        val rOuter = 0.46f * s
        val isRisograph = settings.theme == VisualTheme.RISOGRAPH
        val dimFactor = if (isDimmed) 0.4f else 1.0f

        drawBackgroundGrid(cx, cy, s, isRisograph, palette)

        val radii = FloatArray(ringCount) { i ->
            if (ringCount == 1) rOuter else rInner + (rOuter - rInner) * (i.toFloat() / (ringCount - 1))
        }

        // LinkGroup connectors between 12 o'clock anchors (§5)
        drawLinkGroupConnectors(effectiveScene.rings.take(ringCount), radii, cx, cy, dimFactor, palette)

        // Draw each concentric ring, polygon, pluck vibration, nodes, comet, indicators
        for (i in 0 until ringCount) {
            val eff = effectiveScene.rings[i]
            val ring = eff.ring
            val radius = radii[i]
            val baseColor = palette.ringAccents[i % palette.ringAccents.size]
            val isSelected = state.selectedRingId == i
            val ringAlpha = (if (ring.isMuted) 0.30f else 1.0f) * dimFactor
            val color = baseColor.copy(alpha = ringAlpha)

            // Filter cutoff maps to stroke weight (1.5dp -> 3.5dp) (§3)
            val ringStrokePx = (1.5f + (1f - ring.filterCutoff) * 2.0f).dp.toPx()
            val dashEffect = if (ring.isMuted) PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) else null

            // Outer ring circle
            drawCircle(
                color = if (isSelected) color.copy(alpha = (ringAlpha * 0.7f)) else color.copy(alpha = ringAlpha * 0.32f),
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = if (isSelected) ringStrokePx * 1.15f else ringStrokePx * 0.75f, pathEffect = dashEffect)
            )

            // Inscribed polygon with string-pluck vibration (§3)
            val pattern = Bjorklund.patternForRing(ring)
            val accents = Bjorklund.accentMaskForPattern(pattern, ring.accentPulses, ring.accentRotation)
            val polyAlpha = (0.5f + eff.effectiveVolume * 0.5f) * ringAlpha
            val polyColor = baseColor.copy(alpha = polyAlpha)
            val blendMode = if (isRisograph) {
                if (palette.isDark) BlendMode.Screen else BlendMode.Multiply
            } else DrawScope.DefaultBlendMode

            val hitIndices = ArrayList<Int>()
            for (j in pattern.indices) {
                if (pattern[j]) hitIndices.add(j)
            }

            if (hitIndices.size >= 2) {
                val recentRipple = ripples.lastOrNull { it.ringId == i && !it.isSuppressed && (nowMs - it.createdMs) in 0..250L }
                val path = Path()
                for (hIdx in hitIndices.indices) {
                    val stepA = hitIndices[hIdx]
                    val stepB = hitIndices[(hIdx + 1) % hitIndices.size]
                    val a1 = (-PI / 2.0 + (2.0 * PI * stepA) / ring.steps).toFloat()
                    val a2 = (-PI / 2.0 + (2.0 * PI * stepB) / ring.steps).toFloat()
                    val p1 = Offset(cx + cos(a1) * radius, cy + sin(a1) * radius)
                    val p2 = Offset(cx + cos(a2) * radius, cy + sin(a2) * radius)

                    if (hIdx == 0) path.moveTo(p1.x, p1.y)

                    if (recentRipple != null && (recentRipple.stepIndex == stepA || recentRipple.stepIndex == stepB)) {
                        val tSec = (nowMs - recentRipple.createdMs) / 1000f
                        val amp = recentRipple.velocity * 9.dp.toPx() * exp(-tSec / 0.080f) * sin(2f * PI.toFloat() * 24f * tSec)
                        val mid = Offset((p1.x + p2.x) * 0.5f, (p1.y + p2.y) * 0.5f)
                        val ex = p2.x - p1.x
                        val ey = p2.y - p1.y
                        val len = hypot(ex, ey).coerceAtLeast(1f)
                        val nx = -ey / len
                        val ny = ex / len
                        path.quadraticTo(mid.x + nx * amp, mid.y + ny * amp, p2.x, p2.y)
                    } else {
                        path.lineTo(p2.x, p2.y)
                    }
                }
                if (hitIndices.size > 2) path.close()

                // Risograph misregistered shadow on high-velocity hit
                if (isRisograph && recentRipple != null && recentRipple.velocity > 0.75f && (nowMs - recentRipple.createdMs) < 120L) {
                    val offsetPx = 3.dp.toPx() * (1f - (nowMs - recentRipple.createdMs) / 120f)
                    drawPath(
                        path = path,
                        color = palette.ink.copy(alpha = 0.25f),
                        style = Stroke(width = ringStrokePx)
                    )
                    drawContext.canvas.save()
                    drawContext.canvas.translate(offsetPx, offsetPx)
                    drawPath(path = path, color = polyColor.copy(alpha = 0.35f), style = Stroke(width = ringStrokePx))
                    drawContext.canvas.restore()
                }

                drawPath(
                    path = path,
                    color = polyColor,
                    style = Stroke(width = ringStrokePx, join = StrokeJoin.Round),
                    blendMode = blendMode
                )
            } else if (hitIndices.size == 1) {
                val a1 = (-PI / 2.0 + (2.0 * PI * hitIndices[0]) / ring.steps).toFloat()
                drawLine(
                    color = polyColor,
                    start = Offset(cx, cy),
                    end = Offset(cx + cos(a1) * radius, cy + sin(a1) * radius),
                    strokeWidth = ringStrokePx
                )
            }

            // Step nodes (volume -> radius 3dp..7dp, probability indicator, accent halo)
            val nodeRadius = (3f + eff.effectiveVolume * 4f).dp.toPx()
            for (j in 0 until ring.steps) {
                val angle = (-PI / 2.0 + (2.0 * PI * j) / ring.steps).toFloat()
                val nx = cx + cos(angle) * radius
                val ny = cy + sin(angle) * radius
                val isHit = pattern[j]

                if (isHit) {
                    if (ring.probability < 0.99f) {
                        // Partially filled arc for probability < 100%
                        drawCircle(color = color.copy(alpha = ringAlpha * 0.25f), radius = nodeRadius, center = Offset(nx, ny))
                        drawArc(
                            color = color,
                            startAngle = -90f,
                            sweepAngle = 360f * ring.probability,
                            useCenter = true,
                            topLeft = Offset(nx - nodeRadius, ny - nodeRadius),
                            size = Size(nodeRadius * 2, nodeRadius * 2)
                        )
                    } else {
                        drawColorblindNode(
                            ringIndex = i,
                            center = Offset(nx, ny),
                            radius = nodeRadius,
                            color = color,
                            bgColor = palette.paperBg
                        )
                    }
                    if (accents[j]) {
                        drawCircle(
                            color = color,
                            radius = nodeRadius + 3.5.dp.toPx(),
                            center = Offset(nx, ny),
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    }
                } else {
                    drawCircle(
                        color = palette.ink.copy(alpha = 0.16f * dimFactor),
                        radius = 2.dp.toPx(),
                        center = Offset(nx, ny)
                    )
                }
            }

            // Lock glyph at 12 o'clock (§3)
            if (ring.isLocked) {
                val lockPos = Offset(cx, cy - radius)
                drawCircle(color = palette.paperBg, radius = 6.dp.toPx(), center = lockPos)
                drawCircle(color = palette.ink, radius = 4.dp.toPx(), center = lockPos, style = Stroke(1.6.dp.toPx()))
            }

            // Stereo position tick at 6 o'clock (±20° along ring) (§3)
            val autoSpread = ((i - 1.5f) * 0.08f)
            val effPan = (ring.pan + autoSpread).coerceIn(-1f, 1f)
            val panAngle = (PI / 2.0 - effPan * (20.0 * PI / 180.0)).toFloat()
            val tickInner = radius - 4.dp.toPx()
            val tickOuter = radius + 4.dp.toPx()
            drawLine(
                color = palette.ink.copy(alpha = 0.65f * dimFactor),
                start = Offset(cx + cos(panAngle) * tickInner, cy + sin(panAngle) * tickInner),
                end = Offset(cx + cos(panAngle) * tickOuter, cy + sin(panAngle) * tickOuter),
                strokeWidth = 1.8.dp.toPx()
            )

            // Playhead & 90ms phase-trail comet (§3)
            if (state.isPlaying) {
                val phase = ringPhases.getOrElse(i) { 0f }
                val headDeg = -90f + phase * 360f
                if (!isDimmed) {
                    val samplesPerStep = (60f / state.bpm) / (4f * ring.clockMultiplier.factor)
                    val loopSec = (samplesPerStep * ring.steps).coerceAtLeast(0.1f)
                    val sweepDeg = ((0.090f / loopSec) * 360f).coerceIn(8f, 70f)
                    val segments = 12
                    for (seg in 0 until segments) {
                        val frac = seg.toFloat() / segments
                        val segAlpha = (1f - frac) * 0.45f * ringAlpha
                        drawArc(
                            color = baseColor.copy(alpha = segAlpha),
                            startAngle = headDeg - (seg + 1) * (sweepDeg / segments),
                            sweepAngle = sweepDeg / segments,
                            useCenter = false,
                            topLeft = Offset(cx - radius, cy - radius),
                            size = Size(radius * 2, radius * 2),
                            style = Stroke(width = 3.dp.toPx())
                        )
                    }
                }
                val headRad = Math.toRadians(headDeg.toDouble()).toFloat()
                drawCircle(
                    color = palette.ink.copy(alpha = dimFactor),
                    radius = 4.dp.toPx(),
                    center = Offset(cx + cos(headRad) * radius, cy + sin(headRad) * radius)
                )
            }
        }

        // Ink ripples & hollow suppressed pulses
        for (rip in ripples) {
            val age = nowMs - rip.createdMs
            if (age !in 0..240L || rip.ringId >= ringCount) continue
            val frac = age / 240f
            val r = radii[rip.ringId]
            val ring = effectiveScene.rings[rip.ringId].ring
            val angle = (-PI / 2.0 + (2.0 * PI * rip.stepIndex) / ring.steps).toFloat()
            val pos = Offset(cx + cos(angle) * r, cy + sin(angle) * r)
            val color = palette.ringAccents[rip.ringId % palette.ringAccents.size]
            val maxR = if (isDimmed) 12.dp.toPx() else (10f + rip.velocity * 14f).dp.toPx()
            drawCircle(
                color = color.copy(alpha = (1f - frac) * 0.75f * dimFactor),
                radius = 4.dp.toPx() + frac * maxR,
                center = pos,
                style = Stroke(width = if (rip.isSuppressed) 1.dp.toPx() else 2.dp.toPx())
            )
        }

        // Convergence Bridges (§3)
        for (bridge in bridges) {
            val age = nowMs - bridge.createdMs
            if (age !in 0..180L || bridge.points.size < 2) continue
            val alpha = (1f - age / 180f) * 0.85f * dimFactor
            val coords = bridge.points.mapNotNull { (rId, stepIdx) ->
                if (rId >= ringCount) null
                else {
                    val r = radii[rId]
                    val steps = effectiveScene.rings[rId].ring.steps.coerceAtLeast(1)
                    val a = (-PI / 2.0 + (2.0 * PI * stepIdx) / steps).toFloat()
                    Offset(cx + cos(a) * r, cy + sin(a) * r)
                }
            }
            for (k in 0 until coords.size - 1) {
                drawLine(
                    color = palette.ink.copy(alpha = alpha),
                    start = coords[k],
                    end = coords[k + 1],
                    strokeWidth = 1.6.dp.toPx()
                )
            }
        }

        // Live Axis-Lock Visual Guide while dragging (§4)
        if (activeDragRing in 0 until ringCount && activeDragAxis != GestureGeometry.DragAxis.NONE) {
            val guideColor = palette.ringAccents[activeDragRing % palette.ringAccents.size].copy(alpha = 0.55f)
            val guideRadius = radii[activeDragRing]
            if (activeDragAxis == GestureGeometry.DragAxis.RADIAL_K) {
                drawLine(
                    color = guideColor,
                    start = Offset(cx, cy - rHub),
                    end = Offset(cx, cy - rOuter - 12.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                )
            } else {
                drawCircle(
                    color = guideColor,
                    radius = guideRadius,
                    center = Offset(cx, cy),
                    style = Stroke(width = 3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f))
                )
            }
        }

        // Center Hub Audio-Reactive Oscilloscope (§3)
        drawCenterScope(cx, cy, rHub, waveform64, isDimmed, dimFactor, palette)
    }
}

private fun DrawScope.drawBackgroundGrid(cx: Float, cy: Float, s: Float, isRisograph: Boolean, palette: PolyPalette) {
    drawRect(palette.paperBg)
    // Subtle millimeter tick marks on Drafting Table
    val step = 18.dp.toPx()
    val cols = (size.width / step).toInt()
    val rows = (size.height / step).toInt()
    for (x in 0..cols) {
        drawLine(
            color = palette.gridTick,
            start = Offset(x * step, 0f),
            end = Offset(x * step, size.height),
            strokeWidth = 0.75f
        )
    }
    for (y in 0..rows) {
        drawLine(
            color = palette.gridTick,
            start = Offset(0f, y * step),
            end = Offset(size.width, y * step),
            strokeWidth = 0.75f
        )
    }
    if (isRisograph) {
        // Subtle paper-grain speckle overlay
        drawRect(palette.ink.copy(alpha = 0.025f))
    }
    // Crosshair
    drawLine(palette.ink.copy(alpha = 0.09f), Offset(cx - s * 0.48f, cy), Offset(cx + s * 0.48f, cy), 1f)
    drawLine(palette.ink.copy(alpha = 0.09f), Offset(cx, cy - s * 0.48f), Offset(cx, cy + s * 0.48f), 1f)
}

private fun DrawScope.drawLinkGroupConnectors(
    rings: List<EffectiveRingState>,
    radii: FloatArray,
    cx: Float,
    cy: Float,
    dimFactor: Float,
    palette: PolyPalette
) {
    val groups = rings.mapIndexedNotNull { idx, eff ->
        eff.ring.linkGroup?.let { g -> g to idx }
    }.groupBy({ it.first }, { it.second })

    val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f)
    for ((_, indices) in groups) {
        if (indices.size < 2) continue
        val minIdx = indices.min()
        val maxIdx = indices.max()
        drawLine(
            color = palette.ink.copy(alpha = 0.45f * dimFactor),
            start = Offset(cx, cy - radii[minIdx]),
            end = Offset(cx, cy - radii[maxIdx]),
            strokeWidth = 1.4.dp.toPx(),
            pathEffect = dash
        )
    }
}

private fun DrawScope.drawCenterScope(
    cx: Float,
    cy: Float,
    rHub: Float,
    waveform64: FloatArray,
    isDimmed: Boolean,
    dimFactor: Float,
    palette: PolyPalette
) {
    drawCircle(
        color = palette.ink.copy(alpha = 0.14f * dimFactor),
        radius = rHub,
        center = Offset(cx, cy),
        style = Stroke(width = 1.2.dp.toPx())
    )
    if (waveform64.isEmpty()) return
    val stride = if (isDimmed) 2 else 1
    val path = Path()
    val count = waveform64.size
    var started = false
    for (i in 0 until count step stride) {
        val angle = (2.0 * PI * i / count).toFloat()
        val amp = waveform64[i].coerceIn(-1f, 1f) * (rHub * 0.55f)
        val r = (rHub * 0.55f) + amp
        val px = cx + cos(angle) * r
        val py = cy + sin(angle) * r
        if (!started) {
            path.moveTo(px, py)
            started = true
        } else {
            path.lineTo(px, py)
        }
    }
    path.close()
    drawPath(path, color = palette.ink.copy(alpha = 0.72f * dimFactor), style = Stroke(width = 1.5.dp.toPx()))
}

/**
 * Distinct per-ring node marker shapes for colorblind-safe ring identity (§9).
 */
private fun DrawScope.drawColorblindNode(
    ringIndex: Int,
    center: Offset,
    radius: Float,
    color: Color,
    bgColor: Color
) {
    when (ringIndex % 6) {
        0 -> drawCircle(color = color, radius = radius, center = center)
        1 -> {
            // Diamond
            val p = Path().apply {
                moveTo(center.x, center.y - radius * 1.15f)
                lineTo(center.x + radius * 1.15f, center.y)
                lineTo(center.x, center.y + radius * 1.15f)
                lineTo(center.x - radius * 1.15f, center.y)
                close()
            }
            drawPath(p, color = color)
        }
        2 -> {
            // Square
            drawRect(
                color = color,
                topLeft = Offset(center.x - radius * 0.9f, center.y - radius * 0.9f),
                size = Size(radius * 1.8f, radius * 1.8f)
            )
        }
        3 -> {
            // Triangle
            val p = Path().apply {
                moveTo(center.x, center.y - radius * 1.2f)
                lineTo(center.x + radius * 1.05f, center.y + radius * 0.85f)
                lineTo(center.x - radius * 1.05f, center.y + radius * 0.85f)
                close()
            }
            drawPath(p, color = color)
        }
        4 -> {
            // Thick hollow ring
            drawCircle(color = bgColor, radius = radius, center = center)
            drawCircle(color = color, radius = radius, center = center, style = Stroke(width = 2.4.dp.toPx()))
        }
        else -> {
            // Hexagon
            val p = Path().apply {
                for (k in 0 until 6) {
                    val a = (k * PI / 3.0).toFloat()
                    val px = center.x + cos(a) * radius * 1.1f
                    val py = center.y + sin(a) * radius * 1.1f
                    if (k == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            drawPath(p, color = color)
        }
    }
}
