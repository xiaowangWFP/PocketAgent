package com.pocketagent.ui.browser

import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pocketagent.tools.browser.MiniBrowserEngine
import com.pocketagent.tools.browser.MiniBrowserState
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme

@Composable
fun MiniBrowserOverlay(
    state: MiniBrowserState,
    engine: MiniBrowserEngine,
    onClose: () -> Unit
) {
    val colors = PocketTheme.colors
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var addressText by remember { mutableStateOf(state.url) }
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(state.url) {
        if (state.url.isNotBlank()) {
            addressText = state.url
        }
    }

    LaunchedEffect(state.isVisible) {
        if (state.isVisible && webViewInstance == null) {
            webViewInstance = engine.getOrCreateWebView()
        }
    }

    BackHandler(enabled = state.isVisible) {
        if (state.canGoBack) {
            engine.userGoBack()
        } else {
            onClose()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = state.isVisible,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose
                    )
            )
        }

        AnimatedVisibility(
            visible = state.isVisible,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 5 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 4 }),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .statusBarsPadding()
                .padding(top = 24.dp)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
                shadowElevation = 16.dp
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Header: close + editable URL/search bar + external open
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "收起浏览器",
                                tint = colors.text,
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.bg)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.Globe,
                                contentDescription = null,
                                tint = colors.text3,
                                modifier = Modifier.size(14.dp)
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (addressText.isEmpty()) {
                                    Text(
                                        text = "输入网址或搜索词…",
                                        fontSize = 12.5.sp,
                                        color = colors.text3
                                    )
                                }
                                BasicTextField(
                                    value = addressText,
                                    onValueChange = { addressText = it },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        fontSize = 12.5.sp,
                                        color = colors.text
                                    ),
                                    cursorBrush = SolidColor(colors.accent),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                    keyboardActions = KeyboardActions(
                                        onGo = {
                                            focusManager.clearFocus()
                                            engine.navigateFromUserBar(addressText)
                                        }
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                val u = state.url.ifBlank { addressText.trim() }
                                if (u.startsWith("http://") || u.startsWith("https://")) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                                    }
                                }
                            },
                            enabled = state.url.startsWith("http"),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.OpenExternal,
                                contentDescription = "外部浏览器打开",
                                tint = if (state.url.startsWith("http")) colors.text2 else colors.text3.copy(alpha = 0.5f),
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }

                    if (state.isLoading) {
                        LinearProgressIndicator(
                            progress = { (state.progress / 100f).coerceIn(0.08f, 1f) },
                            color = colors.accent,
                            trackColor = colors.borderSoft,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                        )
                    } else {
                        HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)
                    }

                    if (!state.errorMessage.isNullOrBlank()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = colors.dangerSoft
                        ) {
                            Text(
                                text = state.errorMessage,
                                fontSize = 11.5.sp,
                                color = colors.danger,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    // Embedded interactive WebView container (reused without destroy)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        val wv = webViewInstance
                        if (wv != null) {
                            AndroidView(
                                factory = { ctx ->
                                    FrameLayout(ctx).also { holder ->
                                        engine.attachToContainer(holder, wv)
                                    }
                                },
                                update = { holder ->
                                    engine.attachToContainer(holder, wv)
                                },
                                onRelease = { holder ->
                                    holder.removeAllViews()
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("正在初始化内置浏览器…", fontSize = 12.5.sp, color = colors.text3)
                            }
                        }
                    }

                    HorizontalDivider(thickness = 1.dp, color = colors.borderSoft)

                    // Bottom toolbar: Back / Forward / Reload / domain caption
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .alpha(if (state.canGoBack) 1f else 0.35f)
                                .clickable(enabled = state.canGoBack) { engine.userGoBack() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.Back,
                                contentDescription = "后退",
                                tint = colors.text,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .alpha(if (state.canGoForward) 1f else 0.35f)
                                .clickable(enabled = state.canGoForward) { engine.userGoForward() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.ChevronRight,
                                contentDescription = "前进",
                                tint = colors.text,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable { engine.userReloadOrStop() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (state.isLoading) Icons.Rounded.Close else AppIcons.Retry,
                                contentDescription = if (state.isLoading) "停止加载" else "刷新",
                                tint = colors.text,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        val hostCaption = remember(state.url) {
                            runCatching { Uri.parse(state.url).host.orEmpty() }
                                .getOrDefault("")
                                .ifBlank { "内置浏览器" }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.title.ifBlank { hostCaption },
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.text2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = hostCaption,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = colors.text3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
