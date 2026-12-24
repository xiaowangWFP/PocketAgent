package com.pocketagent.tools.system

import android.provider.Settings
import com.pocketagent.core.agent.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemActionToolTest {

    @Test
    fun classifyUrlRisk_classifiesSchemesAccurately() {
        assertEquals(RiskLevel.READ_ONLY, SystemActionTool.classifyUrlRisk("https://search.bilibili.com/all?keyword=kt"))
        assertEquals(RiskLevel.READ_ONLY, SystemActionTool.classifyUrlRisk("http://127.0.0.1:8080"))
        assertEquals(RiskLevel.SAFE_WRITE, SystemActionTool.classifyUrlRisk("bilibili://search?keyword=test"))
        assertEquals(RiskLevel.SAFE_WRITE, SystemActionTool.classifyUrlRisk("amapuri://route/plan"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, SystemActionTool.classifyUrlRisk("tel:10086"))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, SystemActionTool.classifyUrlRisk("alipays://platformapi/startapp"))
    }

    @Test
    fun validateUrl_blocksDangerousSchemesAndAcceptsSafeOnes() {
        assertTrue(SystemActionTool.validateUrl("https://example.com").isSuccess)
        assertTrue(SystemActionTool.validateUrl("bilibili://home").isSuccess)
        assertTrue(SystemActionTool.validateUrl("file:///etc/passwd").isFailure)
        assertTrue(SystemActionTool.validateUrl("content://com.android.contacts/data").isFailure)
        assertTrue(SystemActionTool.validateUrl("javascript:alert(1)").isFailure)
        assertTrue(SystemActionTool.validateUrl("intent://scan/#Intent;end").isFailure)
        assertTrue(SystemActionTool.validateUrl("").isFailure)
        assertTrue(SystemActionTool.validateUrl("example.com").isFailure)
    }

    @Test
    fun resolveSettingsAction_supportsEnglishChineseAndFallback() {
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, SystemActionTool.resolveSettingsAction("蓝牙"))
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, SystemActionTool.resolveSettingsAction("bluetooth"))
        assertEquals(Settings.ACTION_WIFI_SETTINGS, SystemActionTool.resolveSettingsAction("无线"))
        assertEquals(Settings.ACTION_WIFI_SETTINGS, SystemActionTool.resolveSettingsAction("wifi"))
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, SystemActionTool.resolveSettingsAction("应用详情"))
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, SystemActionTool.resolveSettingsAction("accessibility"))
        assertEquals(Settings.ACTION_SETTINGS, SystemActionTool.resolveSettingsAction("unknown_panel"))
    }
}
