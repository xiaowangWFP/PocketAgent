package com.pocketagent.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme

/**
 * Calm pill switch matching `.switch` in `design/ui-preview.html`.
 */
@Composable
fun PocketSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = PocketTheme.colors
    val trackColor by animateColorAsState(
        targetValue = if (checked) colors.accent else colors.switchOff,
        animationSpec = tween(180),
        label = "pocket_switch_track"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "pocket_switch_thumb"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .width(42.dp)
            .height(24.dp)
            .clip(CircleShape)
            .background(if (enabled) trackColor else trackColor.copy(alpha = 0.55f))
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(18.dp)
                .shadow(elevation = 1.5.dp, shape = CircleShape)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * Segmented control matching `.seg-control` in `design/ui-preview.html`.
 */
@Composable
fun PocketSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surface2)
            .padding(3.dp)
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (selected) {
                            Modifier.shadow(
                                elevation = if (colors.isDark) 2.dp else 1.dp,
                                shape = RoundedCornerShape(9.dp)
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) colors.surface else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 7.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colors.text else colors.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Centered top app bar matching `.topbar` in `design/ui-preview.html`.
 */
@Composable
fun PocketTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    bordered: Boolean = true
) {
    val colors = PocketTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.bg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = AppIcons.Back,
                    contentDescription = "返回",
                    tint = colors.text,
                    modifier = Modifier.size(20.dp)
                )
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = title,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.size(38.dp))
        }
        if (bordered) {
            HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
        }
    }
}

/**
 * Pixel cat-ear robot brand mark matching `ic_launcher_foreground.xml` (24x24 grid).
 */
@Composable
fun PocketCatLogo(
    size: Dp = 44.dp,
    modifier: Modifier = Modifier
) {
    val bgColor = Color(0xFF1E1D1B)
    val cream = Color(0xFFFAF9F5)
    val bevel = Color(0xFFE4DEC9)
    val visor = Color(0xFF1F1E1D)
    val coral = Color(0xFFD97757)
    val coralSoft = Color(0xFFEB8B6B)
    val blush = Color(0xFFF4A3AE)

    Canvas(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(percent = 28))
            .background(bgColor)
    ) {
        val u = this.size.width / 24f
        fun px(x: Int, y: Int, w: Int, h: Int, color: Color) {
            drawRect(
                color = color,
                topLeft = Offset(x * u, y * u),
                size = Size(w * u + 0.5f, h * u + 0.5f)
            )
        }
        // Stepped pixel cat ears
        px(6, 5, 1, 1, cream)
        px(6, 6, 2, 1, cream)
        px(6, 7, 3, 2, cream)
        px(17, 5, 1, 1, cream)
        px(16, 6, 2, 1, cream)
        px(15, 7, 3, 2, cream)
        // Head body + bottom bevel
        px(6, 8, 12, 1, cream)
        px(5, 9, 14, 9, cream)
        px(6, 18, 12, 1, bevel)
        // Coral inner-ear pixels
        px(7, 7, 1, 1, coral)
        px(16, 7, 1, 1, coral)
        // Dark visor screen
        px(7, 10, 10, 7, visor)
        // 2x2 glowing coral eyes + 1x1 cream glints
        px(8, 11, 2, 2, coral)
        px(8, 11, 1, 1, cream)
        px(14, 11, 2, 2, coral)
        px(14, 11, 1, 1, cream)
        // Pink blush + coral smile
        px(7, 14, 1, 1, blush)
        px(16, 14, 1, 1, blush)
        px(11, 14, 2, 1, coralSoft)
    }
}
