package com.pocketagent.tools.system

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PrivacyScope
import com.pocketagent.core.agent.TurnPrivacyGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LowLevelToolsTest {

    @Test
    fun localShell_blocksProtectedTargetsSecretsAndDetectsSandboxBoundary() {
        val sandbox = "/tmp/pa_sandbox"
        val privDirs = setOf("/tmp/secret_docs")
        val mode3 = TurnPrivacyGrant(ExecutionMode.AUTO_DECIDE, emptySet())
        val mode4 = TurnPrivacyGrant(ExecutionMode.UNRESTRICTED, emptySet())

        assertNotNull(LocalShellTool.validateShellCommand("cat /system/build.prop", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("ls /data/data/com.pocketagent", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("cat shared_prefs/foo.xml", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("cat .env", sandbox, sandbox, privDirs, mode3))
        assertNotNull(LocalShellTool.validateShellCommand("ls /tmp/secret_docs", sandbox, sandbox, privDirs, mode3))

        assertNull(LocalShellTool.validateShellCommand("cat /system/build.prop", sandbox, sandbox, privDirs, mode4))
        assertNull(LocalShellTool.validateShellCommand("ls /data/data/com.pocketagent", sandbox, sandbox, privDirs, mode4))
        assertNull(LocalShellTool.validateShellCommand("cat shared_prefs/foo.xml", sandbox, sandbox, privDirs, mode4))
        assertNull(LocalShellTool.validateShellCommand("cat .env", sandbox, sandbox, privDirs, mode4))
        assertNull(LocalShellTool.validateShellCommand("ls /tmp/secret_docs", sandbox, sandbox, privDirs, mode4))

        assertTrue(LocalShellTool.isSandboxOnlyCommand("ls -la && echo hello > a.txt", sandbox, sandbox))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("cat ../outside.txt", sandbox, sandbox))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("ls /sdcard/Download", sandbox, sandbox))
        assertFalse(LocalShellTool.isSandboxOnlyCommand("ping -c 1 1.1.1.1", sandbox, sandbox))
    }

    @Test
    fun deviceControl_helperCalculationsAreAccurate() {
        assertEquals(0, DeviceControlTool.computeTargetVolume(5, 15, 0, null))
        assertEquals(8, DeviceControlTool.computeTargetVolume(5, 15, 50, null))
        assertEquals(15, DeviceControlTool.computeTargetVolume(5, 15, 120, null))
        assertEquals(7, DeviceControlTool.computeTargetVolume(5, 15, null, 2))
        assertEquals(0, DeviceControlTool.computeTargetVolume(1, 15, null, -5))

        assertEquals(1, DeviceControlTool.clampBrightness(0))
        assertEquals(128, DeviceControlTool.clampBrightness(50))
        assertEquals(255, DeviceControlTool.clampBrightness(100))

        assertEquals(15_000, DeviceControlTool.clampTimeoutMs(5))
        assertEquals(60_000, DeviceControlTool.clampTimeoutMs(60))
        assertEquals(1_800_000, DeviceControlTool.clampTimeoutMs(9999))
    }

    @Test
    fun appManager_buildMapUriFormatsAllProviders() {
        assertTrue(AppManagerTool.buildMapUri("天安门", "transit", "amap").startsWith("amapuri://route/plan/?dname="))
        assertTrue(AppManagerTool.buildMapUri("天安门", "transit", "amap").contains("t=1"))
        assertTrue(AppManagerTool.buildMapUri("西湖", "walking", "baidu").startsWith("baidumap://map/direction?destination="))
        assertTrue(AppManagerTool.buildMapUri("西湖", "walking", "baidu").contains("mode=walking"))
        assertTrue(AppManagerTool.buildMapUri("上海虹桥", "driving", "geo").startsWith("geo:0,0?q="))
    }
}
