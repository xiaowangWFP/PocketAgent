package com.pocketagent.tools.system

import android.provider.Settings
import com.pocketagent.core.agent.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidIntentToolTest {

    @Test
    fun classifyUrlRisk_classifiesSchemesAccurately() {
        assertEquals(RiskLevel.READ_ONLY, AndroidIntentTool.classifyUrlRisk("https://search.bilibili.com/all?keyword=kt"))
        assertEquals(RiskLevel.READ_ONLY, AndroidIntentTool.classifyUrlRisk("http://127.0.0.1:8080"))
        assertEquals(RiskLevel.SAFE_WRITE, AndroidIntentTool.classifyUrlRisk("bilibili://search?keyword=test"))
        assertEquals(RiskLevel.SAFE_WRITE, AndroidIntentTool.classifyUrlRisk("amapuri://route/plan"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, AndroidIntentTool.classifyUrlRisk("tel:10086"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, AndroidIntentTool.classifyUrlRisk("alipays://platformapi/startapp"))
    }

    @Test
    fun validateUrl_blocksDangerousSchemesAndAcceptsSafeOnes() {
        assertTrue(AndroidIntentTool.validateUrl("https://example.com").isSuccess)
        assertTrue(AndroidIntentTool.validateUrl("bilibili://home").isSuccess)
        assertTrue(AndroidIntentTool.validateUrl("file:///etc/passwd").isFailure)
        assertTrue(AndroidIntentTool.validateUrl("content://com.android.contacts/data").isFailure)
        assertTrue(AndroidIntentTool.validateUrl("javascript:alert(1)").isFailure)
        assertTrue(AndroidIntentTool.validateUrl("intent://scan/#Intent;end").isFailure)
        assertTrue(AndroidIntentTool.validateUrl("").isFailure)
        assertTrue(AndroidIntentTool.validateUrl("example.com").isFailure)
    }

    @Test
    fun resolveSettingsAction_supportsEnglishChineseAndFallback() {
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, AndroidIntentTool.resolveSettingsAction("蓝牙"))
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, AndroidIntentTool.resolveSettingsAction("bluetooth"))
        assertEquals(Settings.ACTION_WIFI_SETTINGS, AndroidIntentTool.resolveSettingsAction("无线"))
        assertEquals(Settings.ACTION_WIFI_SETTINGS, AndroidIntentTool.resolveSettingsAction("wifi"))
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, AndroidIntentTool.resolveSettingsAction("应用详情"))
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, AndroidIntentTool.resolveSettingsAction("accessibility"))
        assertEquals(Settings.ACTION_SETTINGS, AndroidIntentTool.resolveSettingsAction("unknown_panel"))
    }

    @Test
    fun validateGenericIntent_enforcesPresenceBlockedActionsAndSchemes() {
        assertTrue(AndroidIntentTool.validateGenericIntent(null, null, null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("   ", "", "").isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.VIEW", "https://example.com", null).isSuccess)
        assertTrue(AndroidIntentTool.validateGenericIntent(null, null, "com.example/.MainActivity").isSuccess)

        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.DELETE", null, null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.UNINSTALL_PACKAGE", null, null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.FACTORY_RESET", null, null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.VIEW", "file:///etc/passwd", null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.VIEW", "content://sms", null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.VIEW", "javascript:alert(1)", null).isFailure)
        assertTrue(AndroidIntentTool.validateGenericIntent("android.intent.action.VIEW", "intent://x#Intent;end", null).isFailure)
    }

    @Test
    fun classifyGenericIntentRisk_matchesRiskPolicy() {
        assertEquals(
            RiskLevel.READ_ONLY,
            AndroidIntentTool.classifyGenericIntentRisk("android.settings.WIFI_SETTINGS", null)
        )
        assertEquals(
            RiskLevel.READ_ONLY,
            AndroidIntentTool.classifyGenericIntentRisk("android.intent.action.VIEW", "https://example.com")
        )
        assertEquals(
            RiskLevel.READ_ONLY,
            AndroidIntentTool.classifyGenericIntentRisk("android.intent.action.DELETE", null)
        )
        assertEquals(
            RiskLevel.CONFIRM_REQUIRED,
            AndroidIntentTool.classifyGenericIntentRisk("android.intent.action.CALL", "tel:10086")
        )
        assertEquals(
            RiskLevel.CONFIRM_REQUIRED,
            AndroidIntentTool.classifyGenericIntentRisk("android.intent.action.SENDTO", "smsto:10086")
        )
        assertEquals(
            RiskLevel.CONFIRM_REQUIRED,
            AndroidIntentTool.classifyGenericIntentRisk("android.intent.action.VIEW", "alipays://platformapi/startapp")
        )
        assertEquals(
            RiskLevel.SAFE_WRITE,
            AndroidIntentTool.classifyGenericIntentRisk("android.intent.action.VIEW", "bilibili://home")
        )
    }

    @Test
    fun parseHourMinute_supportsExplicitSimpleAndIsoFormats() {
        assertEquals(7 to 30, AndroidIntentTool.parseHourMinute(null, 7, 30))
        assertEquals(8 to 0, AndroidIntentTool.parseHourMinute(null, 8, null))
        assertNull(AndroidIntentTool.parseHourMinute(null, 24, 0))
        assertNull(AndroidIntentTool.parseHourMinute(null, 8, 60))

        assertEquals(6 to 15, AndroidIntentTool.parseHourMinute("6:15", null, null))
        assertEquals(21 to 45, AndroidIntentTool.parseHourMinute("21:45", null, null))
        assertNull(AndroidIntentTool.parseHourMinute("25:00", null, null))

        assertEquals(15 to 20, AndroidIntentTool.parseHourMinute("2026-12-25T15:20:00", null, null))
        assertNull(AndroidIntentTool.parseHourMinute("not-a-time", null, null))
    }

    @Test
    fun buildMapUri_formatsAllProviders() {
        assertTrue(AndroidIntentTool.buildMapUri("天安门", "transit", "amap").startsWith("amapuri://route/plan/?dname="))
        assertTrue(AndroidIntentTool.buildMapUri("天安门", "transit", "amap").contains("t=1"))
        assertTrue(AndroidIntentTool.buildMapUri("西湖", "walking", "baidu").startsWith("baidumap://map/direction?destination="))
        assertTrue(AndroidIntentTool.buildMapUri("西湖", "walking", "baidu").contains("mode=walking"))
        assertTrue(AndroidIntentTool.buildMapUri("上海虹桥", "driving", "geo").startsWith("geo:0,0?q="))
    }
}
