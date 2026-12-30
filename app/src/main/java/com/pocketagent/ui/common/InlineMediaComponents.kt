package com.pocketagent.ui.common

import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Environment
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.pocketagent.core.media.AudioPlaybackState
import com.pocketagent.core.media.ImageUrlSanitizer
import com.pocketagent.core.media.InlineAudioPlayerController
import com.pocketagent.core.media.LinkPreviewResolver
import com.pocketagent.core.media.MediaImageLoadResult
import com.pocketagent.core.media.MediaSourceClassifier
import com.pocketagent.core.media.VideoMetadataLoader
import com.pocketagent.core.media.VideoPreviewInfo
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

val LocalInlineAudioPlayer = staticCompositionLocalOf<InlineAudioPlayerController?> { null }
val LocalVideoMetadataLoader = staticCompositionLocalOf<VideoMetadataLoader?> { null }
val LocalLinkPreviewResolver = staticCompositionLocalOf<LinkPreviewResolver?> { null }

private val PLAYBACK_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/**
 * Lightweight inline audio bar powered by a single shared [InlineAudioPlayerController].
 * Zero per-message MediaPlayer instances are allocated inside LazyColumn.
 */
@Composable
fun InlineAudioCard(
    alt: String,
    source: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val controller = LocalInlineAudioPlayer.current
    val playbackState by (controller?.state?.collectAsState() ?: remember { mutableStateOf(AudioPlaybackState()) })

    val isActive = playbackState.activeSource == source.trim()
    val isPlaying = isActive && playbackState.isPlaying
    val isPreparing = isActive && playbackState.isPreparing
    val positionMs = if (isActive) playbackState.positionMs else 0L
    val durationMs = if (isActive) playbackState.durationMs else 0L
    val errorMsg = if (isActive) playbackState.errorMessage else null

    val title = remember(alt, source) {
        alt.trim().ifEmpty {
            source.substringBefore('?').replace('\\', '/').substringAfterLast('/').ifEmpty { "音频文件" }
        }
    }
    var userDragging by remember(source) { mutableStateOf(false) }
    var dragFraction by remember(source) { mutableFloatStateOf(0f) }
    val liveFraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, if (isPlaying) colors.accent.copy(alpha = 0.55f) else colors.borderSoft)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) colors.accentStrong else colors.accent)
                        .clickable(enabled = controller != null) {
                            controller?.togglePlayPause(source)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        isPreparing -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        isPlaying -> Icon(
                            imageVector = AppIcons.Stop,
                            contentDescription = "暂停",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        else -> Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (!errorMsg.isNullOrBlank()) {
                            errorMsg
                        } else if (durationMs > 0L) {
                            "${MediaSourceClassifier.formatMediaClock(positionMs)} / ${MediaSourceClassifier.formatMediaClock(durationMs)}"
                        } else if (isPreparing) {
                            "正在缓冲…"
                        } else {
                            "点击试听"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        ),
                        color = if (!errorMsg.isNullOrBlank()) colors.danger else colors.text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.surface2,
                    border = BorderStroke(1.dp, colors.borderSoft),
                    modifier = Modifier.clickable {
                        shareMediaSource(context, source, "audio/*", title)
                    }
                ) {
                    Text(
                        text = "分享",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.text2,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.surface2,
                    border = BorderStroke(1.dp, colors.borderSoft),
                    modifier = Modifier.clickable {
                        openMediaSourceExternally(context, source, "audio/*")
                    }
                ) {
                    Icon(
                        imageVector = AppIcons.OpenExternal,
                        contentDescription = "外部打开",
                        tint = colors.text2,
                        modifier = Modifier
                            .padding(5.dp)
                            .size(14.dp)
                    )
                }
            }

            if (isActive && durationMs > 0L) {
                Slider(
                    value = if (userDragging) dragFraction else liveFraction,
                    onValueChange = { frac ->
                        userDragging = true
                        dragFraction = frac
                    },
                    onValueChangeFinished = {
                        userDragging = false
                        controller?.seekTo(source, (dragFraction * durationMs).toLong())
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accentStrong,
                        activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.borderSoft
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                )
            }
        }
    }
}

/**
 * Lightweight video cover card for LazyColumn (zero active player instances in list state).
 * Opens [VideoLightboxDialog] when tapped.
 */
