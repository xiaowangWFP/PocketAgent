package com.pocketagent

import android.app.Application
import android.content.ComponentCallbacks2
import com.pocketagent.data.worker.ScreenshotIndexWorker
import com.pocketagent.data.worker.TrashCleanupWorker
import com.pocketagent.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PocketAgentApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            container.modelRouter.seedDefaultsIfEmpty()
            runCatching { TrashCleanupWorker.scheduleDaily(this@PocketAgentApp) }
            runCatching { container.scheduledTaskManager.rescheduleAllEnabled() }
            runCatching {
                if (container.settingsPrefs.snapshot().backgroundOcrIndexEnabled) {
                    ScreenshotIndexWorker.schedulePeriodic(this@PocketAgentApp)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized &&
            (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        ) {
            container.localModelRuntimeManager.release("onTrimMemory:$level")
            container.miniBrowserEngine.onTrimMemory()
            container.mediaImageLoader.evictMemoryCache()
            container.videoMetadataLoader.evictMemoryCache()
        }
    }
}
