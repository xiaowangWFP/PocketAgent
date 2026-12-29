package com.pocketagent.tools.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import com.pocketagent.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.io.File

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    UNAUTHORIZED,
    READY
}

data class ShizukuState(
    val enabled: Boolean = false,
    val status: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    val uid: Int? = null,
    val serviceBound: Boolean = false,
    val lastError: String? = null
)

/**
 * Manages Shizuku binder lifecycle, runtime permission, and lazy [ShizukuShellUserService] binding.
 * All Shizuku IPC calls are guarded so devices without Shizuku never crash.
 */
class ShizukuManager(
    private val context: Context
) {
    private val _state = MutableStateFlow(ShizukuState())
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val serviceLock = Any()
    private val bindMutex = Mutex()

    @Volatile
    private var boundService: IShizukuShellService? = null

    @Volatile
    private var activeConnection: ServiceConnection? = null

    @Volatile
    private var pendingDeferred: CompletableDeferred<IShizukuShellService>? = null

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .tag(USER_SERVICE_TAG)
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    init {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky { refreshStatus() }
        }
        runCatching {
            Shizuku.addBinderDeadListener {
                clearBoundService()
                refreshStatus()
            }
        }
        runCatching {
            Shizuku.addRequestPermissionResultListener { requestCode, _ ->
                if (requestCode == REQUEST_CODE) {
                    refreshStatus()
                }
            }
        }
        refreshStatus()
    }

    fun refreshStatus() {
        // Check binder BEFORE package install check so Sui users without the Shizuku manager APK work.
        val binderAlive = isBinderAliveSafe()
        val (status, uid) = if (binderAlive) {
            val granted = runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            val serverUid = runCatching { Shizuku.getUid() }.getOrNull()
            (if (granted) ShizukuStatus.READY else ShizukuStatus.UNAUTHORIZED) to serverUid
        } else {
            val installed = runCatching {
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
                true
            }.getOrDefault(false)
            (if (installed) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED) to null
        }

        val currentBound = synchronized(serviceLock) {
            boundService?.let { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) } == true
        }
        _state.value = _state.value.copy(
            status = status,
            uid = uid,
            serviceBound = currentBound
        )
    }

    fun setEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(enabled = enabled, lastError = null)
        refreshStatus()
        if (!enabled) {
            unbindService()
        }
    }

    fun requestPermission(): Boolean {
        if (!isBinderAliveSafe()) return false
        val alreadyGranted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (alreadyGranted) {
            refreshStatus()
            return true
        }
        val requested = runCatching {
            Shizuku.requestPermission(REQUEST_CODE)
            true
        }.getOrDefault(false)
        if (!requested) {
            _state.value = _state.value.copy(lastError = "发起 Shizuku 授权请求失败")
        }
        return requested
    }

    fun openShizukuApp(): Boolean {
        return runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
                ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun isActiveAndReady(): Boolean {
        val snap = _state.value
        return snap.enabled && snap.status == ShizukuStatus.READY && isBinderAliveSafe()
    }

    fun createBackend(): ShellBackend = ShizukuShellBackend(this)

    suspend fun executeShell(
        command: String,
        workingDir: File,
        timeoutSec: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        if (!isBinderAliveSafe()) {
            refreshStatus()
            return@withContext ShellExecutionResult(
                exitCode = -1,
                output = "Shizuku 服务未运行，请先启动并授权 Shizuku。"
            )
        }
        repeat(2) { attempt ->
            try {
                val svc = ensureServiceBound()
                val raw = svc.execCommand(command, workingDir.absolutePath, timeoutSec, DEFAULT_MAX_OUTPUT_CHARS)
                return@withContext ShizukuShellUserService.decodeExecWireFormat(raw)
            } catch (e: DeadObjectException) {
                clearBoundService()
                if (attempt == 1) {
                    _state.value = _state.value.copy(lastError = e.message ?: "Shizuku 远程服务已断开")
                    return@withContext ShellExecutionResult(-1, "Shizuku 远程服务已断开，请重试。")
                }
            } catch (e: RemoteException) {
                clearBoundService()
                if (attempt == 1) {
                    _state.value = _state.value.copy(lastError = e.message ?: "Shizuku IPC 调用失败")
                    return@withContext ShellExecutionResult(-1, "Shizuku IPC 调用失败：${e.message}")
                }
            } catch (t: Throwable) {
                _state.value = _state.value.copy(lastError = t.message ?: t::class.java.simpleName)
                return@withContext ShellExecutionResult(
                    exitCode = -1,
                    output = "Shizuku 执行失败：${t.message ?: t::class.java.simpleName}"
                )
            }
        }
        ShellExecutionResult(-1, "Shizuku 执行失败：未知错误")
    }

    private suspend fun ensureServiceBound(timeoutMs: Long = 6_000L): IShizukuShellService =
        bindMutex.withLock {
            synchronized(serviceLock) {
                val existing = boundService
                if (existing != null && runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) {
                    return existing
                }
            }

            val deferred = CompletableDeferred<IShizukuShellService>()
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder != null && runCatching { binder.pingBinder() }.getOrDefault(false)) {
                        val svc = IShizukuShellService.Stub.asInterface(binder)
                        synchronized(serviceLock) {
                            boundService = svc
                            if (pendingDeferred === deferred) {
                                pendingDeferred = null
                            }
                        }
                        _state.value = _state.value.copy(serviceBound = true, lastError = null)
                        deferred.complete(svc)
                    } else {
                        clearBoundService()
                        deferred.completeExceptionally(IllegalStateException("Shizuku UserService binder 不可用"))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    val waiting = synchronized(serviceLock) {
                        boundService = null
                        val w = pendingDeferred
                        pendingDeferred = null
                        w
                    }
                    _state.value = _state.value.copy(serviceBound = false)
                    waiting?.completeExceptionally(IllegalStateException("Shizuku UserService 已断开"))
                }
            }

            synchronized(serviceLock) {
                activeConnection = conn
                pendingDeferred = deferred
            }

            try {
                Shizuku.bindUserService(userServiceArgs, conn)
            } catch (t: Throwable) {
                clearBoundService()
                throw t
            }

            return try {
                withTimeout(timeoutMs) { deferred.await() }
            } catch (t: Throwable) {
                clearBoundService()
                throw t
            }
        }

    fun unbindService() {
        val conn = synchronized(serviceLock) {
            val c = activeConnection
            activeConnection = null
            boundService = null
            pendingDeferred?.cancel()
            pendingDeferred = null
            c
        }
        if (conn != null) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, conn, true) }
        }
        _state.value = _state.value.copy(serviceBound = false)
    }

    private fun clearBoundService() {
        synchronized(serviceLock) {
            boundService = null
            activeConnection = null
            pendingDeferred = null
        }
        _state.value = _state.value.copy(serviceBound = false)
    }

    private fun isBinderAliveSafe(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val REQUEST_CODE = 1001
        private const val USER_SERVICE_TAG = "pocketagent_shizuku_shell"
        private const val DEFAULT_MAX_OUTPUT_CHARS = 16_000
    }
}

class ShizukuShellBackend(
    private val manager: ShizukuManager
) : ShellBackend {
    override val name: String = "shizuku"
    override val isPrivileged: Boolean = true

    override suspend fun execute(
        command: String,
        workingDir: File,
        timeoutSec: Int
    ): ShellExecutionResult = manager.executeShell(command, workingDir, timeoutSec)
}
