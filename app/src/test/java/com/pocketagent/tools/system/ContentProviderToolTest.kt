package com.pocketagent.tools.system

import android.Manifest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentProviderToolTest {

    @Test
    fun resolveQueryTarget_resolvesAliasesAndAllowlistedUris() {
        val images = ContentProviderTool.resolveQueryTarget("images").getOrThrow()
        assertEquals("content://media/external/images/media", images.uriString)
        assertEquals("media", images.authority)
        assertNull(images.requiredPermission)

        val screenshots = ContentProviderTool.resolveQueryTarget("SCREENSHOTS").getOrThrow()
        assertEquals("content://media/external/images/media", screenshots.uriString)

        val contacts = ContentProviderTool.resolveQueryTarget("contacts_phone").getOrThrow()
        assertEquals("com.android.contacts", contacts.authority)
        assertEquals(Manifest.permission.READ_CONTACTS, contacts.requiredPermission)

        val calendar = ContentProviderTool.resolveQueryTarget("calendar_events").getOrThrow()
        assertEquals("com.android.calendar", calendar.authority)
        assertEquals(Manifest.permission.READ_CALENDAR, calendar.requiredPermission)

        val sms = ContentProviderTool.resolveQueryTarget("content://sms/inbox").getOrThrow()
        assertEquals("sms", sms.authority)
        assertEquals(Manifest.permission.READ_SMS, sms.requiredPermission)

        val callLog = ContentProviderTool.resolveQueryTarget("call_log").getOrThrow()
        assertEquals("call_log", callLog.authority)
        assertEquals(Manifest.permission.READ_CALL_LOG, callLog.requiredPermission)
    }

    @Test
    fun resolveQueryTarget_rejectsDisallowedAuthoritiesAndInvalidSchemes() {
        assertTrue(ContentProviderTool.resolveQueryTarget("").isFailure)
        assertTrue(ContentProviderTool.resolveQueryTarget("file:///etc/passwd").isFailure)
        assertTrue(ContentProviderTool.resolveQueryTarget("https://example.com").isFailure)
        assertTrue(ContentProviderTool.resolveQueryTarget("content://settings/secure").isFailure)
        assertTrue(ContentProviderTool.resolveQueryTarget("content://com.pocketagent.fileprovider/root").isFailure)
        assertTrue(ContentProviderTool.resolveQueryTarget("content://evil@media/external/file").isFailure)
        assertTrue(ContentProviderTool.resolveQueryTarget("unknown_alias").isFailure)
    }

    @Test
    fun validateProjection_acceptsSafeColumnsAndRejectsInjection() {
        assertNull(ContentProviderTool.validateProjection(null).getOrThrow())
        assertNull(ContentProviderTool.validateProjection(emptyList()).getOrThrow())
        assertArrayEquals(
            arrayOf("_id", "display_name", "date_modified"),
            ContentProviderTool.validateProjection(listOf("_id", " display_name ", "date_modified")).getOrThrow()
        )
        assertTrue(ContentProviderTool.validateProjection(listOf("name; DROP TABLE x")).isFailure)
        assertTrue(ContentProviderTool.validateProjection(listOf("count(*)")).isFailure)
        assertTrue(ContentProviderTool.validateProjection(listOf("1bad")).isFailure)
    }

    @Test
    fun validateSqlClause_acceptsNormalClausesAndBlocksSqlInjection() {
        assertNull(ContentProviderTool.validateSqlClause(null, "selection").getOrThrow())
        assertNull(ContentProviderTool.validateSqlClause("   ", "selection").getOrThrow())
        assertEquals(
            "display_name LIKE ?",
            ContentProviderTool.validateSqlClause("display_name LIKE ?", "selection").getOrThrow()
        )
        assertEquals(
            "date_modified DESC",
            ContentProviderTool.validateSqlClause("date_modified DESC", "sortOrder").getOrThrow()
        )

        assertTrue(ContentProviderTool.validateSqlClause("1=1; DROP TABLE foo", "selection").isFailure)
        assertTrue(ContentProviderTool.validateSqlClause("name = 'a' -- comment", "selection").isFailure)
        assertTrue(ContentProviderTool.validateSqlClause("a = 1 /* block */", "selection").isFailure)
        assertTrue(ContentProviderTool.validateSqlClause("1=1 UNION SELECT * FROM other", "selection").isFailure)
        assertTrue(ContentProviderTool.validateSqlClause("DELETE FROM foo", "selection").isFailure)
        assertTrue(ContentProviderTool.validateSqlClause("PRAGMA table_info(x)", "sortOrder").isFailure)
    }
}
