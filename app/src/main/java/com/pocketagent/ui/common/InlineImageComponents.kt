package com.pocketagent.ui.common

import android.content.Intent
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.os.Build
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketagent.core.media.ImageUrlSanitizer
import com.pocketagent.core.media.MediaImageLoadResult
import com.pocketagent.core.media.MediaImageLoader
import com.pocketagent.ui.theme.AppIcons
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.launch

/**
 * Decoupled image loader provided at app root (or any host screen) for reusable inline media cards.
 */
val LocalMediaImageLoader = staticCompositionLocalOf<MediaImageLoader?> { null }

@Composable
fun InlineImageGallery(
    images: List<MarkdownBlock.Image>,
    modifier: Modifier = Modifier
) {
    if (images.isEmpty()) return
    val colors = PocketTheme.colors
    var lightboxIndex by remember(images) { mutableStateOf<Int?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (images.size == 1) {
            val img = images.first()
            InlineImageCard(
                alt = img.alt,
                source = img.source,
                onClick = { lightboxIndex = 0 },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                images.forEachIndexed { idx, img ->
                    InlineImageCard(
                        alt = img.alt,
                        source = img.source,
                        isGalleryItem = true,
                        onClick = { lightboxIndex = idx },
                        modifier = Modifier.width(224.dp)
                    )
                }
            }
            Text(
                text = "共 ${images.size} 张图片 · 左右滑动浏览，点击放大",
                style = MaterialTheme.typography.labelSmall,
                color = colors.text3,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        }
    }

    val openIdx = lightboxIndex
    if (openIdx != null && openIdx in images.indices) {
        ImageLightboxDialog(
            images = images,
            initialIndex = openIdx,
            onDismiss = { lightboxIndex = null }
        )
    }
}

@Composable
fun InlineImageCard(
    alt: String,
    source: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isGalleryItem: Boolean = false
) {
    val context = LocalContext.current
    val colors = PocketTheme.colors
    val loader = LocalMediaImageLoader.current
    var reloadTick by remember(source) { mutableIntStateOf(0) }

    val loadResult by produceState<MediaImageLoadResult?>(
        initialValue = null,
        key1 = source,
        key2 = reloadTick,
        key3 = loader
    ) {
        value = if (loader == null) {
            MediaImageLoadResult.Failure("未配置图片加载器")
        } else {
            loader.load(
                source = source,
                maxDimensionPx = if (isGalleryItem) 800 else 1_080,
                pixelScale = 0.75f
            )
        }
    }

    val canOpenExternal = remember(source) { ImageUrlSanitizer.isSafeRemoteImageUrl(source) }
    val shape = RoundedCornerShape(12.dp)

    Surface(
        modifier = modifier,
        shape = shape,
        color = colors.surface2,
        border = BorderStroke(1.dp, colors.borderSoft)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            when (val res = loadResult) {
                null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (isGalleryItem) 160.dp else 188.dp)
                            .background(colors.surface2),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent
                            )
                            Text(
                                text = "正在加载图片…",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.text3
                            )
                        }
                    }
                }

                is MediaImageLoadResult.Success -> {
                    val bmp = res.bitmap
                    val imageModifier = if (isGalleryItem) {
                        Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                    } else {
                        val naturalRatio = if (bmp.height > 0) {
                            bmp.width.toFloat() / bmp.height.toFloat()
                        } else {
                            1.5f
                        }
                        val clampedRatio = naturalRatio.coerceIn(0.65f, 2.2f)
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 300.dp)
                            .aspectRatio(clampedRatio)
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.codeBg)
                            .clickable(onClick = onClick)
                    ) {
                        val animFile = res.cachedFile
                        if (res.isAnimated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && animFile != null && animFile.exists()) {
                            AndroidView(
                                factory = { ctx ->
                                    ImageView(ctx).apply {
                                        scaleType = if (isGalleryItem) {
                                            ImageView.ScaleType.CENTER_CROP
                                        } else {
                                            ImageView.ScaleType.FIT_CENTER
                                        }
                                        adjustViewBounds = true
                                    }
                                },
                                update = { imageView ->
                                    if (imageView.tag != animFile.absolutePath) {
                                        imageView.tag = animFile.absolutePath
                                        runCatching {
                                            val sourceObj = ImageDecoder.createSource(animFile)
                                            val drawable = ImageDecoder.decodeDrawable(sourceObj)
                                            imageView.setImageDrawable(drawable)
                                            if (drawable is AnimatedImageDrawable) {
                                                drawable.start()
                                            }
                                        }.onFailure {
                                            if (!bmp.isRecycled) imageView.setImageBitmap(bmp)
                                        }
                                    }
                                },
                                modifier = imageModifier
                            )
                        } else if (!bmp.isRecycled) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = alt.ifBlank { "图片" },
                                contentScale = if (isGalleryItem) ContentScale.Crop else ContentScale.Fit,
                                modifier = imageModifier
                            )
                        }
                    }
                }

                is MediaImageLoadResult.Failure -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (isGalleryItem) 160.dp else 120.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "图片加载失败",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.text2
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = res.message.take(72),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.text3,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.borderSoft),
                                modifier = Modifier.clickable { reloadTick++ }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Retry,
                                        contentDescription = null,
                                        tint = colors.accentStrong,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "重试",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accentStrong
                                    )
                                }
                            }
                            if (canOpenExternal) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.surface,
                                    border = BorderStroke(1.dp, colors.borderSoft),
                                    modifier = Modifier.clickable {
                                        runCatching {
                                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(source.trim())).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            context.startActivity(intent)
                                        }
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.OpenExternal,
                                            contentDescription = null,
                                            tint = colors.text2,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = "打开原图",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.text2
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (alt.isNotBlank()) {
                Text(
                    text = alt,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                    color = colors.text2,
                    maxLines = if (isGalleryItem) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface.copy(alpha = 0.7f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
fun ImageLightboxDialog(
    images: List<MarkdownBlock.Image>,
    initialIndex: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val loader = LocalMediaImageLoader.current
    val scope = rememberCoroutineScope()
    var currentIndex by remember(images, initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, (images.size - 1).coerceAtLeast(0)))
    }
    var scale by remember(currentIndex) { mutableFloatStateOf(1f) }
    var offsetX by remember(currentIndex) { mutableFloatStateOf(0f) }
    var offsetY by remember(currentIndex) { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }

    val current = images.getOrNull(currentIndex) ?: return
    val loadResult by produceState<MediaImageLoadResult?>(
        initialValue = null,
        key1 = current.source,
        key2 = loader
    ) {
        value = loader?.load(
            source = current.source,
            maxDimensionPx = 2_560,
            pixelScale = 1.0f
        ) ?: MediaImageLoadResult.Failure("未配置图片加载器")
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
                .background(Color.Black.copy(alpha = 0.94f))
        ) {
            // Interactive zoomed image viewport
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(currentIndex) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.2f
                                }
                            }
                        )
                    }
                    .pointerInput(currentIndex) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = newScale
                            if (newScale > 1f) {
                                offsetX += pan.x
                                offsetY += pan.y
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                when (val res = loadResult) {
                    null -> CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    is MediaImageLoadResult.Success -> {
                        if (!res.bitmap.isRecycled) {
                            Image(
                                bitmap = res.bitmap.asImageBitmap(),
                                contentDescription = current.alt.ifBlank { "大图预览" },
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        translationX = offsetX
                                        translationY = offsetY
                                    }
                            )
                        }
                    }
                    is MediaImageLoadResult.Failure -> {
                        Text(
                            text = "无法加载原图：${res.message}",
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                }
            }

            // Top bar: page indicator + save + close
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (images.size > 1) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "${currentIndex + 1} / ${images.size}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (loader != null && loadResult is MediaImageLoadResult.Success) {
                    val isLocal = ImageUrlSanitizer.isLocalImageSource(current.source)
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Color.White.copy(alpha = 0.18f),
                        modifier = Modifier.clickable(enabled = !saving) {
                            saving = true
                            scope.launch {
                                val res = loader.saveToGallery(current.source, current.alt)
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
                            text = if (saving) "保存中…" else if (isLocal) "另存到相册" else "保存到相册",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Bottom bar: caption + multi-image prev/next buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (current.alt.isNotBlank()) {
                    Text(
                        text = current.alt,
                        color = Color.White.copy(alpha = 0.92f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (images.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.White.copy(alpha = if (currentIndex > 0) 0.2f else 0.08f),
                            modifier = Modifier.clickable(enabled = currentIndex > 0) {
                                currentIndex--
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Back,
                                    contentDescription = "上一张",
                                    tint = Color.White.copy(alpha = if (currentIndex > 0) 1f else 0.4f),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "上一张",
                                    color = Color.White.copy(alpha = if (currentIndex > 0) 1f else 0.4f),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.White.copy(alpha = if (currentIndex < images.lastIndex) 0.2f else 0.08f),
                            modifier = Modifier.clickable(enabled = currentIndex < images.lastIndex) {
                                currentIndex++
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "下一张",
                                    color = Color.White.copy(alpha = if (currentIndex < images.lastIndex) 1f else 0.4f),
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Icon(
                                    imageVector = AppIcons.ChevronRight,
                                    contentDescription = "下一张",
                                    tint = Color.White.copy(alpha = if (currentIndex < images.lastIndex) 1f else 0.4f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
