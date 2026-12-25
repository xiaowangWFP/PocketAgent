package com.pocketagent.tools.system

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Android ContactsContract tool supporting fast read-only search and safe contact creation.
 */
class ContactsTool(
    private val context: Context
) : AgentTool {

    override val name = "search_contacts"
    override val description = "检索或新建手机通讯录联系人：action=search（默认，只读模糊匹配姓名/手机号/邮箱）、action=create（新建联系人，授予写权限时静默写入，否则预填拉起系统新增页）。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    add(JsonPrimitive("search"))
                    add(JsonPrimitive("create"))
                })
                put("description", "操作类型：search（默认）/ create")
            }
            putJsonObject("query") {
                put("type", "string")
                put("description", "search：联系人姓名、电话数字片段或邮箱关键词（留空则返回前 limit 条）")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "search：最多返回条数，默认 20，最大 50")
            }
            putJsonObject("name") {
                put("type", "string")
                put("description", "create：联系人姓名")
            }
            putJsonObject("phone") {
                put("type", "string")
                put("description", "create：手机号")
            }
            putJsonObject("email") {
                put("type", "string")
                put("description", "create：可选邮箱")
            }
            putJsonObject("company") {
                put("type", "string")
                put("description", "create：可选公司/备注")
            }
        }
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "search"
        return if (action == "create") RiskLevel.SAFE_WRITE else RiskLevel.READ_ONLY
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val phone = args["phone"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return listOf(DiffPreview("contact_new", "新建联系人", name, phone.ifBlank { null }))
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "search"
            if (action == "create") {
                return@withContext createContact(args)
            }
            searchContacts(args)
        }

    private fun searchContacts(args: JsonObject): ToolResult {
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
            ToolResult(true, "找到 ${entries.size} 位联系人：\n$lines")
        }
    }

    private fun createContact(args: JsonObject): ToolResult {
        val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val phone = args["phone"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val email = args["email"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val company = args["company"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (name.isEmpty()) return ToolResult(false, "create 需要提供联系人姓名 name")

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

        // Graceful fallback: open prefilled system Add Contact screen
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
}
