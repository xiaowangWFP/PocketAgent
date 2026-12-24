package com.pocketagent.ui.share

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.MainActivity
import com.pocketagent.PocketAgentApp
import com.pocketagent.data.prefs.AppSettingsSnapshot
import com.pocketagent.ui.theme.PocketAgentTheme
import com.pocketagent.ui.theme.PocketTheme
import java.io.File

class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val settingsPrefs = (application as PocketAgentApp).container.settingsPrefs
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        val streamUris: List<Uri> = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            raw.orEmpty().take(10)
        } else {
            val single: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            listOfNotNull(single)
        }

        val copiedFiles = streamUris.mapNotNull { copySharedUri(it) }
        val previewLabel = when {
            copiedFiles.size == 1 -> "文件：${copiedFiles.first().name}"
            copiedFiles.size > 1 -> "已接收 ${copiedFiles.size} 个文件：${copiedFiles.take(3).joinToString("、") { it.name }}${if (copiedFiles.size > 3) " 等" else ""}"
            !sharedText.isNullOrBlank() -> "文本：${sharedText.take(80)}"
            else -> "未检测到可处理内容"
        }

        setContent {
            val settings by settingsPrefs.settingsFlow
                .collectAsStateWithLifecycle(initialValue = AppSettingsSnapshot())
            PocketAgentTheme(themeMode = settings.themeMode) {
                val colors = PocketTheme.colors
                var instruction by remember { mutableStateOf("") }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.scrim)
                        .clickable { finish() }
                        .navigationBarsPadding()
                        .imePadding(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = false) {},
                        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Column(
                            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 22.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .width(38.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(colors.border)
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "交给 PocketAgent 处理",
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.text
                            )
                            Spacer(modifier = Modifier.height(5.dp))
                            Text(
                                text = previewLabel,
                                fontSize = 12.5.sp,
                                color = colors.text2
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    "总结内容" to "请读取并总结核心要点：",
                                    "提炼日程" to "请从中提取时间/日程并帮我加入日历：",
                                    "归档建议" to "请识别关键信息并给出重命名归档建议："
                                ).forEach { (label, prefix) ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.surface2,
                                        modifier = Modifier.clickable {
                                            launchMainWithPrompt(buildPrompt(prefix, copiedFiles, sharedText))
                                        }
                                    ) {
                                        Text(
                                            text = label,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.text,
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = instruction,
                                onValueChange = { instruction = it },
                                placeholder = { Text("或输入自定义指令…", color = colors.text3) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                maxLines = 3,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.border,
                                    focusedContainerColor = colors.bg,
                                    unfocusedContainerColor = colors.bg
                                )
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { finish() },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, colors.border)
                                ) {
                                    Text("取消", color = colors.text2)
                                }
                                Button(
                                    onClick = {
                                        val prefix = instruction.trim().ifEmpty { "请分析并处理：" }
                                        launchMainWithPrompt(buildPrompt(prefix, copiedFiles, sharedText))
                                    },
                                    modifier = Modifier.weight(1.3f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent,
                                        contentColor = Color.White
                                    )
                                ) {
                                    Text("立即执行", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun buildPrompt(prefix: String, files: List<File>, text: String?): String {
        return when {
            files.size == 1 -> "$prefix\n文件路径：${files.first().absolutePath}"
            files.size > 1 -> buildString {
                append(prefix)
                append("\n文件路径列表（共 ").append(files.size).append(" 个）：\n")
                files.forEach { append("- ").append(it.absolutePath).append('\n') }
            }.trimEnd()
            !text.isNullOrBlank() -> "$prefix\n$text"
            else -> prefix
        }
    }

    private fun launchMainWithPrompt(prompt: String) {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_SHARED_PROMPT, prompt)
        }
        startActivity(mainIntent)
        finish()
    }

    private fun copySharedUri(uri: Uri): File? {
        return runCatching {
            val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: "shared_${System.currentTimeMillis()}"
            val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val dir = File(cacheDir, "shared_inputs").apply { mkdirs() }
            val dest = File(dir, "${System.currentTimeMillis() % 100000}_$safeName")
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            dest
        }.getOrNull()
    }
}
