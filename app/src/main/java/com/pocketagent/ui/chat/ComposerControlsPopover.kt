package com.pocketagent.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.llm.ContextWindowStop
import com.pocketagent.core.llm.ModelCapabilityCatalog
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ResolvedModelCapabilities
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

enum class ComposerPopover {
    NONE,
    ATTACH_MENU,
    MODEL_AND_REASONING,
    CONTEXT_WINDOW,
    EXECUTION_MODE
}

internal data class ReasoningStop(
    val value: String,
    val shortLabel: String,
    val headerLabel: String,
    val description: String
)

internal val ReasoningStops: List<ReasoningStop> = listOf(
    ReasoningStop(
        value = AppSettingsPrefs.REASONING_NONE,
        shortLabel = "Off",
        headerLabel = "Off",
        description = "尽量跳过长思考，响应更快更省 Token"
    ),
    ReasoningStop(
        value = AppSettingsPrefs.REASONING_LOW,
        shortLabel = "Low",
        headerLabel = "Low",
        description = "轻量推理，适合简单问答与查文件"
    ),
    ReasoningStop(
        value = AppSettingsPrefs.REASONING_MEDIUM,
        shortLabel = "Medium",
        headerLabel = "Medium",
        description = "均衡速度与推理深度"
    ),
    ReasoningStop(
        value = AppSettingsPrefs.REASONING_HIGH,
        shortLabel = "High",
        headerLabel = "High",
        description = "深度思考，适合复杂规划与多步任务"
    ),
    ReasoningStop(
        value = AppSettingsPrefs.REASONING_XHIGH,
        shortLabel = "Extra High",
        headerLabel = "Extra High",
        description = "最大推理预算（需服务端支持 xhigh）"
    )
)

internal fun supportedReasoningStops(supportedEfforts: List<String>): List<ReasoningStop> {
    if (supportedEfforts.isEmpty()) return emptyList()
    val set = supportedEfforts.toSet()
    return ReasoningStops.filter { it.value in set }
}

internal fun reasoningShortLabel(effort: String): String =
    ReasoningStops.firstOrNull { it.value == effort }?.shortLabel ?: "Medium"

internal fun formatReasoningEffortLabel(effort: String?): String {
    val normalized = effort?.trim()?.lowercase().orEmpty()
    if (normalized.isEmpty() || normalized == AppSettingsPrefs.REASONING_NONE || normalized == "off") {
        return "Off"
    }
    return ReasoningStops.firstOrNull { it.value == normalized }?.shortLabel ?: normalized
}

internal fun formatMessageModelTag(modelName: String?, reasoningEffort: String?): String? {
    val cleanModel = modelName?.trim().orEmpty()
    if (cleanModel.isEmpty()) return null
    val thinkLabel = formatReasoningEffortLabel(reasoningEffort)
    return "使用了 $cleanModel 模型，思考强度 $thinkLabel"
}

internal fun reasoningHeaderLabel(effort: String): String =
    ReasoningStops.firstOrNull { it.value == effort }?.headerLabel ?: "Medium"

internal fun reasoningTintColor(effort: String, isDark: Boolean): Color = when (effort) {
    AppSettingsPrefs.REASONING_LOW -> if (isDark) Color(0xFF7EA2F8) else Color(0xFF3E63C8)
    AppSettingsPrefs.REASONING_MEDIUM -> if (isDark) Color(0xFF9198FF) else Color(0xFF5659C8)
    AppSettingsPrefs.REASONING_HIGH -> if (isDark) Color(0xFFB39DFF) else Color(0xFF6B4FC4)
    AppSettingsPrefs.REASONING_XHIGH -> if (isDark) Color(0xFFD5B8FF) else Color(0xFF7C3AED)
    else -> if (isDark) Color(0xFF9C9A92) else Color(0xFF78766E)
}

internal fun formatCompactTokens(tokens: Int): String =
    if (tokens >= 1_000) String.format(Locale.US, "%.1fk", tokens / 1_000.0) else tokens.toString()

internal fun formatWindowLimit(tokens: Int): String =
    ModelCapabilityCatalog.formatContextLimitLabel(tokens)