@Composable
fun InlineVideoCard(
    alt: String,
    source: String,
    modifier: Modifier = Modifier
) {
    val colors = PocketTheme.colors
    val loader = LocalVideoMetadataLoader.current
    var showPlayer by remember(source) { mutableStateOf(false) }

    val preview by produceState<VideoPreviewInfo?>(initialValue = null, key1 = source, key2 = loader) {
        value = loader?.loadPreview(source)
    }

    val title = remember(alt, source) {
        alt.trim().ifEmpty {
            source.substringBefore('?').replace('\\', '/').substringAfterLast('/').ifEmpty { "视频" }
        }
    }
    val isRemote = remember(source) { ImageUrlSanitizer.isSafeRemoteImageUrl(source) }
    val aspect = remember(preview) {
        val p = preview
        if (p != null && p.width > 0 && p.height > 0) {
            (p.width.toFloat() / p.height.toFloat()).coerceIn(0.75f, 1.9f)
        } else {
            16f / 9f
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable { showPlayer = true },
        shape = RoundedCornerShape(14.dp),
        color = colors.surface2,
        border = BorderStroke(1.dp, colors.borderSoft)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .background(Color(0xFF1A1D24)),
                contentAlignment = Alignment.Center
            ) {
                val thumb = preview?.thumbnail
                if (thumb != null && !thumb.isRecycled) {
                    Image(
                        bitmap = thumb.asImageBitmap(),
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Spacer(modifier = Modifier.height(34.dp))
                        Text(
                            text = if (isRemote) "在线视频直链 · 点击播放" else if (!preview?.errorMessage.isNullOrBlank()) preview?.errorMessage.orEmpty() else "点击播放视频",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }

                // Centered play badge
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放视频",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }

                // Bottom-left duration badge
                val durationMs = preview?.durationMs ?: 0L
                if (durationMs > 0L) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Black.copy(alpha = 0.68f),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                    ) {
                        Text(
                            text = MediaSourceClassifier.formatMediaClock(durationMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (title.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface.copy(alpha = 0.85f))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                        color = colors.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "视频",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = colors.text3
                    )
                }
            }
        }
    }

    if (showPlayer) {
        VideoLightboxDialog(
            alt = title,
            source = source,
            onDismiss = { showPlayer = false }
        )
    }
}

/**
 * Full-screen video player dialog using native Android [MediaPlayer] + [TextureView] (+0 MB).
 * Automatically stops shared audio playback, supports scrubbing, playback speed, sharing, and gallery save.
 */
@Composable
fun VideoLightboxDialog(
    alt: String,
    source: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val audioController = LocalInlineAudioPlayer.current
    val videoLoader = LocalVideoMetadataLoader.current
    val scope = rememberCoroutineScope()

    var player by remember(source) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(source) { mutableStateOf(false) }
    var isPlaying by remember(source) { mutableStateOf(false) }
    var positionMs by remember(source) { mutableLongStateOf(0L) }
    var durationMs by remember(source) { mutableLongStateOf(0L) }
    var videoRatio by remember(source) { mutableFloatStateOf(16f / 9f) }
    var speedIdx by remember(source) { mutableStateOf(1) } // 1.0x
    var errorMsg by remember(source) { mutableStateOf<String?>(null) }
    var saving by remember(source) { mutableStateOf(false) }
    var userDragging by remember(source) { mutableStateOf(false) }
    var dragFraction by remember(source) { mutableFloatStateOf(0f) }

    val isLocal = remember(source) { ImageUrlSanitizer.isLocalImageSource(source) }

    // Ensure background audio stops before video plays
    LaunchedEffect(source) {
        audioController?.stop()
    }

    // Progress polling while playing
    LaunchedEffect(player, prepared, isPlaying) {
        while (isActive && prepared && isPlaying) {
            val mp = player ?: break
            positionMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(positionMs).coerceAtLeast(0L)
            durationMs = runCatching { mp.duration.toLong() }.getOrDefault(durationMs).coerceAtLeast(0L)
            delay(250L)
        }
    }

    DisposableEffect(source) {
        onDispose {
            runCatching {
                player?.let { mp ->
                    if (mp.isPlaying) mp.stop()
                    mp.reset()
                    mp.release()
                }
            }
            player = null
        }
    }

    fun applySpeed(mp: MediaPlayer, speed: Float) {
        runCatching {
            val params = PlaybackParams().setSpeed(speed)
            mp.playbackParams = params
        }
    }

    fun prepareWithSurface(surface: Surface) {
        if (player != null) {
            runCatching { player?.setSurface(surface) }
            return
        }
        val cleaned = source.trim()
        val isRemote = ImageUrlSanitizer.isSafeRemoteImageUrl(cleaned)
        val isSafeLocal = ImageUrlSanitizer.isSafeLocalImageSource(cleaned)
        if (!isRemote && !isSafeLocal) {
            errorMsg = "不支持或受限的视频地址"
            return
        }
        val mp = MediaPlayer()
        player = mp
        runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            mp.setSurface(surface)
            mp.setOnPreparedListener { ready ->
                prepared = true
                durationMs = ready.duration.toLong().coerceAtLeast(0L)
                if (ready.videoWidth > 0 && ready.videoHeight > 0) {
                    videoRatio = (ready.videoWidth.toFloat() / ready.videoHeight.toFloat()).coerceIn(0.45f, 2.4f)
                }
                val speed = PLAYBACK_SPEEDS[speedIdx]
                if (speed != 1.0f) applySpeed(ready, speed)
                ready.start()
                isPlaying = true
            }
            mp.setOnCompletionListener { completed ->
                isPlaying = false
                positionMs = 0L
                runCatching { completed.seekTo(0) }
            }
            mp.setOnErrorListener { _, what, extra ->
                errorMsg = "无法播放视频（错误码 $what/$extra）"
                isPlaying = false
                true
            }
            when {
                isRemote -> mp.setDataSource(cleaned)
                cleaned.lowercase().startsWith("content://") -> mp.setDataSource(context, Uri.parse(cleaned))
                else -> {
                    val file = resolveSafeMediaFile(cleaned)
                        ?: throw IllegalStateException("本地视频文件不存在")
                    mp.setDataSource(file.absolutePath)
                }
            }
            mp.prepareAsync()
        }.onFailure { err ->
            errorMsg = err.message ?: "视频加载失败"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(enabled = prepared) {
                        val mp = player ?: return@clickable
                        runCatching {
                            if (mp.isPlaying) {
                                mp.pause()
                                isPlaying = false
                            } else {
                                mp.start()
                                isPlaying = true
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                private var currentSurface: Surface? = null

                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                    val s = Surface(st)
                                    currentSurface = s
                                    prepareWithSurface(s)
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    runCatching { player?.setSurface(null) }
                                    currentSurface?.release()
                                    currentSurface = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoRatio)
                )

                if (!prepared && errorMsg == null) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                }
                if (errorMsg != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = errorMsg.orEmpty(),
                            color = Color.White.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.White.copy(alpha = 0.2f),
                            modifier = Modifier.clickable { openMediaSourceExternally(context, source, "video/*") }
                        ) {
                            Text(
                                text = "用外部播放器打开",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = alt,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.clickable {
                        shareMediaSource(context, source, "video/*", alt)
                    }
                ) {
                    Text(
                        text = "分享",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                if (isLocal && videoLoader != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White.copy(alpha = 0.18f),
                        modifier = Modifier.clickable(enabled = !saving) {
                            saving = true
                            scope.launch {
                                val res = videoLoader.saveVideoToGallery(source, alt)
                                saving = false
                                val msg = res.fold(
                                    onSuccess = { "已保存到相册：$it" },
                                    onFailure = { "保存失败：${it.message ?: "未知错误"}" }
                                )
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text(
                            text = if (saving) "保存中…" else "存相册",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            // Bottom controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val frac = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                Slider(
                    value = if (userDragging) dragFraction else frac,
                    onValueChange = {
                        userDragging = true
                        dragFraction = it
                    },
                    onValueChangeFinished = {
                        userDragging = false
                        val targetMs = (dragFraction * durationMs).toLong().coerceIn(0L, durationMs.coerceAtLeast(0L))
                        runCatching { player?.seekTo(targetMs.toInt()) }
                        positionMs = targetMs
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.22f),
                        modifier = Modifier
                            .size(36.dp)
                            .clickable(enabled = prepared) {
                                val mp = player ?: return@clickable
                                runCatching {
                                    if (mp.isPlaying) {
                                        mp.pause()
                                        isPlaying = false
                                    } else {
                                        mp.start()
                                        isPlaying = true
                                    }
                                }
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) AppIcons.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(if (isPlaying) 15.dp else 22.dp)
                            )
                        }
                    }
                    Text(
                        text = "${MediaSourceClassifier.formatMediaClock(positionMs)} / ${MediaSourceClassifier.formatMediaClock(durationMs)}",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color.White.copy(alpha = 0.2f),
                        modifier = Modifier.clickable(enabled = prepared) {
                            speedIdx = (speedIdx + 1) % PLAYBACK_SPEEDS.size
                            player?.let { mp -> applySpeed(mp, PLAYBACK_SPEEDS[speedIdx]) }
                        }
                    ) {
                        Text(
                            text = "${PLAYBACK_SPEEDS[speedIdx]}x",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun resolveSafeMediaFile(source: String): File? {
    val externalRoot = runCatching {
        Environment.getExternalStorageDirectory().absolutePath
    }.getOrDefault("/storage/emulated/0")
    val primaryPath = ImageUrlSanitizer.normalizeLocalFilePath(source, externalRoot) ?: return null
    val primaryFile = File(primaryPath)
    if (primaryFile.exists() && primaryFile.isFile) return primaryFile
    if (primaryPath.contains('%')) {
        val decoded = runCatching {
            URLDecoder.decode(primaryPath, StandardCharsets.UTF_8.name())
        }.getOrNull()
        if (!decoded.isNullOrBlank() && ImageUrlSanitizer.isSafeLocalImageSource(decoded)) {
            val decodedFile = File(decoded)
            if (decodedFile.exists() && decodedFile.isFile) return decodedFile
        }
    }
    return null
}

private fun buildShareableUri(context: Context, source: String): Uri? {
    val trimmed = source.trim()
    val lower = trimmed.lowercase()
    return when {
        lower.startsWith("content://") -> Uri.parse(trimmed)
        ImageUrlSanitizer.isSafeLocalImageSource(trimmed) -> {
            val file = resolveSafeMediaFile(trimmed) ?: return null
            runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }.getOrNull()
        }
        ImageUrlSanitizer.isSafeRemoteImageUrl(trimmed) -> Uri.parse(trimmed)
        else -> null
    }
}

private fun shareMediaSource(context: Context, source: String, mimeType: String, title: String) {
    runCatching {
        val trimmed = source.trim()
        if (ImageUrlSanitizer.isSafeRemoteImageUrl(trimmed)) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "$title\n$trimmed")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(send, "分享链接").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val uri = buildShareableUri(context, trimmed) ?: run {
            Toast.makeText(context, "找不到可分享的本地文件", Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "分享$title").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { err ->
        Toast.makeText(context, "分享失败：${err.message}", Toast.LENGTH_SHORT).show()
    }
}

private fun openMediaSourceExternally(context: Context, source: String, mimeType: String) {
    runCatching {
        val uri = buildShareableUri(context, source) ?: run {
            Toast.makeText(context, "找不到可打开的文件", Toast.LENGTH_SHORT).show()
            return
        }
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(view)
    }.onFailure { err ->
        Toast.makeText(context, "未找到可打开的应用：${err.message}", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Rich preview card for standard Markdown linked images `[![title](coverUrl)](targetUrl)`.
 * Used for Bilibili / YouTube / QQ Music / Douyin / article cards so users can preview the
 * cover inside chat and tap through to the original platform without auto-leaving PocketAgent.
 */
@Composable
fun InlineLinkMediaCard(
    title: String,
    coverUrl: String,
    targetUrl: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val loader = LocalMediaImageLoader.current
    val previewResolver = LocalLinkPreviewResolver.current
    val platform = remember(targetUrl) { MediaSourceClassifier.detectPlatform(targetUrl) }

    val resolvedCoverUrl by produceState(
        initialValue = coverUrl.trim(),
        key1 = coverUrl,
        key2 = targetUrl,
        key3 = previewResolver
    ) {
        value = if (coverUrl.isNotBlank()) {
            coverUrl.trim()
        } else {
            previewResolver?.resolveCoverUrl(targetUrl).orEmpty()
        }
    }

    val coverResult by produceState<MediaImageLoadResult?>(
        initialValue = null,
        key1 = resolvedCoverUrl,
        key2 = loader
    ) {
        value = if (resolvedCoverUrl.isBlank() || loader == null) {
            null
        } else {
            loader.load(resolvedCoverUrl, maxDimensionPx = 960, pixelScale = 0.75f)
        }
    }

    val displayTitle = remember(title, platform) {
        title.trim().ifEmpty { "${platform.label} 内容" }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                if (ImageUrlSanitizer.isSafeHttpUrl(targetUrl)) {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl.trim())).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }.onFailure { err ->
                        Toast.makeText(context, "无法打开链接：${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.borderSoft)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF1D222B)),
                contentAlignment = Alignment.Center
            ) {
                val res = coverResult
                if (res is MediaImageLoadResult.Success && !res.bitmap.isRecycled) {
                    Image(
                        bitmap = res.bitmap.asImageBitmap(),
                        contentDescription = displayTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = platform.label,
                        color = Color.White.copy(alpha = 0.55f),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                }

                // Top-left platform badge
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = platform.label,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }

                if (platform.isVideoPlatform) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.56f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "打开",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accentStrong
                    )
                    Icon(
                        imageVector = AppIcons.OpenExternal,
                        contentDescription = null,
                        tint = colors.accentStrong,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}
