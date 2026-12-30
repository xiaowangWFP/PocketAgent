package com.pocketagent.tools.system

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.PrivacyShield
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.currentPrivacyGrant
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

/**
 * Unified allowlisted Android ContentProvider gateway replacing media_store (query_recent),
 * search_contacts, and Calendar CRUD actions from system_calendar_alarm.
 */
class ContentProviderTool(
    private val context: Context
) : AgentTool {

    override val name = "content_provider"
    override val description =
        "Android ContentProvider 统一数据网关（白名单保护 + 隐私护盾自动脱敏）：" +
            "query（通用只读查询：uri 支持别名 media/images/screenshots/videos/audio/downloads/contacts/contacts_phone/contacts_email/calendar/calendar_events/sms/call_log 或白名单 content:// URI，配合 projection/selection/selectionArgs/sortOrder/limit）、" +
            "media_recent（按时间与类型快速检索最新照片/截图/视频/音频/下载）、" +
            "contacts_search / contacts_create（检索或新建联系人）、" +
            "calendar_list / calendar_create / calendar_update / calendar_delete（系统日历日程增删改查）。"

    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    listOf(
                        "query",
                        "media_recent",
                        "contacts_search",
                        "contacts_create",
                        "calendar_list",
                        "calendar_create",
                        "calendar_update",
                        "calendar_delete"
                    ).forEach { add(JsonPrimitive(it)) }
                })
            }
            putJsonObject("uri") {
                put("type", "string")
                put("description", "query 目标别名（media/images/screenshots/videos/audio/downloads/contacts/contacts_phone/contacts_email/calendar/calendar_events/sms/call_log）或白名单 content:// URI")
            }
            putJsonObject("projection") {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "query 返回列名列表（可选）")
            }
            putJsonObject("selection") {
                put("type", "string")
                put("description", "query SQL WHERE 子句（不含 WHERE，建议配合 ? 占位符）")
            }
            putJsonObject("selectionArgs") {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "query 参数绑定列表")
            }
            putJsonObject("sortOrder") {
                put("type", "string")
                put("description", "query 排序条件（如 date_modified DESC）")
            }
            putJsonObject("mediaType") {
                put("type", "string")
                put("description", "media_recent 类型：images/screenshots/videos/audio/downloads/all（默认）")
            }
            putJsonObject("query") {
                put("type", "string")
                put("description", "media_recent 文件名关键词或 contacts_search 姓名/手机号/邮箱关键词")
            }
            putJsonObject("hours") {
                put("type", "integer")
                put("description", "media_recent 回溯小时数（默认 168 即 7 天，0 不限）")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "最多返回条数（默认 20，上限 60）")
            }
            putJsonObject("name") {
                put("type", "string")
                put("description", "contacts_create 联系人姓名")
            }
            putJsonObject("phone") {
                put("type", "string")
                put("description", "contacts_create 手机号")
            }
            putJsonObject("email") {
                put("type", "string")
                put("description", "contacts_create 邮箱")
            }
            putJsonObject("company") {
                put("type", "string")
                put("description", "contacts_create 公司或备注")
            }
            putJsonObject("eventId") {
                put("type", "integer")
                put("description", "calendar_update / calendar_delete 目标日程 ID")
            }
            putJsonObject("title") {
                put("type", "string")
                put("description", "calendar_create / calendar_update 日程标题")
            }
            putJsonObject("startTimeIso") {
                put("type", "string")
                put("description", "ISO 时间（如 2026-12-25T15:00:00）")
            }
            putJsonObject("endTimeIso") {
                put("type", "string")
                put("description", "可选结束时间 ISO")
            }
            putJsonObject("location") {
                put("type", "string")
                put("description", "可选日程地点")
            }
            putJsonObject("description") {
                put("type", "string")
                put("description", "可选日程备注")
            }
            putJsonObject("remindMinutesBefore") {
                put("type", "integer")
                put("description", "calendar_create 提前提醒分钟数（默认 15）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        return when (args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()) {
            "query", "media_recent", "contacts_search", "calendar_list" -> RiskLevel.READ_ONLY
            "calendar_delete" -> RiskLevel.CONFIRM_REQUIRED
            "contacts_create", "calendar_create", "calendar_update" -> RiskLevel.SAFE_WRITE
            else -> RiskLevel.READ_ONLY
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "未命名"
        val start = args["startTimeIso"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val eventId = args["eventId"]?.jsonPrimitive?.longOrNull
        return when (action) {
            "contacts_create" -> listOf(
                DiffPreview(
                    "cp_contact",
                    "新建联系人",
                    args["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["phone"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                )
            )
            "calendar_delete" -> listOf(DiffPreview("cp_cal_del", "删日程", "eventId=$eventId $title", null))
            "calendar_update" -> listOf(DiffPreview("cp_cal_upd", "改日程", "eventId=$eventId", "$title · $start"))
            else -> listOf(DiffPreview("cp_cal_new", "加日历", "$title · $start", null))
        }
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        when (args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()) {
            "contacts_create" -> "确认新建联系人"
            "calendar_delete" -> "确认删除日历日程"
            "calendar_update" -> "确认修改日历日程"
            else -> "确认添加日历日程"
        }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                ?: return@withContext ToolResult(false, "缺少参数 action")
            when (action) {
                "query" -> executeQuery(args)
                "media_recent" -> executeMediaRecent(
                    mediaType = args["mediaType"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "all",
                    query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    hours = (args["hours"]?.jsonPrimitive?.intOrNull ?: 168).coerceIn(0, 8760),
                    limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 60)
                )
                "contacts_search" -> searchContacts(args)
                "contacts_create" -> createContact(args)
                "calendar_list" -> listCalendarEvents(args)
                "calendar_create" -> createCalendarEvent(args)
                "calendar_update" -> updateCalendarEvent(args)
                "calendar_delete" -> deleteCalendarEvent(args)
                else -> ToolResult(false, "不支持的 content_provider 动作：$action")
            }
        }

    private suspend fun executeQuery(args: JsonObject): ToolResult {
        val rawUri = args["uri"]?.jsonPrimitive?.contentOrNull
        val target = resolveQueryTarget(rawUri)
            .getOrElse { return ToolResult(false, it.message ?: "无效的 uri 参数") }

        val perm = target.requiredPermission
        if (perm != null && ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED) {
            return ToolResult(false, "尚未授予访问权限（$perm），请在「设置 → 权限与工具」开启后重试。")
        }

        val projList = (args["projection"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
        val projection = validateProjection(projList)
            .getOrElse { return ToolResult(false, it.message ?: "projection 参数不合法") }

        val rawSelection = args["selection"]?.jsonPrimitive?.contentOrNull
        var selection = validateSqlClause(rawSelection, "selection")
            .getOrElse { return ToolResult(false, it.message ?: "selection 参数不合法") }

        if (rawUri?.trim()?.lowercase() == "screenshots" && selection == null) {
            @Suppress("DEPRECATION")
            selection = "${MediaStore.MediaColumns.DATA} LIKE '%Screenshots%'"
        }

        val selectionArgs = (args["selectionArgs"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toTypedArray()

        val sortOrder = validateSqlClause(args["sortOrder"]?.jsonPrimitive?.contentOrNull, "sortOrder")
            .getOrElse { return ToolResult(false, it.message ?: "sortOrder 参数不合法") }

        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 60)
        val grant = currentPrivacyGrant()

        return runCatching {
            val rows = mutableListOf<JsonObject>()
            context.contentResolver.query(
                Uri.parse(target.uriString),
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val colCount = cursor.columnCount
                val colNames = Array(colCount) { idx -> cursor.getColumnName(idx) ?: "col_$idx" }
                while (cursor.moveToNext() && rows.size < limit) {
                    rows += buildJsonObject {
                        for (i in 0 until colCount) {
                            when (cursor.getType(i)) {
                                Cursor.FIELD_TYPE_NULL -> put(colNames[i], null as String?)
                                Cursor.FIELD_TYPE_INTEGER -> put(colNames[i], cursor.getLong(i))
                                Cursor.FIELD_TYPE_FLOAT -> put(colNames[i], cursor.getDouble(i))
                                Cursor.FIELD_TYPE_BLOB -> put(colNames[i], "[blob:${cursor.getBlob(i)?.size ?: 0}B]")
                                else -> {
                                    val s = cursor.getString(i).orEmpty()
                                    put(colNames[i], if (s.length > 300) s.take(300) + "…" else s)
                                }
                            }
                        }
                    }
                }
            }
            val rawJson = buildJsonObject {
                put("uri", target.uriString)
                put("rowCount", rows.size)
                put("rows", buildJsonArray { rows.forEach { add(it) } })
            }.toString()
            val bounded = if (rawJson.length > MAX_QUERY_OUTPUT_CHARS) {
                rawJson.take(MAX_QUERY_OUTPUT_CHARS) + "\n...(已截断，共 ${rawJson.length} 字符)"
            } else {
                rawJson
            }
            val redacted = PrivacyShield.redactSensitiveText(bounded, grant)
            val suffix = if (redacted.redactedScopes.isNotEmpty()) {
                "\n[隐私护盾已屏蔽：${redacted.redactedScopes.joinToString(" / ") { it.label }}。如需读取，请切换到 4 档无限制模式]"
            } else ""
            val lowerAlias = rawUri?.trim()?.lowercase().orEmpty()
            val isMediaCollection = lowerAlias in setOf("media", "images", "screenshots", "videos", "audio") ||
                target.uriString.contains("media/external/images") ||
                target.uriString.contains("media/external/video") ||
                target.uriString.contains("media/external/audio")
            val mediaHint = if (rows.isNotEmpty() && isMediaCollection) {
                "\n提示：若用户想看/听其中本机图片、音频或视频，请直接在回复中用 ![简短说明](文件路径) 内联展示，勿擅自调 open_file 跳转，也无需额外附本地下载链接。"
            } else ""
            ToolResult(true, redacted.text + suffix + mediaHint)
        }.getOrElse { err ->
            ToolResult(false, "查询 ContentProvider 失败（${target.uriString}）：${err.message}")
        }
    }

    private fun executeMediaRecent(
        mediaType: String,
        query: String,
        hours: Int,
        limit: Int
    ): ToolResult {
        val collection: Uri = when (mediaType) {
            "images", "screenshots" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            "downloads" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            else -> MediaStore.Files.getContentUri("external")
        }

        val selections = mutableListOf<String>()
        val selArgs = mutableListOf<String>()

        if (hours > 0) {
            val cutoffSec = (System.currentTimeMillis() / 1000L) - hours * 3600L
            selections += "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?"
            selArgs += cutoffSec.toString()
        }
        if (mediaType == "screenshots") {
            @Suppress("DEPRECATION")
            selections += "${MediaStore.MediaColumns.DATA} LIKE ?"
            selArgs += "%Screenshots%"
        }
        if (query.isNotEmpty()) {
            selections += "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
            selArgs += "%$query%"
        }
        if (mediaType == "all") {
            selections += "${MediaStore.MediaColumns.SIZE} > 0"
        }

        @Suppress("DEPRECATION")
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.MIME_TYPE
        )
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
        val zone = ZoneId.systemDefault()
        val rows = mutableListOf<String>()

        return runCatching {
            context.contentResolver.query(
                collection,
                projection,
                if (selections.isEmpty()) null else selections.joinToString(" AND "),
                if (selArgs.isEmpty()) null else selArgs.toTypedArray(),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < limit) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1).orEmpty().ifBlank { "item_$id" }
                    val size = cursor.getLong(2)
                    val modSec = cursor.getLong(3)
                    val path = cursor.getString(4).orEmpty()
                    val mime = cursor.getString(5).orEmpty()
                    val ts = Instant.ofEpochSecond(modSec).atZone(zone).format(fmt)
                    val sizeLabel = formatSize(size)
                    val uriHint = path.ifBlank { ContentUris.withAppendedId(collection, id).toString() }
                    rows += "- [$ts] $name ($sizeLabel${if (mime.isNotBlank()) ", $mime" else ""}) · $uriHint"
                }
            }
            if (rows.isEmpty()) {
                ToolResult(true, "未在媒体库中找到符合条件的记录（type=$mediaType, hours=$hours）。")
            } else {
                val hint = if (mediaType in setOf("images", "screenshots", "audio", "videos", "all")) {
                    "\n提示：若用户想看/听其中本机图片、音频或视频，请直接在回复中用 ![简短说明](文件路径) 默认内联嵌入对话框，勿擅自调 open_file 跳转，也无需额外附本地下载链接。"
                } else ""
                ToolResult(true, "共找到 ${rows.size} 条最新媒体/文件：\n${rows.joinToString("\n")}$hint")
            }
        }.getOrElse { ToolResult(false, "查询 MediaStore 失败（请确认已授存储或媒体权限）：${it.message}") }
    }

    private suspend fun searchContacts(args: JsonObject): ToolResult {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return ToolResult(
                false,
                "尚未授予通讯录读取权限，请引导用户前往「设置 → 权限与工具 → 通讯录读写权限」开启。"
            )
        }
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)
        val grant = currentPrivacyGrant()

        val entries = linkedMapOf<String, MutableSet<String>>()
        runCatching {
            val phoneSelection = if (query.isNotEmpty()) {
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
            } else null
            val phoneArgs = if (query.isNotEmpty()) arrayOf("%$query%", "%$query%") else null
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                phoneSelection,
                phoneArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && entries.size < limit) {
                    val name = cursor.getString(0)?.trim().orEmpty().ifBlank { "未命名" }
                    val num = cursor.getString(1)?.replace(Regex("\\s+"), "").orEmpty()
                    if (num.isNotEmpty()) {
                        entries.getOrPut(name) { linkedSetOf() } += num
                    }
                }
            }

            if (entries.size < limit) {
                val emailSelection = if (query.isNotEmpty()) {
                    "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Email.ADDRESS} LIKE ?"
                } else null
                val emailArgs = if (query.isNotEmpty()) arrayOf("%$query%", "%$query%") else null
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Email.ADDRESS
                    ),
                    emailSelection,
                    emailArgs,
                    "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} ASC"
                )?.use { cursor ->
                    while (cursor.moveToNext() && entries.size < limit) {
                        val name = cursor.getString(0)?.trim().orEmpty().ifBlank { "未命名" }
                        val email = cursor.getString(1)?.trim().orEmpty()
                        if (email.isNotEmpty()) {
                            entries.getOrPut(name) { linkedSetOf() } += email
                        }
                    }
                }
            }
        }.onFailure { err ->
            return ToolResult(false, "查询通讯录失败：${err.message}")
        }

        return if (entries.isEmpty()) {
            ToolResult(true, if (query.isEmpty()) "通讯录为空。" else "未找到匹配「$query」的联系人。")
        } else {
            val lines = entries.entries.joinToString("\n") { (name, vals) ->
                "- $name：${vals.joinToString(" / ")}"
            }
            val redacted = PrivacyShield.redactSensitiveText("找到 ${entries.size} 位联系人：\n$lines", grant)
            ToolResult(true, redacted.text)
        }
    }

    private fun createContact(args: JsonObject): ToolResult {
        val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val phone = args["phone"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val email = args["email"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val company = args["company"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (name.isEmpty()) return ToolResult(false, "contacts_create 需要提供联系人姓名 name")

        val canWrite = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (canWrite) {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                    .build()
            )
            if (phone.isNotEmpty()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                        .build()
                )
            }
            if (email.isNotEmpty()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                        .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_WORK)
                        .build()
                )
            }
            if (company.isNotEmpty()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, company)
                        .withValue(ContactsContract.CommonDataKinds.Organization.TYPE, ContactsContract.CommonDataKinds.Organization.TYPE_WORK)
                        .build()
                )
            }
            val res = runCatching {
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            }
            if (res.isSuccess) {
                return ToolResult(true, "已新建联系人：「$name」${if (phone.isNotEmpty()) " ($phone)" else ""}。")
            }
        }

        return runCatching {
            val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                putExtra(ContactsContract.Intents.Insert.NAME, name)
                if (phone.isNotEmpty()) putExtra(ContactsContract.Intents.Insert.PHONE, phone)
                if (email.isNotEmpty()) putExtra(ContactsContract.Intents.Insert.EMAIL, email)
                if (company.isNotEmpty()) putExtra(ContactsContract.Intents.Insert.COMPANY, company)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已拉起系统新建联系人界面（预填「$name」），请确认保存。")
        }.getOrElse { ToolResult(false, "新建联系人失败：${it.message}") }
    }

    private fun hasReadCal(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun hasWriteCal(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun listCalendarEvents(args: JsonObject): ToolResult {
        if (!hasReadCal()) {
            return ToolResult(false, "尚未授予日历读取权限，请引导用户前往「设置 → 权限与工具 → 日历读写权限」开启后重试。")
        }
        val zone = ZoneId.systemDefault()
        val start = args["startTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
            ?: LocalDate.now(zone).atStartOfDay(zone)
        val end = args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
            ?: start.plusDays(7)
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)

        return runCatching {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, start.toInstant().toEpochMilli())
            ContentUris.appendId(builder, end.toInstant().toEpochMilli())
            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION
            )
            val rows = mutableListOf<String>()
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < 30) {
                    val eventId = cursor.getLong(0)
                    val title = cursor.getString(1).orEmpty().ifBlank { "(无标题)" }
                    val beginDt = Instant.ofEpochMilli(cursor.getLong(2)).atZone(zone).format(fmt)
                    val endDt = Instant.ofEpochMilli(cursor.getLong(3)).atZone(zone).format(fmt)
                    val loc = cursor.getString(4).orEmpty()
                    val locSuffix = if (loc.isNotBlank()) " @ $loc" else ""
                    rows += "- [eventId=$eventId] $beginDt ~ $endDt | $title$locSuffix"
                }
            }
            if (rows.isEmpty()) {
                ToolResult(true, "在 ${start.format(fmt)} ~ ${end.format(fmt)} 期间暂无日程。")
            } else {
                ToolResult(true, "共查到 ${rows.size} 条日程：\n${rows.joinToString("\n")}")
            }
        }.getOrElse { err ->
            ToolResult(false, "查询日历失败：${err.message}")
        }
    }

    private fun createCalendarEvent(args: JsonObject): ToolResult {
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { "PocketAgent 提醒" }
        val startRaw = args["startTimeIso"]?.jsonPrimitive?.contentOrNull
            ?: return ToolResult(false, "缺少 startTimeIso 参数")
        val startTime = parseDateTime(startRaw)
            ?: return ToolResult(false, "无法解析时间格式：$startRaw")
        val endTime = args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
            ?: startTime.plusHours(1)
        val remindBefore = args["remindMinutesBefore"]?.jsonPrimitive?.intOrNull ?: 15
        val location = args["location"]?.jsonPrimitive?.contentOrNull?.trim()
        val desc = args["description"]?.jsonPrimitive?.contentOrNull?.trim()

        if (hasWriteCal() && hasReadCal()) {
            val inserted = runCatching { insertCalendarEvent(title, startTime, endTime, remindBefore, location, desc) }
            if (inserted.isSuccess) {
                val idInfo = inserted.getOrNull()?.let { " (eventId=$it)" }.orEmpty()
                return ToolResult(
                    true,
                    "已写入系统日历：「$title」 (${startTime.toLocalDateTime()})$idInfo"
                )
            }
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startTime.toInstant().toEpochMilli())
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTime.toInstant().toEpochMilli())
            if (!location.isNullOrBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            if (!desc.isNullOrBlank()) putExtra(CalendarContract.Events.DESCRIPTION, desc)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult(true, "已拉起系统日历创建页（预填「$title」），请点保存确认。")
        }.getOrElse {
            ToolResult(false, "无法打开系统日历：${it.message}")
        }
    }

    private fun updateCalendarEvent(args: JsonObject): ToolResult {
        if (!hasWriteCal() || !hasReadCal()) {
            return ToolResult(false, "尚未授予日历读写权限，请在「设置 → 权限与工具」开启。")
        }
        val eventId = args["eventId"]?.jsonPrimitive?.longOrNull
            ?: return ToolResult(false, "缺少 eventId 参数（请先用 action=calendar_list 查询日程 ID）。")
        val values = ContentValues()
        args["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
            values.put(CalendarContract.Events.TITLE, it)
        }
        args["startTimeIso"]?.jsonPrimitive?.contentOrNull?.let { raw ->
            val dt = parseDateTime(raw) ?: return ToolResult(false, "无法解析 startTimeIso：$raw")
            values.put(CalendarContract.Events.DTSTART, dt.toInstant().toEpochMilli())
        }
        args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { raw ->
            val dt = parseDateTime(raw) ?: return ToolResult(false, "无法解析 endTimeIso：$raw")
            values.put(CalendarContract.Events.DTEND, dt.toInstant().toEpochMilli())
        }
        args["location"]?.jsonPrimitive?.contentOrNull?.let {
            values.put(CalendarContract.Events.EVENT_LOCATION, it.trim())
        }
        args["description"]?.jsonPrimitive?.contentOrNull?.let {
            values.put(CalendarContract.Events.DESCRIPTION, it.trim())
        }
        if (values.size() == 0) {
            return ToolResult(false, "请至少提供一个要修改的字段（title/startTimeIso/endTimeIso/location/description）。")
        }
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val count = context.contentResolver.update(uri, values, null, null)
            if (count > 0) {
                ToolResult(true, "已更新日程 eventId=$eventId。")
            } else {
                ToolResult(false, "未找到或无法修改日程 eventId=$eventId。")
            }
        }.getOrElse { ToolResult(false, "修改日程失败：${it.message}") }
    }

    private fun deleteCalendarEvent(args: JsonObject): ToolResult {
        if (!hasWriteCal() || !hasReadCal()) {
            return ToolResult(false, "尚未授予日历读写权限，请在「设置 → 权限与工具」开启。")
        }
        val eventId = args["eventId"]?.jsonPrimitive?.longOrNull
            ?: return ToolResult(false, "缺少 eventId 参数（请先用 action=calendar_list 查询日程 ID）。")
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val count = context.contentResolver.delete(uri, null, null)
            if (count > 0) {
                ToolResult(true, "已删除日程 eventId=$eventId。")
            } else {
                ToolResult(false, "未找到日程 eventId=$eventId。")
            }
        }.getOrElse { ToolResult(false, "删除日程失败：${it.message}") }
    }

    private fun insertCalendarEvent(
        title: String,
        start: ZonedDateTime,
        end: ZonedDateTime,
        remindMinutesBefore: Int,
        location: String?,
        description: String?
    ): Long? {
        val calId = findPrimaryCalendarId() ?: error("未找到可用的系统日历账户")
        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, end.toInstant().toEpochMilli())
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            if (!location.isNullOrBlank()) put(CalendarContract.Events.EVENT_LOCATION, location)
            if (!description.isNullOrBlank()) put(CalendarContract.Events.DESCRIPTION, description)
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: error("日历写入失败")
        val eventId = uri.lastPathSegment?.toLongOrNull()
        if (eventId != null && remindMinutesBefore >= 0) {
            val remValues = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, remindMinutesBefore)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, remValues)
        }
        return eventId
    }

    private fun findPrimaryCalendarId(): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY)
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            null
        )?.use { cursor ->
            var fallback: Long? = null
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val primary = cursor.getInt(1) == 1
                if (primary) return id
                if (fallback == null) fallback = id
            }
            return fallback
        }
        return null
    }

    private fun parseDateTime(raw: String): ZonedDateTime? {
        val s = raw.trim()
        val zone = ZoneId.systemDefault()
        return runCatching { OffsetDateTime.parse(s).atZoneSameInstant(zone) }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(s).withZoneSameInstant(zone) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s).atZone(zone) }.getOrNull()
            ?: runCatching { Instant.parse(s).atZone(zone) }.getOrNull()
            ?: runCatching { LocalDate.parse(s).atStartOfDay(zone) }.getOrNull()
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    data class ResolvedContentTarget(
        val uriString: String,
        val authority: String,
        val requiredPermission: String?
    )

    companion object {
        private const val MAX_QUERY_OUTPUT_CHARS = 12_000

        private val ALLOWED_AUTHORITIES = setOf(
            "media",
            "com.android.contacts",
            "contacts",
            "com.android.calendar",
            "sms",
            "mms-sms",
            "call_log",
            "downloads"
        )

        private val ALIAS_MAP = mapOf(
            "media" to ResolvedContentTarget("content://media/external/file", "media", null),
            "images" to ResolvedContentTarget("content://media/external/images/media", "media", null),
            "screenshots" to ResolvedContentTarget("content://media/external/images/media", "media", null),
            "videos" to ResolvedContentTarget("content://media/external/video/media", "media", null),
            "audio" to ResolvedContentTarget("content://media/external/audio/media", "media", null),
            "downloads" to ResolvedContentTarget("content://media/external/downloads", "media", null),
            "contacts" to ResolvedContentTarget(
                "content://com.android.contacts/contacts",
                "com.android.contacts",
                Manifest.permission.READ_CONTACTS
            ),
            "contacts_phone" to ResolvedContentTarget(
                "content://com.android.contacts/data/phones",
                "com.android.contacts",
                Manifest.permission.READ_CONTACTS
            ),
            "contacts_email" to ResolvedContentTarget(
                "content://com.android.contacts/data/emails",
                "com.android.contacts",
                Manifest.permission.READ_CONTACTS
            ),
            "calendar" to ResolvedContentTarget(
                "content://com.android.calendar/calendars",
                "com.android.calendar",
                Manifest.permission.READ_CALENDAR
            ),
            "calendar_events" to ResolvedContentTarget(
                "content://com.android.calendar/events",
                "com.android.calendar",
                Manifest.permission.READ_CALENDAR
            ),
            "sms" to ResolvedContentTarget("content://sms", "sms", Manifest.permission.READ_SMS),
            "call_log" to ResolvedContentTarget("content://call_log/calls", "call_log", Manifest.permission.READ_CALL_LOG)
        )

        private val COLUMN_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
        private val BLOCKED_SQL_KEYWORD_REGEX = Regex(
            "\\b(UNION|DROP|DELETE|INSERT|UPDATE|ATTACH|PRAGMA)\\b",
            RegexOption.IGNORE_CASE
        )

        fun resolveQueryTarget(rawUri: String?): Result<ResolvedContentTarget> {
            val cleaned = rawUri?.trim().orEmpty()
            if (cleaned.isEmpty()) {
                return Result.failure(IllegalArgumentException("缺少参数 uri"))
            }
            ALIAS_MAP[cleaned.lowercase()]?.let { return Result.success(it) }

            if (!cleaned.startsWith("content://", ignoreCase = true)) {
                return Result.failure(
                    IllegalArgumentException("不支持的 uri：$cleaned（仅允许预置别名或白名单 content:// URI）")
                )
            }
            val afterScheme = cleaned.substring("content://".length)
            val authorityRaw = afterScheme
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .trim()
            if (authorityRaw.isEmpty() || authorityRaw.contains('@')) {
                return Result.failure(SecurityException("安全拦截：非法的 ContentProvider authority：$authorityRaw"))
            }
            val authority = authorityRaw.lowercase()
            if (authority !in ALLOWED_AUTHORITIES) {
                return Result.failure(
                    SecurityException("安全拦截：ContentProvider authority 不在白名单内：$authority")
                )
            }
            val perm = when (authority) {
                "com.android.contacts", "contacts" -> Manifest.permission.READ_CONTACTS
                "com.android.calendar" -> Manifest.permission.READ_CALENDAR
                "sms", "mms-sms" -> Manifest.permission.READ_SMS
                "call_log" -> Manifest.permission.READ_CALL_LOG
                else -> null
            }
            return Result.success(ResolvedContentTarget(cleaned, authority, perm))
        }

        fun validateProjection(columns: List<String>?): Result<Array<String>?> {
            if (columns.isNullOrEmpty()) return Result.success(null)
            val cleaned = ArrayList<String>(columns.size)
            for (raw in columns) {
                val col = raw.trim()
                if (!COLUMN_NAME_REGEX.matches(col)) {
                    return Result.failure(IllegalArgumentException("非法的 projection 列名：$raw"))
                }
                cleaned += col
            }
            return Result.success(cleaned.toTypedArray())
        }

        fun validateSqlClause(clause: String?, clauseName: String): Result<String?> {
            if (clause.isNullOrBlank()) return Result.success(null)
            val trimmed = clause.trim()
            if (trimmed.contains(';') || trimmed.contains("--") ||
                trimmed.contains("/*") || trimmed.contains("*/")
            ) {
                return Result.failure(SecurityException("安全拦截：$clauseName 包含禁止的 SQL 分隔符或注释"))
            }
            if (BLOCKED_SQL_KEYWORD_REGEX.containsMatchIn(trimmed)) {
                return Result.failure(SecurityException("安全拦截：$clauseName 包含禁止的 SQL 关键字"))
            }
            return Result.success(trimmed)
        }
    }
}