@Composable
fun ContextUsageRing(
    fraction: Float,
    size: Dp = 14.dp,
    highlightAccent: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    val clamped = fraction.coerceIn(0f, 1f)
    val trackColor = if (colors.isDark) Color.White.copy(alpha = 0.18f) else colors.border
    val progressColor = when {
        clamped >= 0.90f -> colors.danger
        clamped >= 0.70f -> if (colors.isDark) Color(0xFFE0A458) else Color(0xFFB87424)
        highlightAccent && clamped <= 0.01f -> colors.accent
        else -> if (colors.isDark) Color(0xFF7AA2F7) else Color(0xFF4A72D6)
    }

    Canvas(modifier = modifier.size(size)) {
        val strokeWidth = (size.toPx() * 0.155f).coerceAtLeast(1.8.dp.toPx())
        val inset = strokeWidth / 2f
        val arcSize = Size(this.size.width - strokeWidth, this.size.height - strokeWidth)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
        )
        val sweep = if (clamped > 0f) (clamped * 360f).coerceAtLeast(18f) else 0f
        if (sweep > 0f) {
            drawArc(
                color = progressColor,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
internal fun LuminousReasoningSlider(
    stops: List<ReasoningStop>,
    currentEffort: String,
    onSelectEffort: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (stops.isEmpty()) return
    val colors = PocketTheme.colors
    val haptics = LocalHapticFeedback.current
    val maxIndex = stops.lastIndex
    val selectedIndex = stops.indexOfFirst { it.value == currentEffort }.coerceAtLeast(0)
    val currentIndexState by rememberUpdatedState(selectedIndex)
    val onSelectState by rememberUpdatedState(onSelectEffort)
    val stopsState by rememberUpdatedState(stops)

    val targetFraction = if (maxIndex == 0) 1f else selectedIndex.toFloat() / maxIndex.toFloat()
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "reasoning_slider_fraction"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .pointerInput(stops.size) {
                    fun pickAt(x: Float) {
                        val curStops = stopsState
                        if (curStops.size <= 1) return
                        val trackH = 38.dp.toPx()
                        val minX = trackH / 2f
                        val maxX = (size.width - minX).coerceAtLeast(minX + 1f)
                        val frac = ((x - minX) / (maxX - minX)).coerceIn(0f, 1f)
                        val idx = (frac * curStops.lastIndex).roundToInt().coerceIn(0, curStops.lastIndex)
                        if (idx != currentIndexState) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectState(curStops[idx].value)
                        }
                    }
                    detectTapGestures { offset -> pickAt(offset.x) }
                }
                .pointerInput(stops.size) {
                    fun pickAt(x: Float) {
                        val curStops = stopsState
                        if (curStops.size <= 1) return
                        val trackH = 38.dp.toPx()
                        val minX = trackH / 2f
                        val maxX = (size.width - minX).coerceAtLeast(minX + 1f)
                        val frac = ((x - minX) / (maxX - minX)).coerceIn(0f, 1f)
                        val idx = (frac * curStops.lastIndex).roundToInt().coerceIn(0, curStops.lastIndex)
                        if (idx != currentIndexState) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectState(curStops[idx].value)
                        }
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> pickAt(offset.x) },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            pickAt(change.position.x)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
            ) {
                val w = size.width
                val h = size.height
                val corner = h / 2f
                val thumbRadius = (h - 9.dp.toPx()) / 2f
                val centerMinX = corner
                val centerMaxX = (w - corner).coerceAtLeast(centerMinX + 1f)
                val usableW = centerMaxX - centerMinX
                val thumbCenterX = centerMinX + animatedFraction * usableW
                val fillRight = (thumbCenterX + corner).coerceIn(h, w)
                val glowFactor = ((animatedFraction - 0.35f) / 0.65f).coerceIn(0f, 1f)

                // Soft outer violet/lavender bloom on High / Extra High
                if (glowFactor > 0.01f) {
                    val glowTint = if (colors.isDark) Color(0xFFA78BFA) else Color(0xFF8B5CF6)
                    val outerAlpha = (if (colors.isDark) 0.14f else 0.09f) * glowFactor
                    val innerAlpha = (if (colors.isDark) 0.22f else 0.13f) * glowFactor
                    drawRoundRect(
                        color = glowTint.copy(alpha = outerAlpha),
                        topLeft = Offset(-6.dp.toPx(), -5.dp.toPx()),
                        size = Size(w + 12.dp.toPx(), h + 10.dp.toPx()),
                        cornerRadius = CornerRadius(corner + 6.dp.toPx())
                    )
                    drawRoundRect(
                        color = glowTint.copy(alpha = innerAlpha),
                        topLeft = Offset(-2.5.dp.toPx(), -2.dp.toPx()),
                        size = Size(fillRight + 5.dp.toPx(), h + 4.dp.toPx()),
                        cornerRadius = CornerRadius(corner + 2.5.dp.toPx())
                    )
                }

                // Recessed capsule track
                val trackBg = if (colors.isDark) Color(0xFF16161B) else Color(0xFFECE9E2)
                val trackBorder = if (colors.isDark) {
                    lerp(Color(0xFF34343D), Color(0xFF8B7BA8), glowFactor * 0.55f)
                } else {
                    lerp(Color(0xFFD6D2C8), Color(0xFF9E8EC4), glowFactor * 0.45f)
                }
                drawRoundRect(
                    color = trackBg,
                    topLeft = Offset.Zero,
                    size = Size(w, h),
                    cornerRadius = CornerRadius(corner)
                )

                // Subtle discrete stop tick dots along track
                val dotColor = if (colors.isDark) Color.White.copy(alpha = 0.20f) else Color.Black.copy(alpha = 0.16f)
                if (maxIndex > 0) {
                    for (i in 0..maxIndex) {
                        val tx = centerMinX + (i.toFloat() / maxIndex.toFloat()) * usableW
                        drawCircle(
                            color = dotColor,
                            radius = 2.dp.toPx(),
                            center = Offset(tx, h / 2f)
                        )
                    }
                } else {
                    drawCircle(
                        color = dotColor,
                        radius = 2.dp.toPx(),
                        center = Offset(centerMaxX, h / 2f)
                    )
                }

                // Filled metallic / crystalline bar
                val fillPath = Path().apply {
                    addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            left = 0f,
                            top = 0f,
                            right = fillRight,
                            bottom = h,
                            cornerRadius = CornerRadius(corner)
                        )
                    )
                }
                clipPath(fillPath) {
                    val topColor = lerp(
                        if (colors.isDark) Color(0xFF565B6A) else Color(0xFFC2C6D2),
                        if (colors.isDark) Color(0xFFF6F5FF) else Color(0xFFFFFFFF),
                        (0.25f + animatedFraction * 0.75f).coerceIn(0f, 1f)
                    )
                    val midColor = lerp(
                        if (colors.isDark) Color(0xFF3C4150) else Color(0xFFA7AEC0),
                        if (colors.isDark) Color(0xFFC5CBE0) else Color(0xFFCED4EC),
                        animatedFraction
                    )
                    val botColor = lerp(
                        if (colors.isDark) Color(0xFF282C38) else Color(0xFF8B92A6),
                        if (colors.isDark) Color(0xFF8C87A8) else Color(0xFF9C96BE),
                        animatedFraction
                    )
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to topColor,
                            0.46f to midColor,
                            1.0f to botColor
                        ),
                        size = Size(fillRight, h)
                    )

                    // Horizontal iridescent silver sheen building toward the knob
                    val sheenAlpha = 0.08f + animatedFraction * 0.34f
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.0f to Color.Transparent,
                            0.55f to Color(0xFFB4C6FF).copy(alpha = sheenAlpha * 0.45f),
                            0.88f to Color.White.copy(alpha = sheenAlpha),
                            1.0f to Color(0xFFD8BFFF).copy(alpha = sheenAlpha * 0.7f),
                            startX = 0f,
                            endX = fillRight
                        ),
                        size = Size(fillRight, h)
                    )

                    // Diagonal crystalline refraction facets & lines
                    if (animatedFraction > 0.25f) {
                        val facetStrength = ((animatedFraction - 0.25f) / 0.75f).coerceIn(0f, 1f)
                        val facetLight = Path().apply {
                            moveTo(fillRight * 0.14f, h)
                            lineTo(fillRight * 0.34f, 0f)
                            lineTo(fillRight * 0.48f, 0f)
                            lineTo(fillRight * 0.29f, h)
                            close()
                        }
                        drawPath(
                            path = facetLight,
                            color = Color.White.copy(alpha = 0.22f * facetStrength)
                        )
                        val facetDark = Path().apply {
                            moveTo(fillRight * 0.56f, 0f)
                            lineTo(fillRight * 0.72f, 0f)
                            lineTo(fillRight * 0.50f, h)
                            lineTo(fillRight * 0.38f, h)
                            close()
                        }
                        drawPath(
                            path = facetDark,
                            color = Color(0xFF4A4B72).copy(alpha = 0.18f * facetStrength)
                        )
                        drawLine(
                            color = Color.White.copy(alpha = 0.55f * facetStrength),
                            start = Offset(fillRight * 0.28f, h * 0.92f),
                            end = Offset(fillRight * 0.54f, h * 0.10f),
                            strokeWidth = 1.dp.toPx()
                        )
                        drawLine(
                            color = Color.White.copy(alpha = 0.42f * facetStrength),
                            start = Offset(fillRight * 0.52f, h * 0.14f),
                            end = Offset(fillRight * 0.80f, h * 0.86f),
                            strokeWidth = 0.9.dp.toPx()
                        )
                        drawLine(
                            color = Color(0xFF6B5B95).copy(alpha = 0.28f * facetStrength),
                            start = Offset(fillRight * 0.08f, h * 0.68f),
                            end = Offset(fillRight * 0.35f, h * 0.28f),
                            strokeWidth = 1.dp.toPx()
                        )

                        // Tiny 4-point specular sparkle glints on High / Extra High
                        if (glowFactor > 0.2f) {
                            drawFourPointGlint(
                                center = Offset(fillRight * 0.36f, h * 0.40f),
                                radius = 4.6.dp.toPx() * glowFactor,
                                alpha = 0.9f * glowFactor
                            )
                            drawFourPointGlint(
                                center = Offset(fillRight * 0.72f, h * 0.30f),
                                radius = 3.2.dp.toPx() * glowFactor,
                                alpha = 0.75f * glowFactor
                            )
                        }
                    }

                    // Top inner specular highlight stripe
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.42f + glowFactor * 0.28f),
                        topLeft = Offset(corner * 0.45f, 1.5.dp.toPx()),
                        size = Size((fillRight - corner * 0.9f).coerceAtLeast(0f), 2.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx())
                    )
                }

                // Crisp outer border
                drawRoundRect(
                    color = trackBorder,
                    topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                    size = Size(w - 1.dp.toPx(), h - 1.dp.toPx()),
                    cornerRadius = CornerRadius(corner),
                    style = Stroke(width = 1.dp.toPx())
                )

                // Circular thumb knob nested cleanly inside right edge of fill
                val thumbCenter = Offset(thumbCenterX, h / 2f)
                drawCircle(
                    color = Color.Black.copy(alpha = 0.22f),
                    radius = thumbRadius + 1.5.dp.toPx(),
                    center = thumbCenter.copy(y = thumbCenter.y + 0.8.dp.toPx())
                )
                drawCircle(
                    color = if (colors.isDark) Color(0xFF232836) else Color(0xFF393632),
                    radius = thumbRadius,
                    center = thumbCenter
                )
                drawCircle(
                    color = lerp(
                        Color(0xFFB5BAC8),
                        Color(0xFFF3EEFF),
                        animatedFraction
                    ),
                    radius = thumbRadius,
                    center = thumbCenter,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.14f + glowFactor * 0.18f),
                    radius = thumbRadius * 0.45f,
                    center = Offset(thumbCenter.x - thumbRadius * 0.18f, thumbCenter.y - thumbRadius * 0.20f)
                )
            }
        }

        // Clickable discrete stop labels directly beneath the bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            stops.forEachIndexed { index, stop ->
                val isSelected = index == selectedIndex
                val labelColor = if (isSelected) {
                    reasoningTintColor(stop.value, colors.isDark).let { c ->
                        if (stop.value == AppSettingsPrefs.REASONING_NONE) {
                            colors.text
                        } else c
                    }
                } else {
                    colors.text3
                }
                Text(
                    text = stop.shortLabel,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = labelColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            if (index != selectedIndex) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectEffort(stop.value)
                            }
                        }
                        .padding(vertical = 2.dp)
                )
            }
        }
    }
}

