package com.kurt501.grid

import android.app.Application
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

class KurtGridApp : Application() {
    lateinit var geckoRuntime: GeckoRuntime
        private set

    var kurtExtension: WebExtension? = null
        private set

    private val extensionListeners = mutableListOf<(WebExtension) -> Unit>()

    override fun onCreate() {
        super.onCreate()
        val settings = GeckoRuntimeSettings.Builder()
            .build()
        geckoRuntime = GeckoRuntime.create(this, settings)

        geckoRuntime.webExtensionController
            .ensureBuiltIn("resource://android/assets/kurt501/", "kurt501@kurt501.app")
            .accept(
                { ext ->
                    kurtExtension = ext
                    if (ext != null) {
                        extensionListeners.forEach { it(ext) }
                        extensionListeners.clear()
                    }
                },
                { _ -> }
            )
    }

    fun withExtension(cb: (WebExtension) -> Unit) {
        val ext = kurtExtension
        if (ext != null) {
            cb(ext)
        } else {
            extensionListeners.add(cb)
        }
    }
}
