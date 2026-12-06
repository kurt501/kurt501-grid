package com.kurt501.grid

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import java.io.FileInputStream

class KurtGridApp : Application() {
    @Volatile
    private var runtimeInstance: GeckoRuntime? = null

    @Volatile
    var kurtExtension: WebExtension? = null
        private set

    private val extensionListeners = mutableListOf<(WebExtension) -> Unit>()

    override fun onCreate() {
        super.onCreate()
        // CRITIQUE : GeckoView lance des sous-processus (:tab, :gpu, :media).
        // Application.onCreate() tourne dans CHAQUE sous-processus !
        // Il ne faut JAMAIS créer GeckoRuntime hors du processus principal.
        if (isMainProcess()) {
            ensureRuntime()
        }
    }

    fun isMainProcess(): Boolean {
        val current = currentProcessName()
        return current.isNotBlank() && current == packageName
    }

    private fun currentProcessName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val name = getProcessName()
            if (!name.isNullOrBlank()) return name
        }
        try {
            val pid = Process.myPid()
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName?.let {
                if (it.isNotBlank()) return it
            }
        } catch (_: Throwable) {
        }
        return try {
            FileInputStream("/proc/self/cmdline").use { fis ->
                val buf = ByteArray(256)
                val len = fis.read(buf)
                if (len > 0) String(buf, 0, len).trim { it <= ' ' || it == '\u0000' } else ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    @Synchronized
    fun ensureRuntime(): GeckoRuntime {
        val existing = runtimeInstance
        if (existing != null) return existing

        val contentBlocking = ContentBlocking.Settings.Builder()
            .antiTracking(
                ContentBlocking.AntiTracking.AD or
                    ContentBlocking.AntiTracking.ANALYTIC or
                    ContentBlocking.AntiTracking.CRYPTOMINING or
                    ContentBlocking.AntiTracking.FINGERPRINTING
            )
            .build()

        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(contentBlocking)
            .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_DARK)
            .build()
        val rt = GeckoRuntime.create(this, settings)
        runtimeInstance = rt

        rt.webExtensionController
            .ensureBuiltIn("resource://android/assets/kurt501/", "kurt501@kurt501.app")
            .accept(
                { ext ->
                    kurtExtension = ext
                    if (ext != null) {
                        synchronized(extensionListeners) {
                            extensionListeners.forEach { it(ext) }
                            extensionListeners.clear()
                        }
                    }
                },
                { _ -> }
            )
        return rt
    }

    fun withExtension(cb: (WebExtension) -> Unit) {
        val ext = kurtExtension
        if (ext != null) {
            cb(ext)
        } else {
            synchronized(extensionListeners) {
                val again = kurtExtension
                if (again != null) {
                    cb(again)
                } else {
                    extensionListeners.add(cb)
                }
            }
        }
    }
}
