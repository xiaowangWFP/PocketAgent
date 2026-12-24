package com.pocketagent.tools.file

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PathSecurityValidatorTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun validatesNormalPathsAndBlocksTraversalAndProtectedDirs() {
        val root = temp.newFolder("sdcard_root")
        val download = File(root, "Download").apply { mkdirs() }
        val validator = PathSecurityValidator(allowedRootPath = root.absolutePath)

        // Valid write path inside root
        assertTrue(validator.validateWritePath(File(download, "invoice.pdf").absolutePath).isSuccess)
        // Valid shortcut expansion
        assertTrue(validator.validateReadPath("Download").isSuccess)

        // Hard OS blacklist
        assertTrue(validator.validateWritePath("/system/build.prop").isFailure)
        assertTrue(validator.validateReadPath("/data/data/com.android.settings").isFailure)

        // Android/data and Android/obb inside allowed root
        assertTrue(validator.validateReadPath("${root.absolutePath}/Android/data/com.tencent.mm").isFailure)
        assertTrue(validator.validateWritePath("${root.absolutePath}/Android/obb/test.obb").isFailure)

        // Path traversal escape attempt
        assertTrue(
            validator.validateWritePath("${root.absolutePath}/Download/../Android/data/evil.txt").isFailure
        )
        assertTrue(
            validator.validateReadPath("${root.absolutePath}/Download/../../etc/passwd").isFailure
        )

        // Hidden system directory write block
        assertTrue(validator.validateWritePath("${root.absolutePath}/.secret/file.txt").isFailure)
    }
}