private fun DrawScope.drawFourPointGlint(center: Offset, radius: Float, alpha: Float) {
    val inner = radius * 0.22f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + inner, center.y - inner)
        lineTo(center.x + radius, center.y)
        lineTo(center.x + inner, center.y + inner)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - inner, center.y + inner)
        lineTo(center.x - radius, center.y)
        lineTo(center.x - inner, center.y - inner)
        close()
    }
    drawPath(path = path, color = Color.White.copy(alpha = alpha))
}

@Composable
fun ContextLimitSlider(
    stops: List<ContextWindowStop>,
    currentLimit: Int,
    onSelectLimit: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (stops.isEmpty()) return
    val colors = PocketTheme.colors
    val haptics = LocalHapticFeedback.current
    val maxIndex = stops.lastIndex
    val exactIndex = if (currentLimit <= 0) {
        stops.indexOfFirst { it.isMax }.takeIf { it >= 0 } ?: maxIndex
    } else {
        stops.indexOfFirst { !it.isMax && it.valueTokens == currentLimit }
    }
    val closestIndex = if (exactIndex >= 0) {
        exactIndex
    } else {
        stops.indices.minByOrNull { idx ->
            kotlin.math.abs(stops[idx].displayTokens - currentLimit)
        } ?: maxIndex
    }
    val currentIndexState by rememberUpdatedState(closestIndex)
    val onSelectState by rememberUpdatedState(onSelectLimit)
    val stopsState by rememberUpdatedState(stops)

    val targetFraction = if (maxIndex == 0) 1f else closestIndex.toFloat() / maxIndex.toFloat()
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(
            dampingRatio = 0.80f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "context_slider_fraction"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .pointerInput(stops) {
                    fun pickAt(x: Float) {
                        val curStops = stopsState
                        if (curStops.size <= 1) return
                        val trackH = 34.dp.toPx()
                        val minX = trackH / 2f
                        val maxX = (size.width - minX).coerceAtLeast(minX + 1f)
                        val frac = ((x - minX) / (maxX - minX)).coerceIn(0f, 1f)
                        val idx = (frac * curStops.lastIndex).roundToInt().coerceIn(0, curStops.lastIndex)
                        if (idx != currentIndexState) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectState(curStops[idx].valueTokens)
                        }
                    }
                    detectTapGestures { offset -> pickAt(offset.x) }
                }
                .pointerInput(stops) {
                    fun pickAt(x: Float) {
                        val curStops = stopsState
                        if (curStops.size <= 1) return
                        val trackH = 34.dp.toPx()
                        val minX = trackH / 2f
                        val maxX = (size.width - minX).coerceAtLeast(minX + 1f)
                        val frac = ((x - minX) / (maxX - minX)).coerceIn(0f, 1f)
                        val idx = (frac * curStops.lastIndex).roundToInt().coerceIn(0, curStops.lastIndex)
                        if (idx != currentIndexState) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectState(curStops[idx].valueTokens)
                        }
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> pickAt(offset.x) },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            pickAt(change.position.x)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            ) {
                val w = size.width
                val h = size.height
                val corner = h / 2f
                val thumbRadius = (h - 9.dp.toPx()) / 2f
                val centerMinX = corner
                val centerMaxX = (w - corner).coerceAtLeast(centerMinX + 1f)
                val usableW = centerMaxX - centerMinX
                val thumbCenterX = centerMinX + animatedFraction * usableW
                val fillRight = (thumbCenterX + corner).coerceIn(h, w)

                val trackBg = if (colors.isDark) Color(0xFF16161B) else Color(0xFFECE9E2)
                drawRoundRect(
                    color = trackBg,
                    topLeft = Offset.Zero,
                    size = Size(w, h),
                    cornerRadius = CornerRadius(corner)
                )

                val dotColor = if (colors.isDark) Color.White.copy(alpha = 0.20f) else Color.Black.copy(alpha = 0.16f)
                if (maxIndex > 0) {
                    for (i in 0..maxIndex) {
                        val tx = centerMinX + (i.toFloat() / maxIndex.toFloat()) * usableW
                        drawCircle(
                            color = dotColor,
                            radius = 1.8.dp.toPx(),
                            center = Offset(tx, h / 2f)
                        )
                    }
                }

                val fillPath = Path().apply {
                    addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            left = 0f,
                            top = 0f,
                            right = fillRight,
                            bottom = h,
                            cornerRadius = CornerRadius(corner)
                        )
                    )
                }
                clipPath(fillPath) {
                    val topColor = if (colors.isDark) Color(0xFFE9A085) else Color(0xFFE8987B)
                    val botColor = colors.accent
                    drawRect(
                        brush = Brush.verticalGradient(0f to topColor, 1f to botColor),
                        size = Size(fillRight, h)
                    )
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.36f),
                        topLeft = Offset(corner * 0.45f, 1.5.dp.toPx()),
                        size = Size((fillRight - corner * 0.9f).coerceAtLeast(0f), 1.8.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx())
                    )
                }

                drawRoundRect(
                    color = if (colors.isDark) Color(0xFF393944) else colors.border,
                    topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                    size = Size(w - 1.dp.toPx(), h - 1.dp.toPx()),
                    cornerRadius = CornerRadius(corner),
                    style = Stroke(width = 1.dp.toPx())
                )

                val thumbCenter = Offset(thumbCenterX, h / 2f)
                drawCircle(
                    color = if (colors.isDark) Color(0xFF28201E) else Color(0xFF422F28),
                    radius = thumbRadius,
                    center = thumbCenter
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.92f),
                    radius = thumbRadius,
                    center = thumbCenter,
                    style = Stroke(width = 2.dp.toPx())
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            stops.forEachIndexed { index, stop ->
                val isSelected = exactIndex == index
                val tickLabel = if (stop.isMax) "最大 ${stop.label}" else stop.label
                Text(
                    text = tickLabel,
                    fontSize = 11.sp,
                    maxLines = 1,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) colors.accentStrong else colors.text3,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectLimit(stop.valueTokens)
                        }
                        .padding(vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
fun ComposerControlsPopoverOverlay(
    popover: ComposerPopover,
    composerHeightDp: Dp,
    profiles: List<ModelProfile>,
    activeProfile: ModelProfile?,
    activeCapabilities: ResolvedModelCapabilities?,
    profileCapabilities: Map<String, ResolvedModelCapabilities>,
    currentEffort: String,
    currentContextLimit: Int,
    usedContextTokens: Int,
    effectiveContextLimit: Int,
    latestCacheHitPct: Int?,
    autoCompactThresholdPct: Int,
    isRunning: Boolean,
    isCompacting: Boolean,
    messageCount: Int,
    executionMode: ExecutionMode,
    sandboxPath: String,
    onDismiss: () -> Unit,
    onSelectProfile: (ModelProfile) -> Unit,
    onPickModel: (ModelProfile) -> Unit,
    onRefreshActiveModels: () -> Unit,
    onSelectEffort: (String) -> Unit,
    onSelectContextLimit: (Int) -> Unit,
    onSelectAutoCompactThreshold: (Int) -> Unit,
    onSelectExecutionMode: (ExecutionMode) -> Unit,
    onCompactNow: () -> Unit,
    onPickImages: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit
) {
    val colors = PocketTheme.colors
    BackHandler(enabled = popover != ComposerPopover.NONE, onBack = onDismiss)

    Box(modifier = Modifier.fillMaxSize()) {
        // Dimmed tap-outside scrim
        AnimatedVisibility(
            visible = popover != ComposerPopover.NONE,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.scrim.copy(alpha = if (colors.isDark) 0.45f else 0.28f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        // Anchored floating popover directly above ComposerCard
        AnimatedVisibility(
            visible = popover != ComposerPopover.NONE,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 8 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 10 }),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .statusBarsPadding()
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    top = 56.dp,
                    bottom = (composerHeightDp + 6.dp).coerceAtLeast(102.dp)
                )
        ) {
            val cardBg = if (colors.isDark) Color(0xFF1E1E22) else colors.surface
            val cardBorder = if (colors.isDark) Color(0xFF33333C) else colors.border
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorder),
                shadowElevation = 14.dp,
                modifier = Modifier
                    .then(
                        if (popover == ComposerPopover.ATTACH_MENU) {
                            Modifier.widthIn(min = 176.dp, max = 220.dp)
                        } else {
                            Modifier.fillMaxWidth().widthIn(max = 390.dp)
                        }
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                AnimatedContent(
                    targetState = popover,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "composer_popover_content"
                ) { target ->
                    when (target) {
                        ComposerPopover.ATTACH_MENU -> {
                            AttachMenuPopoverBody(
                                onPickImages = onPickImages,
                                onTakePhoto = onTakePhoto,
                                onPickFile = onPickFile
                            )
                        }
                        ComposerPopover.MODEL_AND_REASONING -> {
                            ModelAndReasoningPopoverBody(
                                profiles = profiles,
                                activeProfile = activeProfile,
                                activeCapabilities = activeCapabilities,
                                profileCapabilities = profileCapabilities,
                                currentEffort = currentEffort,
                                onSelectProfile = onSelectProfile,
                                onPickModel = onPickModel,
                                onRefreshActiveModels = onRefreshActiveModels,
                                onSelectEffort = onSelectEffort
                            )
                        }
                        ComposerPopover.CONTEXT_WINDOW -> {
                            ContextWindowPopoverBody(
                                currentContextLimit = currentContextLimit,
                                modelMaxTokens = activeCapabilities?.maxContextTokens
                                    ?: activeProfile?.capabilities?.maxContextTokens
                                    ?: 32_000,
                                usedContextTokens = usedContextTokens,
                                effectiveContextLimit = effectiveContextLimit,
                                latestCacheHitPct = latestCacheHitPct,
                                autoCompactThresholdPct = autoCompactThresholdPct,
                                isRunning = isRunning,
                                isCompacting = isCompacting,
                                messageCount = messageCount,
                                onSelectLimit = onSelectContextLimit,
                                onSelectAutoCompactThreshold = onSelectAutoCompactThreshold,
                                onCompactNow = onCompactNow
                            )
                        }
                        ComposerPopover.EXECUTION_MODE -> {
                            ExecutionModePopoverBody(
                                currentMode = executionMode,
                                sandboxPath = sandboxPath,
                                onSelectMode = onSelectExecutionMode
                            )
                        }
                        ComposerPopover.NONE -> Spacer(modifier = Modifier.height(1.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelAndReasoningPopoverBody(
    profiles: List<ModelProfile>,
    activeProfile: ModelProfile?,
    activeCapabilities: ResolvedModelCapabilities?,
    profileCapabilities: Map<String, ResolvedModelCapabilities>,
    currentEffort: String,
    onSelectProfile: (ModelProfile) -> Unit,
    onPickModel: (ModelProfile) -> Unit,
    onRefreshActiveModels: () -> Unit,
    onSelectEffort: (String) -> Unit
) {
    val colors = PocketTheme.colors
    val dividerColor = if (colors.isDark) Color(0xFF2E2E36) else colors.borderSoft
    val isActiveOnline = activeProfile != null && activeProfile.type != ProviderType.LOCAL_ON_DEVICE
    val supportedEfforts = activeCapabilities?.supportedReasoningEfforts
        ?: if (isActiveOnline) ModelCapabilityCatalog.ALL_EFFORTS else emptyList()
    val visibleStops = supportedReasoningStops(supportedEfforts)
    val effectiveEffort = ModelCapabilityCatalog.resolveEffectiveReasoningEffort(
        requested = currentEffort,
        supportedEfforts = supportedEfforts
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header: "模型" + refresh icon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "模型",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.text2
            )
            if (isActiveOnline) {
                IconButton(
                    onClick = onRefreshActiveModels,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Retry,
                        contentDescription = "拉取并切换模型",
                        tint = colors.text2,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Scrollable compact model profile list
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            profiles.forEach { profile ->
                val isLocal = profile.type == ProviderType.LOCAL_ON_DEVICE
                val isLan = !isLocal && (
                    profile.baseUrl?.contains("127.0.0.1") == true ||
                        profile.baseUrl?.contains("192.168.") == true ||
                        profile.baseUrl?.contains("localhost") == true
                    )
                val isDeepSeek = profile.name.contains("deepseek", ignoreCase = true) ||
                    profile.modelId.contains("deepseek", ignoreCase = true)
                val isMissingLocal = isLocal && (
                    profile.localModelPath.isNullOrBlank() || !File(profile.localModelPath).exists()
                    )

                val (icoBg, icoFg, icoText) = when {
                    isLocal -> Triple(colors.localBg, colors.localFg, "端")
                    isLan -> Triple(colors.olBg, colors.olFg, "OL")
                    isDeepSeek -> Triple(colors.dsBg, colors.dsFg, "DS")
                    else -> Triple(colors.oaiBg, colors.oaiFg, "AI")
                }
                val (badgeBg, badgeFg, badgeText) = when {
                    isLocal -> Triple(colors.accentSoft, colors.accentStrong, "端侧")
                    isLan -> Triple(colors.successSoft, colors.success, "局域网")
                    else -> Triple(colors.surface2, colors.text2, "云端")
                }
                val rowBg = when {
                    profile.isActive && colors.isDark -> Color(0xFF2B2B33)
                    profile.isActive -> colors.surface2
                    else -> Color.Transparent
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(rowBg)
                        .clickable {
                            if (profile.isActive && !isLocal) {
                                onPickModel(profile)
                            } else {
                                onSelectProfile(profile)
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(icoBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = icoText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = icoFg
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = profile.name,
                                fontSize = 13.sp,
                                fontWeight = if (profile.isActive) FontWeight.SemiBold else FontWeight.Medium,
                                color = colors.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (profile.isActive && effectiveEffort != null) {
                                Text(
                                    text = reasoningShortLabel(effectiveEffort),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = reasoningTintColor(effectiveEffort, colors.isDark)
                                )
                            }
                            val resolvedCtx = profileCapabilities[profile.id]?.maxContextTokens
                                ?: profile.capabilities.maxContextTokens
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(colors.surface2)
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = formatWindowLimit(resolvedCtx),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.text3
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(badgeBg)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = badgeText,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeFg
                                )
                            }
                            if (isMissingLocal) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .border(1.dp, colors.border, RoundedCornerShape(5.dp))
                                        .padding(horizontal = 4.dp, vertical = 0.5.dp)
                                ) {
                                    Text(
                                        text = "未下载",
                                        fontSize = 9.sp,
                                        color = colors.text3
                                    )
                                }
                            }
                        }
                        Text(
                            text = profile.modelId,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = colors.text3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (!isLocal) {
                        Text(
                            text = "换模型",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.accentStrong,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onPickModel(profile) }
                                .padding(horizontal = 5.dp, vertical = 3.dp)
                        )
                    }

                    if (profile.isActive) {
                        Icon(
                            imageVector = AppIcons.Check,
                            contentDescription = "当前模型",
                            tint = if (colors.isDark) Color(0xFFD9D6FF) else colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        if (visibleStops.isNotEmpty() && effectiveEffort != null) {
            HorizontalDivider(thickness = 1.dp, color = dividerColor)

            // Luminous Reasoning Effort Slider section (only shows model-supported tiers)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "推理等级",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.text
                    )
                    Text(
                        text = reasoningHeaderLabel(effectiveEffort),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = reasoningTintColor(effectiveEffort, colors.isDark)
                    )
                }
                LuminousReasoningSlider(
                    stops = visibleStops,
                    currentEffort = effectiveEffort,
                    onSelectEffort = onSelectEffort
                )
            }
        }
    }
}

@Composable
private fun AttachMenuPopoverBody(
    onPickImages: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit
) {
    val colors = PocketTheme.colors
    val items = listOf(
        "相册选图" to onPickImages,
        "拍照识图" to onTakePhoto,
        "选择文件" to onPickFile
    )
    Column(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        items.forEachIndexed { idx, (label, action) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = action)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = when (idx) {
                        0 -> AppIcons.Sparkle
                        1 -> AppIcons.Phone
                        else -> AppIcons.Attach
                    },
                    contentDescription = null,
                    tint = colors.accentStrong,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = label,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.text
                )
            }
        }
    }
}

@Composable
private fun ContextWindowPopoverBody(
    currentContextLimit: Int,
    modelMaxTokens: Int,
    usedContextTokens: Int,
    effectiveContextLimit: Int,
    latestCacheHitPct: Int?,
    autoCompactThresholdPct: Int,
    isRunning: Boolean,
    isCompacting: Boolean,
    messageCount: Int,
    onSelectLimit: (Int) -> Unit,
    onSelectAutoCompactThreshold: (Int) -> Unit,
    onCompactNow: () -> Unit
) {
    val colors = PocketTheme.colors
    var customDraft by remember(currentContextLimit) {
        mutableStateOf(if (currentContextLimit > 0) currentContextLimit.toString() else "")
    }
    var customThresholdDraft by remember(autoCompactThresholdPct) {
        mutableStateOf(if (autoCompactThresholdPct > 0) autoCompactThresholdPct.toString() else "")
    }
    val usageFraction = if (effectiveContextLimit > 0) {
        (usedContextTokens.toFloat() / effectiveContextLimit.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val usagePct = (usageFraction * 100f).roundToInt()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ContextUsageRing(
                fraction = usageFraction,
                size = 16.dp,
                highlightAccent = currentContextLimit > 0
            )
            Text(
                text = "上下文窗口限制",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (currentContextLimit > 0) colors.accentSoft else colors.surface2)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (currentContextLimit > 0) {
                        formatWindowLimit(currentContextLimit)
                    } else {
                        "自动 ${formatWindowLimit(modelMaxTokens)}"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (currentContextLimit > 0) colors.accentStrong else colors.text2
                )
            }
        }

        // Live context & cache telemetry card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = if (colors.isDark) Color(0xFF26262D) else colors.bg,
            border = BorderStroke(1.dp, if (colors.isDark) Color(0xFF34343D) else colors.borderSoft)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (usedContextTokens > 0) {
                            "当前上下文：${formatCompactTokens(usedContextTokens)} / ${formatWindowLimit(effectiveContextLimit)} ($usagePct%)"
                        } else {
                            "当前上下文：暂无用量统计"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.text
                    )
                    if (latestCacheHitPct != null) {
                        Text(
                            text = "缓存命中 $latestCacheHitPct%",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.success
                        )
                    }
                }
            }
        }

        // Manual compact button (/compact)
        Button(
            onClick = onCompactNow,
            enabled = !isRunning && !isCompacting && messageCount >= 3,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (colors.isDark) Color(0xFF2B2B35) else colors.surface2,
                contentColor = colors.text
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isCompacting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("正在压缩上下文…", fontSize = 12.5.sp)
            } else {
                Text("立即压缩上下文（/compact）", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
        }

        // User-configurable auto-compact threshold (manual-only or percentage)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("自动压缩阈值", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.text)
                Text(
                    text = if (autoCompactThresholdPct > 0) "达 $autoCompactThresholdPct% 自动" else "仅手动",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (autoCompactThresholdPct > 0) colors.accentStrong else colors.text3
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(0 to "仅手动", 60 to "60%", 70 to "70%", 80 to "80%", 90 to "90%").forEach { (pct, label) ->
                    val selected = autoCompactThresholdPct == pct
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) colors.accentSoft else (if (colors.isDark) Color(0xFF26262D) else colors.bg))
                            .border(
                                1.dp,
                                if (selected) colors.accent else (if (colors.isDark) Color(0xFF393944) else colors.border),
                                RoundedCornerShape(9.dp)
                            )
                            .clickable { onSelectAutoCompactThreshold(pct) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.accentStrong else colors.text2
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customThresholdDraft,
                    onValueChange = { s -> customThresholdDraft = s.filter { it.isDigit() }.take(2) },
                    label = { Text("自定义 %（40–95）", fontSize = 11.5.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = if (colors.isDark) Color(0xFF393944) else colors.border,
                        focusedContainerColor = if (colors.isDark) Color(0xFF16161B) else colors.bg,
                        unfocusedContainerColor = if (colors.isDark) Color(0xFF16161B) else colors.bg
                    ),
                    modifier = Modifier.weight(1f)
                )
                val parsedPct = customThresholdDraft.trim().toIntOrNull() ?: 0
                Button(
                    onClick = {
                        if (parsedPct in AppSettingsPrefs.MIN_AUTO_COMPACT_PCT..AppSettingsPrefs.MAX_AUTO_COMPACT_PCT) {
                            onSelectAutoCompactThreshold(parsedPct)
                        }
                    },
                    enabled = parsedPct in AppSettingsPrefs.MIN_AUTO_COMPACT_PCT..AppSettingsPrefs.MAX_AUTO_COMPACT_PCT,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White)
                ) {
                    Text("应用", fontSize = 12.5.sp)
                }
            }
        }

        val windowStops = remember(modelMaxTokens) {
            ModelCapabilityCatalog.buildContextWindowStops(modelMaxTokens)
        }
        ContextLimitSlider(
            stops = windowStops,
            currentLimit = currentContextLimit,
            onSelectLimit = onSelectLimit
        )

        HorizontalDivider(thickness = 1.dp, color = if (colors.isDark) Color(0xFF2E2E36) else colors.borderSoft)

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = customDraft,
                onValueChange = { s -> customDraft = s.filter { it.isDigit() } },
                label = { Text("自定义上限（≥ ${AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS}）", fontSize = 12.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = if (colors.isDark) Color(0xFF393944) else colors.border,
                    focusedContainerColor = if (colors.isDark) Color(0xFF16161B) else colors.bg,
                    unfocusedContainerColor = if (colors.isDark) Color(0xFF16161B) else colors.bg
                ),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val parsed = customDraft.trim().toIntOrNull()
                    if (parsed != null && parsed >= AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS) {
                        onSelectLimit(parsed)
                    }
                },
                enabled = (customDraft.trim().toIntOrNull() ?: 0) >= AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = Color.White
                )
            ) {
                Text("应用", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ExecutionModePopoverBody(
    currentMode: ExecutionMode,
    sandboxPath: String,
    onSelectMode: (ExecutionMode) -> Unit
) {
    val colors = PocketTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                imageVector = AppIcons.Shield,
                contentDescription = null,
                tint = if (currentMode == ExecutionMode.UNRESTRICTED) colors.danger else colors.accent,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "执行权限",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.text,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = currentMode.shortLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (currentMode == ExecutionMode.UNRESTRICTED) colors.danger else colors.accentStrong
            )
        }

        ExecutionMode.entries.forEach { mode ->
            val selected = mode == currentMode
            val accentTint = if (mode == ExecutionMode.UNRESTRICTED) colors.danger else colors.accent
            val cardBg = when {
                selected && mode == ExecutionMode.UNRESTRICTED -> colors.dangerSoft.copy(alpha = 0.65f)
                selected -> colors.accentSoft.copy(alpha = if (colors.isDark) 0.55f else 0.72f)
                colors.isDark -> Color(0xFF26262D)
                else -> colors.bg
            }
            val cardBorder = when {
                selected -> accentTint.copy(alpha = 0.7f)
                colors.isDark -> Color(0xFF34343D)
                else -> colors.borderSoft
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(cardBg)
                    .border(1.dp, cardBorder, RoundedCornerShape(12.dp))
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = mode.fullLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected && mode == ExecutionMode.UNRESTRICTED) colors.danger else colors.text
                    )
                    Text(
                        text = mode.description,
                        fontSize = 11.sp,
                        lineHeight = 15.5.sp,
                        color = colors.text2
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = AppIcons.Check,
                        contentDescription = "当前档位",
                        tint = accentTint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
