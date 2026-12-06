package com.kurt501.grid

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val PR_TASKS_URL = "https://pr.social/tasks"
        const val IG_LOGIN_URL = "https://www.instagram.com/accounts/login/"
        private const val PAUSE_PREFS = "kurt501_slot_pauses"
        private const val PAUSE_24H_MS = 86_400_000L
        private const val MAX_CONCURRENT_INITIAL_LOADS = 2
        private const val INITIAL_LOAD_TIMEOUT_MS = 12_000L
    }

    private lateinit var app: KurtGridApp
    private lateinit var runtime: GeckoRuntime
    private lateinit var cfg: KurtGridConfig
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var gridRootContainer: LinearLayout
    private lateinit var gridRowsContainer: LinearLayout
    private lateinit var tvGlobalSummary: TextView
    private lateinit var btnAddSlotTop: Button
    private lateinit var btnAddSlotBottom: Button
    private lateinit var btnRemoveSlotBottom: Button
    private lateinit var btnStartAll: Button
    private lateinit var btnPauseAll: Button
    private lateinit var btnStopAll: Button
    private lateinit var btnReloadAll: Button
    private lateinit var btnGlobalSettings: Button

    private lateinit var fullscreenContainer: LinearLayout
    private lateinit var tvFsTitle: TextView
    private lateinit var btnFsPrSocial: Button
    private lateinit var btnFsInstagram: Button
    private lateinit var btnFsBack: Button
    private lateinit var btnFsReload: Button
    private lateinit var btnFsClose: Button
    private lateinit var etFsUrl: EditText
    private lateinit var btnFsGo: Button
    private lateinit var pbFsProgress: ProgressBar
    private lateinit var tvFsBanner: TextView
    private lateinit var fullscreenGeckoView: GeckoView

    private var fullscreenSlot: BrowserSlot? = null
    private var fullscreenOnInstagram: Boolean = false

    private val slots = mutableListOf<BrowserSlot>()
    private val slotRows = mutableListOf<LinearLayout>()
    private val pendingLoadQueue = ArrayDeque<BrowserSlot>()
    private val activeInitialLoadSlots = mutableSetOf<Int>()
    private val initialLoadTimeouts = mutableMapOf<Int, Runnable>()

    inner class BrowserSlot(
        val index: Int,
        val contextId: String,
        val cardView: View
    ) {
        val tvTitle: TextView = cardView.findViewById(R.id.tvSlotTitle)
        val tvStatus: TextView = cardView.findViewById(R.id.tvSlotStatus)
        val btnZoom: Button = cardView.findViewById(R.id.btnSlotZoom)
        val geckoHost: FrameLayout = cardView.findViewById(R.id.slotGeckoHost)
        val tvWebOverlay: TextView = cardView.findViewById(R.id.tvSlotWebOverlay)
        val tvStats: TextView = cardView.findViewById(R.id.tvSlotStats)
        val tvPhase: TextView = cardView.findViewById(R.id.tvSlotPhase)
        val btnPlayPause: Button = cardView.findViewById(R.id.btnSlotPlayPause)
        val btnStop: Button = cardView.findViewById(R.id.btnSlotStop)
        val pbProgress: ProgressBar = cardView.findViewById(R.id.pbSlotProgress)

        val gridGeckoView: GeckoView = GeckoView(this@MainActivity).apply {
            setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
            coverUntilFirstPaint(Color.parseColor("#090B0E"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val prSession: GeckoSession = createIsolatedSession()
        var igAutoSession: GeckoSession? = null
        var fsIgSession: GeckoSession? = null
        var igWatchdog: Runnable? = null

        var prPort: WebExtension.Port? = null
        var prCurrentUrl: String = PR_TASKS_URL
        var igCurrentUrl: String = IG_LOGIN_URL
        var prLoading: Boolean = false
        var prLoadQueued: Boolean = false
        var prLoadProgress: Int = 0
        var prLoadError: String = ""
        var prFirstPaintDone: Boolean = false
        var igLoggedIn: Boolean = false

        var accountHandle: String = ""
        var balanceText: String = ""
        var running: Boolean = false
        var paused: Boolean = false
        var phaseLabel: String = "Prêt"
        var remMs: Long = 0L
        var totMs: Long = 0L
        var pauseUntilMs: Long = loadSlotPauseUntil(contextId)
        var pauseReason: String = loadSlotPauseReason(contextId)
        var done: Int = 0
        var fail: Int = 0
        var earned: Double = 0.0
        var cycleDone: Int = 0

        init {
            geckoHost.addView(gridGeckoView, 0)
            prSession.open(runtime)
            prSession.setActive(true)
            gridGeckoView.setSession(prSession)

            bindSessionDelegates(prSession, mode = SessionMode.PR)

            if (isIn24hPause()) {
                paused = true
                running = false
                phaseLabel = pauseReason.ifBlank { "Pause 24h (IG auto-unfollow)" }
            }

            btnZoom.setOnClickListener { openFullscreen(this) }
            tvWebOverlay.setOnClickListener { openFullscreen(this) }
            btnPlayPause.setOnClickListener {
                if (isIn24hPause()) {
                    confirmClear24hPause(this)
                } else if (!running) {
                    sendCommand("start")
                } else if (paused) {
                    sendCommand("start")
                } else {
                    sendCommand("pause")
                }
            }
            btnStop.setOnClickListener { sendCommand("stop") }

            updateUi()
        }

        fun isIn24hPause(): Boolean {
            if (pauseUntilMs <= 0L) return false
            if (System.currentTimeMillis() >= pauseUntilMs) {
                clear24hPause()
                return false
            }
            return true
        }

        fun trigger24hPause(reasonText: String) {
            pauseUntilMs = System.currentTimeMillis() + PAUSE_24H_MS
            pauseReason = reasonText
            saveSlotPause(contextId, pauseUntilMs, reasonText)
            running = false
            paused = true
            phaseLabel = reasonText
            remMs = PAUSE_24H_MS
            totMs = PAUSE_24H_MS
            closeAutoIgSession()
            updateUi()
            refreshGlobalSummary()
        }

        fun clear24hPause() {
            pauseUntilMs = 0L
            pauseReason = ""
            saveSlotPause(contextId, 0L, "")
            if (paused && !running) {
                paused = false
                phaseLabel = "Prêt"
                remMs = 0L
                totMs = 0L
            }
        }

        fun createIsolatedSession(): GeckoSession {
            val s = GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .contextId(contextId)
                .allowJavascript(true)
                .useTrackingProtection(true)
                .suspendMediaWhenInactive(true)
                .build()
            return GeckoSession(s)
        }

        fun bindSessionDelegates(session: GeckoSession, mode: SessionMode) {
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(
                    s: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest
                ): GeckoResult<AllowOrDeny> {
                    val uri = request.uri
                    if (!uri.startsWith("http://") && !uri.startsWith("https://") && uri != "about:blank") {
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }

                override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                    if (uri.startsWith("https://") || uri.startsWith("http://")) {
                        s.loadUri(uri)
                    }
                    return null
                }

                override fun onLoadError(
                    s: GeckoSession,
                    uri: String?,
                    error: WebRequestError
                ): GeckoResult<String>? {
                    handler.post {
                        val msg = "Erreur réseau (code ${error.code})"
                        if (mode == SessionMode.PR) {
                            prLoading = false
                            prLoadQueued = false
                            prLoadError = msg
                            markInitialLoadFinished(this@BrowserSlot)
                            updateUi()
                        }
                        if (fullscreenSlot === this@BrowserSlot &&
                            ((mode == SessionMode.PR && !fullscreenOnInstagram) ||
                                (mode == SessionMode.IG_MANUAL && fullscreenOnInstagram))
                        ) {
                            showFsBanner("$msg · Appuyer sur ↻", "#FCA5A5")
                        }
                    }
                    return null
                }
            }

            if (mode != SessionMode.IG_AUTO) {
                session.progressDelegate = object : GeckoSession.ProgressDelegate {
                    override fun onPageStart(s: GeckoSession, url: String) {
                        handler.post {
                            if (mode == SessionMode.PR) {
                                prCurrentUrl = url
                                prLoading = true
                                prLoadError = ""
                                prLoadProgress = 10
                                updateUi()
                            } else {
                                igCurrentUrl = url
                            }
                            if (fullscreenSlot === this@BrowserSlot &&
                                ((mode == SessionMode.PR && !fullscreenOnInstagram) ||
                                    (mode == SessionMode.IG_MANUAL && fullscreenOnInstagram))
                            ) {
                                if (!etFsUrl.hasFocus()) etFsUrl.setText(url)
                                pbFsProgress.visibility = View.VISIBLE
                                pbFsProgress.progress = 15
                                hideFsBanner()
                            }
                        }
                    }

                    override fun onProgressChange(s: GeckoSession, progress: Int) {
                        handler.post {
                            if (mode == SessionMode.PR) {
                                prLoadProgress = progress
                                if (progress >= 90) prFirstPaintDone = true
                                updateUi()
                            }
                            if (fullscreenSlot === this@BrowserSlot &&
                                ((mode == SessionMode.PR && !fullscreenOnInstagram) ||
                                    (mode == SessionMode.IG_MANUAL && fullscreenOnInstagram))
                            ) {
                                pbFsProgress.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
                                pbFsProgress.progress = progress
                            }
                        }
                    }

                    override fun onPageStop(s: GeckoSession, success: Boolean) {
                        handler.post {
                            if (mode == SessionMode.PR) {
                                prLoading = false
                                prLoadQueued = false
                                prLoadProgress = if (success) 100 else 0
                                if (success) {
                                    prFirstPaintDone = true
                                    prLoadError = ""
                                } else if (prLoadError.isBlank()) {
                                    prLoadError = "Page non chargée"
                                }
                                markInitialLoadFinished(this@BrowserSlot)
                                updateUi()
                            }
                            if (fullscreenSlot === this@BrowserSlot &&
                                ((mode == SessionMode.PR && !fullscreenOnInstagram) ||
                                    (mode == SessionMode.IG_MANUAL && fullscreenOnInstagram))
                            ) {
                                pbFsProgress.visibility = View.GONE
                                if (!success) {
                                    showFsBanner("Chargement interrompu · Appuyer sur ↻", "#FCA5A5")
                                }
                            }
                        }
                    }
                }
            }

            app.withExtension { ext ->
                session.webExtensionController.setMessageDelegate(
                    ext,
                    object : WebExtension.MessageDelegate {
                        override fun onConnect(port: WebExtension.Port) {
                            if (mode == SessionMode.PR) {
                                prPort = port
                                sendSyncState(port)
                            }
                            port.setDelegate(object : WebExtension.PortDelegate {
                                override fun onPortMessage(message: Any, p: WebExtension.Port) {
                                    handleExtensionMessage(message)
                                }

                                override fun onDisconnect(p: WebExtension.Port) {
                                    if (mode == SessionMode.PR && prPort === p) {
                                        prPort = null
                                    }
                                }
                            })
                        }

                        override fun onMessage(
                            nativeApp: String,
                            message: Any,
                            sender: WebExtension.MessageSender
                        ): GeckoResult<Any>? {
                            handleExtensionMessage(message)
                            return GeckoResult.fromValue(true)
                        }
                    },
                    "kurt501"
                )
            }
        }

        private fun buildConfigJson(): JSONObject {
            return JSONObject().apply {
                put("batchLimit", cfg.batchLimit)
                put("cycleEvery", cfg.cycleEvery)
                put("cycleBreakMinutes", cfg.cycleBreakMinutes)
                put("openDelayMs", cfg.openDelayMs)
                put("startDelayMs", cfg.startDelayMs)
                put("linkDelayMs", cfg.linkDelayMs)
                put("followDelayMs", cfg.followDelayMs)
                put("verifyDelayMs", cfg.verifyDelayMs)
                put("cooldownDelayMs", cfg.cooldownDelayMs)
            }
        }

        private fun sendSyncState(targetPort: WebExtension.Port?) {
            val p = targetPort ?: return
            try {
                p.postMessage(JSONObject().apply {
                    put("type", "SYNC_STATE")
                    put("running", running)
                    put("paused", paused)
                    put("done", done)
                    put("fail", fail)
                    put("earned", earned)
                    put("cycleDone", cycleDone)
                    put("config", buildConfigJson())
                })
            } catch (_: Throwable) {
            }
        }

        fun sendCommand(cmd: String) {
            if (cmd == "start" && isIn24hPause()) {
                updateUi()
                refreshGlobalSummary()
                return
            }
            when (cmd) {
                "start" -> {
                    running = true
                    paused = false
                    if (phaseLabel == "Prêt" || phaseLabel == "Arrêté") phaseLabel = "Démarrage..."
                }
                "pause" -> {
                    if (running) paused = true
                }
                "stop" -> {
                    running = false
                    paused = false
                    phaseLabel = "Arrêté"
                    remMs = 0L
                    totMs = 0L
                    closeAutoIgSession()
                }
            }
            updateUi()
            refreshGlobalSummary()

            val p = prPort
            if (p != null) {
                try {
                    p.postMessage(JSONObject().apply {
                        put("type", "CMD")
                        put("command", cmd)
                        put("config", buildConfigJson())
                    })
                } catch (_: Throwable) {
                }
            } else if (cmd == "start") {
                loadNowPriority()
            }
        }

        fun pushConfigOnly() {
            val p = prPort ?: return
            try {
                p.postMessage(JSONObject().apply {
                    put("type", "CMD")
                    put("command", "sync_config")
                    put("config", buildConfigJson())
                })
            } catch (_: Throwable) {
            }
        }

        private fun handleExtensionMessage(message: Any) {
            val obj = message as? JSONObject ?: return
            val type = obj.optString("type", "")
            handler.post {
                when (type) {
                    "PR_STATE" -> {
                        prFirstPaintDone = true
                        prLoading = false
                        prLoadQueued = false
                        prLoadError = ""
                        markInitialLoadFinished(this)
                        val u = obj.optString("url", "")
                        if (u.isNotBlank()) {
                            prCurrentUrl = u
                            if (fullscreenSlot === this && !fullscreenOnInstagram && !etFsUrl.hasFocus()) {
                                etFsUrl.setText(u)
                            }
                        }
                        val h = obj.optString("accountHandle", "")
                        if (h.isNotBlank()) accountHandle = h
                        val bal = obj.optString("balanceText", "")
                        if (bal.isNotBlank()) balanceText = bal
                        if (isIn24hPause()) {
                            running = false
                            paused = true
                            phaseLabel = pauseReason.ifBlank { "Pause 24h (IG auto-unfollow)" }
                        } else {
                            running = obj.optBoolean("running", running)
                            paused = obj.optBoolean("paused", paused)
                            phaseLabel = obj.optString("phaseLabel", phaseLabel)
                            remMs = obj.optLong("remMs", 0L)
                            totMs = obj.optLong("totMs", 0L)
                        }
                        done = obj.optInt("done", done)
                        fail = obj.optInt("fail", fail)
                        earned = obj.optDouble("earned", earned)
                        cycleDone = obj.optInt("cycleDone", cycleDone)
                        updateUi()
                        refreshGlobalSummary()
                    }
                    "IG_MANUAL_STATUS" -> {
                        val u = obj.optString("url", "")
                        if (u.isNotBlank()) {
                            igCurrentUrl = u
                            if (fullscreenSlot === this && fullscreenOnInstagram && !etFsUrl.hasFocus()) {
                                etFsUrl.setText(u)
                            }
                        }
                        val logged = obj.optBoolean("loggedIn", false)
                        igLoggedIn = logged
                        if (fullscreenSlot === this && fullscreenOnInstagram && logged) {
                            showFsBanner("Instagram connecté ✓ Tu peux revenir sur PR.Social ou la Grille", "#34D399")
                        }
                    }
                    "OPEN_IG_FOLLOW" -> {
                        val targetUrl = obj.optString("url", "")
                        if (targetUrl.isNotBlank()) {
                            runIsolatedIgFollow(targetUrl)
                        } else {
                            notifyPrIgDone(false, "bad_url")
                        }
                    }
                    "IG_FOLLOW_RESULT" -> {
                        val ok = obj.optBoolean("ok", false)
                        val reason = obj.optString("reason", "")
                        closeAutoIgSession()
                        notifyPrIgDone(ok, reason)
                        if (!ok && (reason == "auto_unfollowed" || reason == "rate_limit")) {
                            val msg = if (reason == "auto_unfollowed") {
                                "Désabonnement auto IG · Pause 24h"
                            } else {
                                "Limite IG · Pause 24h"
                            }
                            trigger24hPause(msg)
                            Toast.makeText(
                                this@MainActivity,
                                "#$index : $msg (les autres comptes continuent)",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }

        private fun runIsolatedIgFollow(url: String) {
            closeAutoIgSession()
            val s = createIsolatedSession()
            igAutoSession = s
            s.open(runtime)
            s.setActive(true)
            bindSessionDelegates(s, mode = SessionMode.IG_AUTO)
            s.loadUri(url)

            val wd = Runnable {
                if (igAutoSession === s) {
                    closeAutoIgSession()
                    notifyPrIgDone(false, "timeout")
                }
            }
            igWatchdog = wd
            handler.postDelayed(wd, 25000L)
        }

        private fun closeAutoIgSession() {
            igWatchdog?.let { handler.removeCallbacks(it) }
            igWatchdog = null
            val s = igAutoSession ?: return
            igAutoSession = null
            try {
                s.setActive(false)
                s.close()
            } catch (_: Throwable) {
            }
        }

        fun loadInitial(priorityFront: Boolean = false) {
            enqueueInitialLoad(this, priorityFront)
        }

        fun loadNowPriority() {
            pendingLoadQueue.remove(this)
            prLoadQueued = false
            prLoading = true
            prLoadError = ""
            updateUi()
            if (!isFinishing && !isDestroyed) {
                prSession.loadUri(PR_TASKS_URL)
            }
        }

        private fun notifyPrIgDone(ok: Boolean, reason: String) {
            val p = prPort ?: return
            try {
                p.postMessage(JSONObject().apply {
                    put("type", "IG_FOLLOW_DONE")
                    put("ok", ok)
                    put("reason", reason)
                })
            } catch (_: Throwable) {
            }
        }

        fun updateUi() {
            val label = if (accountHandle.isNotBlank()) "#$index · $accountHandle" else "#$index · Compte $index"
            tvTitle.text = label
            if (fullscreenSlot === this) {
                tvFsTitle.text = label
            }

            if (prLoadError.isNotBlank()) {
                tvWebOverlay.visibility = View.VISIBLE
                tvWebOverlay.text = "$prLoadError\nAppuyer sur ⛶ Ouvrir ou ↻"
                tvWebOverlay.setTextColor(Color.parseColor("#FCA5A5"))
            } else if (!prFirstPaintDone) {
                tvWebOverlay.visibility = View.VISIBLE
                val pctStr = if (prLoadProgress > 0) " ($prLoadProgress%)" else ""
                tvWebOverlay.text = if (prLoadQueued) {
                    "En file d'attente...\nAppuyer sur ⛶ Ouvrir pour charger"
                } else {
                    "Chargement PR.Social$pctStr\nAppuyer sur ⛶ Ouvrir pour connecter"
                }
                tvWebOverlay.setTextColor(Color.parseColor("#D4D4D8"))
            } else {
                tvWebOverlay.visibility = View.GONE
            }

            val inPause24h = isIn24hPause()
            when {
                inPause24h -> {
                    tvStatus.text = "24H"
                    tvStatus.setTextColor(Color.parseColor("#F87171"))
                    btnPlayPause.setBackgroundResource(R.drawable.bg_btn_dark)
                    btnPlayPause.text = "🔒"
                    btnPlayPause.setTextColor(Color.parseColor("#FCA5A5"))
                }
                running && paused -> {
                    tvStatus.text = "PAUSE"
                    tvStatus.setTextColor(Color.parseColor("#FBBF24"))
                    btnPlayPause.setBackgroundResource(R.drawable.bg_btn_green)
                    btnPlayPause.text = "▶"
                    btnPlayPause.setTextColor(Color.parseColor("#052E16"))
                }
                running -> {
                    tvStatus.text = "ACTIF"
                    tvStatus.setTextColor(Color.parseColor("#34D399"))
                    btnPlayPause.setBackgroundResource(R.drawable.bg_btn_gold)
                    btnPlayPause.text = "⏸"
                    btnPlayPause.setTextColor(Color.parseColor("#09090B"))
                }
                else -> {
                    tvStatus.text = "OFF"
                    tvStatus.setTextColor(Color.parseColor("#A1A1AA"))
                    btnPlayPause.setBackgroundResource(R.drawable.bg_btn_green)
                    btnPlayPause.text = "▶"
                    btnPlayPause.setTextColor(Color.parseColor("#052E16"))
                }
            }

            val balPart = if (balanceText.isNotBlank()) " · $balanceText" else ""
            tvStats.text = String.format(
                Locale.US,
                "OK %d · ERR %d · +\$%.3f%s",
                done,
                fail,
                earned,
                balPart
            )

            val displayRemMs = if (inPause24h) {
                (pauseUntilMs - System.currentTimeMillis()).coerceAtLeast(0L)
            } else {
                remMs
            }
            val displayTotMs = if (inPause24h) PAUSE_24H_MS else totMs

            val timePart = if (displayRemMs > 0L) {
                if (displayRemMs >= 3_600_000L) {
                    val totalMin = (displayRemMs / 60_000L).toInt()
                    String.format(Locale.US, " (%dh%02d)", totalMin / 60, totalMin % 60)
                } else if (displayRemMs >= 60_000L) {
                    val s = (displayRemMs / 1000L).toInt()
                    String.format(Locale.US, " (%dm%02d)", s / 60, s % 60)
                } else {
                    String.format(Locale.US, " (%.0fs)", displayRemMs / 1000.0)
                }
            } else {
                ""
            }
            val shownLabel = if (inPause24h) pauseReason.ifBlank { "Pause 24h IG" } else phaseLabel
            tvPhase.text = "$shownLabel$timePart"

            val pct = when {
                prLoading && prLoadProgress in 1..99 -> prLoadProgress
                displayTotMs > 0L -> (((displayTotMs - displayRemMs).toDouble() / displayTotMs.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                else -> 0
            }
            pbProgress.progress = pct
        }

        fun destroy() {
            closeAutoIgSession()
            fsIgSession?.let {
                try {
                    it.setActive(false)
                    it.close()
                } catch (_: Throwable) {
                }
            }
            fsIgSession = null
            try {
                if (gridGeckoView.session != null) gridGeckoView.releaseSession()
                prSession.setActive(false)
                prSession.close()
            } catch (_: Throwable) {
            }
        }
    }

    enum class SessionMode { PR, IG_MANUAL, IG_AUTO }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        app = application as KurtGridApp
        runtime = app.ensureRuntime()
        cfg = KurtGridConfig.load(this)

        gridRootContainer = findViewById(R.id.gridRootContainer)
        gridRowsContainer = findViewById(R.id.gridRowsContainer)
        tvGlobalSummary = findViewById(R.id.tvGlobalSummary)
        btnAddSlotTop = findViewById(R.id.btnAddSlotTop)
        btnAddSlotBottom = findViewById(R.id.btnAddSlotBottom)
        btnRemoveSlotBottom = findViewById(R.id.btnRemoveSlotBottom)
        btnStartAll = findViewById(R.id.btnStartAll)
        btnPauseAll = findViewById(R.id.btnPauseAll)
        btnStopAll = findViewById(R.id.btnStopAll)
        btnReloadAll = findViewById(R.id.btnReloadAll)
        btnGlobalSettings = findViewById(R.id.btnGlobalSettings)

        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        tvFsTitle = findViewById(R.id.tvFsTitle)
        btnFsPrSocial = findViewById(R.id.btnFsPrSocial)
        btnFsInstagram = findViewById(R.id.btnFsInstagram)
        btnFsBack = findViewById(R.id.btnFsBack)
        btnFsReload = findViewById(R.id.btnFsReload)
        btnFsClose = findViewById(R.id.btnFsClose)
        etFsUrl = findViewById(R.id.etFsUrl)
        btnFsGo = findViewById(R.id.btnFsGo)
        pbFsProgress = findViewById(R.id.pbFsProgress)
        tvFsBanner = findViewById(R.id.tvFsBanner)
        fullscreenGeckoView = findViewById(R.id.fullscreenGeckoView)

        btnAddSlotTop.setOnClickListener { addOneSlot() }
        btnAddSlotBottom.setOnClickListener { addOneSlot() }
        btnRemoveSlotBottom.setOnClickListener { removeLastSlot() }

        btnStartAll.setOnClickListener { startAllStaggered() }
        btnPauseAll.setOnClickListener { slots.forEach { it.sendCommand("pause") } }
        btnStopAll.setOnClickListener { slots.forEach { it.sendCommand("stop") } }
        btnReloadAll.setOnClickListener {
            pendingLoadQueue.clear()
            activeInitialLoadSlots.clear()
            initialLoadTimeouts.values.forEach { handler.removeCallbacks(it) }
            initialLoadTimeouts.clear()
            slots.forEach { s -> s.loadInitial(false) }
        }
        btnGlobalSettings.setOnClickListener { showSettingsDialog() }

        btnFsClose.setOnClickListener { closeFullscreen() }
        btnFsPrSocial.setOnClickListener { switchFullscreenTab(false) }
        btnFsInstagram.setOnClickListener { switchFullscreenTab(true) }
        btnFsBack.setOnClickListener {
            val s = fullscreenSlot ?: return@setOnClickListener
            val target = if (fullscreenOnInstagram) s.fsIgSession else s.prSession
            target?.goBack()
        }
        btnFsReload.setOnClickListener {
            val s = fullscreenSlot ?: return@setOnClickListener
            val target = if (fullscreenOnInstagram) s.fsIgSession else s.prSession
            target?.reload()
        }
        btnFsGo.setOnClickListener { navigateFullscreenUrl() }
        etFsUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigateFullscreenUrl()
                true
            } else {
                false
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreenSlot != null) {
                    closeFullscreen()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        rebuildGrid()
        startPauseTicker()
    }

    private val pauseTicker = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed) {
                slots.forEach { slot ->
                    if (slot.pauseUntilMs > 0L) {
                        slot.isIn24hPause()
                        slot.updateUi()
                    }
                }
                handler.postDelayed(this, 10_000L)
            }
        }
    }

    private fun startPauseTicker() {
        handler.removeCallbacks(pauseTicker)
        handler.postDelayed(pauseTicker, 10_000L)
    }

    private fun loadSlotPauseUntil(contextId: String): Long {
        return getSharedPreferences(PAUSE_PREFS, MODE_PRIVATE)
            .getLong("until_$contextId", 0L)
    }

    private fun loadSlotPauseReason(contextId: String): String {
        return getSharedPreferences(PAUSE_PREFS, MODE_PRIVATE)
            .getString("reason_$contextId", "") ?: ""
    }

    private fun saveSlotPause(contextId: String, untilMs: Long, reason: String) {
        getSharedPreferences(PAUSE_PREFS, MODE_PRIVATE).edit()
            .putLong("until_$contextId", untilMs)
            .putString("reason_$contextId", reason)
            .apply()
    }

    private fun confirmClear24hPause(slot: BrowserSlot) {
        val remMin = ((slot.pauseUntilMs - System.currentTimeMillis()).coerceAtLeast(0L) / 60_000L).toInt()
        val h = remMin / 60
        val m = remMin % 60
        AlertDialog.Builder(this)
            .setTitle("Compte #${slot.index} en pause 24h")
            .setMessage(
                "Instagram a détecté un blocage ou désabonnement automatique sur ce compte.\n\nTemps restant : ${h}h${String.format(Locale.US, "%02d", m)}m.\nLes autres comptes continuent normalement."
            )
            .setPositiveButton("Garder la pause 24h", null)
            .setNegativeButton("Débloquer et lancer") { _, _ ->
                slot.clear24hPause()
                slot.sendCommand("start")
            }
            .show()
    }

    private fun navigateFullscreenUrl() {
        val slot = fullscreenSlot ?: return
        var raw = etFsUrl.text.toString().trim()
        if (raw.isBlank()) return
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) {
            raw = "https://$raw"
        }
        etFsUrl.clearFocus()
        val target = if (fullscreenOnInstagram) slot.fsIgSession else slot.prSession
        target?.loadUri(raw)
    }

    private fun showFsBanner(msg: String, colorHex: String) {
        tvFsBanner.text = msg
        tvFsBanner.setTextColor(Color.parseColor(colorHex))
        tvFsBanner.visibility = View.VISIBLE
    }

    private fun hideFsBanner() {
        tvFsBanner.visibility = View.GONE
    }

    private fun enqueueInitialLoad(slot: BrowserSlot, priorityFront: Boolean) {
        if (priorityFront) {
            slot.loadNowPriority()
            return
        }
        if (!pendingLoadQueue.contains(slot) && !activeInitialLoadSlots.contains(slot.index)) {
            slot.prLoadQueued = true
            slot.prLoading = false
            slot.prLoadError = ""
            slot.updateUi()
            pendingLoadQueue.addLast(slot)
        }
        pumpLoadQueue()
    }

    private fun pumpLoadQueue() {
        if (isFinishing || isDestroyed) return
        while (activeInitialLoadSlots.size < MAX_CONCURRENT_INITIAL_LOADS && pendingLoadQueue.isNotEmpty()) {
            val next = pendingLoadQueue.removeFirst()
            if (!slots.contains(next)) continue
            activeInitialLoadSlots.add(next.index)
            next.prLoadQueued = false
            next.prLoading = true
            next.prLoadError = ""
            next.updateUi()
            next.prSession.loadUri(PR_TASKS_URL)

            val timeoutRun = Runnable {
                markInitialLoadFinished(next)
            }
            initialLoadTimeouts[next.index] = timeoutRun
            handler.postDelayed(timeoutRun, INITIAL_LOAD_TIMEOUT_MS)
        }
    }

    private fun markInitialLoadFinished(slot: BrowserSlot) {
        initialLoadTimeouts.remove(slot.index)?.let { handler.removeCallbacks(it) }
        if (activeInitialLoadSlots.remove(slot.index)) {
            pumpLoadQueue()
        }
    }

    private fun rebuildGrid() {
        closeFullscreen()
        pendingLoadQueue.clear()
        activeInitialLoadSlots.clear()
        initialLoadTimeouts.values.forEach { handler.removeCallbacks(it) }
        initialLoadTimeouts.clear()
        slots.forEach { it.destroy() }
        slots.clear()
        slotRows.clear()
        gridRowsContainer.removeAllViews()

        val count = cfg.slotCount.coerceIn(KurtGridConfig.MIN_SLOTS, KurtGridConfig.MAX_SLOTS)
        for (idx in 1..count) {
            appendSlotView(idx, priorityFront = idx <= MAX_CONCURRENT_INITIAL_LOADS)
        }
        refreshGlobalSummary()
    }

    private fun appendSlotView(slotIndex: Int, priorityFront: Boolean = false): BrowserSlot {
        val inflater = LayoutInflater.from(this)
        val marginPx = (3 * resources.displayMetrics.density).toInt()

        val lastRow = slotRows.lastOrNull()
        val targetRow: LinearLayout
        if (lastRow != null && slotIndex % 2 == 0) {
            // Remplacer le spacer de droite par la nouvelle carte
            if (lastRow.childCount >= 2) {
                lastRow.removeViewAt(1)
            }
            targetRow = lastRow
        } else {
            targetRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 2f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            slotRows.add(targetRow)
            gridRowsContainer.addView(targetRow)
        }

        val card = inflater.inflate(R.layout.item_slot_card, targetRow, false)
        val lp = LinearLayout.LayoutParams(0, card.layoutParams.height, 1f).apply {
            setMargins(marginPx, marginPx, marginPx, marginPx)
        }
        card.layoutParams = lp
        targetRow.addView(card)

        if (targetRow.childCount == 1) {
            val spacer = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }
            }
            targetRow.addView(spacer)
        }

        val slot = BrowserSlot(slotIndex, "kurt501_slot_$slotIndex", card)
        slots.add(slot)
        slot.loadInitial(priorityFront)
        return slot
    }

    private fun addOneSlot() {
        if (slots.size >= KurtGridConfig.MAX_SLOTS) {
            Toast.makeText(this, "Maximum ${KurtGridConfig.MAX_SLOTS} comptes atteint.", Toast.LENGTH_SHORT).show()
            return
        }
        val nextIdx = slots.size + 1
        cfg = cfg.copy(slotCount = nextIdx)
        KurtGridConfig.save(this, cfg)
        appendSlotView(nextIdx, priorityFront = true)
        refreshGlobalSummary()
        Toast.makeText(this, "Compte #$nextIdx ajouté ! Appuyer sur ⛶ Ouvrir pour le connecter.", Toast.LENGTH_SHORT).show()
    }

    private fun removeLastSlot() {
        if (slots.size <= KurtGridConfig.MIN_SLOTS) {
            Toast.makeText(this, "Minimum ${KurtGridConfig.MIN_SLOTS} comptes requis.", Toast.LENGTH_SHORT).show()
            return
        }
        val last = slots.removeAt(slots.lastIndex)
        if (fullscreenSlot === last) closeFullscreen()
        last.destroy()

        val lastRow = slotRows.lastOrNull()
        if (lastRow != null) {
            if (slots.size % 2 == 0) {
                // On vient de retirer la carte de gauche -> supprimer la ligne entière
                gridRowsContainer.removeView(lastRow)
                slotRows.removeAt(slotRows.lastIndex)
            } else {
                // On vient de retirer la carte de droite -> remettre un spacer
                if (lastRow.childCount >= 2) {
                    lastRow.removeViewAt(1)
                }
                val marginPx = (3 * resources.displayMetrics.density).toInt()
                val spacer = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                        setMargins(marginPx, marginPx, marginPx, marginPx)
                    }
                }
                lastRow.addView(spacer)
            }
        }

        cfg = cfg.copy(slotCount = slots.size)
        KurtGridConfig.save(this, cfg)
        refreshGlobalSummary()
    }

    private fun startAllStaggered() {
        var idxDelay = 0
        slots.forEach { slot ->
            if (slot.isIn24hPause()) {
                slot.updateUi()
                return@forEach
            }
            val delay = idxDelay * cfg.staggerStartMs.toLong()
            idxDelay += 1
            handler.postDelayed({
                if (!isFinishing && !isDestroyed && !slot.isIn24hPause()) {
                    slot.sendCommand("start")
                }
            }, delay)
        }
    }

    private fun refreshGlobalSummary() {
        val active = slots.count { it.running && !it.paused }
        val totalOk = slots.sumOf { it.done }
        val totalEarned = slots.sumOf { it.earned }
        tvGlobalSummary.text = String.format(
            Locale.US,
            "%d/%d actifs · OK %d · +\$%.3f",
            active,
            slots.size,
            totalOk,
            totalEarned
        )

        btnAddSlotBottom.text = if (slots.size < KurtGridConfig.MAX_SLOTS) {
            "+ Ajouter un compte (#${slots.size + 1})"
        } else {
            "Max (${KurtGridConfig.MAX_SLOTS} comptes)"
        }
        btnAddSlotBottom.isEnabled = slots.size < KurtGridConfig.MAX_SLOTS
        btnRemoveSlotBottom.isEnabled = slots.size > KurtGridConfig.MIN_SLOTS

        if (active > 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun openFullscreen(slot: BrowserSlot) {
        if (fullscreenSlot != null && fullscreenSlot !== slot) closeFullscreen()
        fullscreenSlot = slot
        fullscreenOnInstagram = false

        // Donner 100% de priorité réseau/CPU au slot ouvert en plein écran (sans couper les bots actifs)
        slots.forEach { other ->
            if (other !== slot && !other.running) {
                try { other.prSession.setActive(false) } catch (_: Throwable) {}
            }
        }
        try { slot.prSession.setActive(true) } catch (_: Throwable) {}

        gridRootContainer.visibility = View.GONE
        fullscreenContainer.visibility = View.VISIBLE

        if (slot.gridGeckoView.session != null) {
            slot.gridGeckoView.releaseSession()
        }
        if (fullscreenGeckoView.session != null) {
            fullscreenGeckoView.releaseSession()
        }
        fullscreenGeckoView.setSession(slot.prSession)

        if (slot.prLoadQueued || (!slot.prFirstPaintDone && !slot.prLoading)) {
            slot.loadNowPriority()
        }

        tvFsTitle.text = if (slot.accountHandle.isNotBlank()) "#${slot.index} · ${slot.accountHandle}" else "#${slot.index} · Connexion"
        etFsUrl.setText(slot.prCurrentUrl.ifBlank { PR_TASKS_URL })
        pbFsProgress.visibility = if (slot.prLoading) View.VISIBLE else View.GONE
        pbFsProgress.progress = slot.prLoadProgress
        if (slot.prLoadError.isNotBlank()) {
            showFsBanner(slot.prLoadError, "#FCA5A5")
        } else {
            hideFsBanner()
        }
        updateFsTabButtons()
    }

    private fun switchFullscreenTab(toInstagram: Boolean) {
        val slot = fullscreenSlot ?: return
        if (fullscreenOnInstagram == toInstagram) {
            // Re-cliquer sur l'onglet actif recharge la page d'accueil correspondante
            if (toInstagram) {
                slot.fsIgSession?.loadUri(IG_LOGIN_URL)
            } else {
                slot.prSession.loadUri(PR_TASKS_URL)
            }
            return
        }
        fullscreenOnInstagram = toInstagram

        if (fullscreenGeckoView.session != null) {
            fullscreenGeckoView.releaseSession()
        }
        if (toInstagram) {
            var igS = slot.fsIgSession
            if (igS == null) {
                igS = slot.createIsolatedSession().apply {
                    open(runtime)
                    setActive(true)
                    slot.bindSessionDelegates(this, mode = SessionMode.IG_MANUAL)
                    loadUri(IG_LOGIN_URL)
                }
                slot.fsIgSession = igS
            }
            fullscreenGeckoView.setSession(igS)
            etFsUrl.setText(slot.igCurrentUrl.ifBlank { IG_LOGIN_URL })
            if (slot.igLoggedIn) {
                showFsBanner("Instagram connecté ✓", "#34D399")
            } else {
                showFsBanner("Connecte le compte Instagram associé à #${slot.index}", "#FBBF24")
            }
        } else {
            fullscreenGeckoView.setSession(slot.prSession)
            etFsUrl.setText(slot.prCurrentUrl.ifBlank { PR_TASKS_URL })
            hideFsBanner()
        }
        updateFsTabButtons()
    }

    private fun updateFsTabButtons() {
        if (fullscreenOnInstagram) {
            btnFsInstagram.setBackgroundResource(R.drawable.bg_btn_gold)
            btnFsInstagram.setTextColor(Color.parseColor("#09090B"))
            btnFsPrSocial.setBackgroundResource(R.drawable.bg_btn_dark)
            btnFsPrSocial.setTextColor(Color.parseColor("#E4E4E7"))
        } else {
            btnFsPrSocial.setBackgroundResource(R.drawable.bg_btn_gold)
            btnFsPrSocial.setTextColor(Color.parseColor("#09090B"))
            btnFsInstagram.setBackgroundResource(R.drawable.bg_btn_dark)
            btnFsInstagram.setTextColor(Color.parseColor("#E4E4E7"))
        }
    }

    private fun closeFullscreen() {
        val slot = fullscreenSlot ?: return
        fullscreenSlot = null
        fullscreenOnInstagram = false

        if (fullscreenGeckoView.session != null) {
            fullscreenGeckoView.releaseSession()
        }

        slot.fsIgSession?.let {
            try {
                it.setActive(false)
                it.close()
            } catch (_: Throwable) {
            }
        }
        slot.fsIgSession = null

        slot.gridGeckoView.setSession(slot.prSession)
        fullscreenContainer.visibility = View.GONE
        gridRootContainer.visibility = View.VISIBLE
        slots.forEach { s ->
            try { s.prSession.setActive(true) } catch (_: Throwable) {}
        }
        slot.updateUi()
    }

    private fun showSettingsDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 24, 44, 8)
        }

        fun addField(label: String, initial: String): EditText {
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setPadding(0, 10, 0, 4)
            }
            val et = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(initial)
            }
            wrap.addView(tv)
            wrap.addView(et)
            return et
        }

        val etSlots = addField("Nombre de comptes dans la grille (2 à 20)", cfg.slotCount.toString())
        val etBatch = addField("Limite par session et par compte (0 = illimité)", cfg.batchLimit.toString())
        val etCycleEvery = addField("Pause anti-ban toutes les X tâches", cfg.cycleEvery.toString())
        val etCycleMin = addField("Durée pause anti-ban (minutes)", cfg.cycleBreakMinutes.toString())
        val etStagger = addField("Décalage entre comptes au lancement (ms)", cfg.staggerStartMs.toString())

        AlertDialog.Builder(this)
            .setTitle("Réglages KURT501 Grid")
            .setView(wrap)
            .setPositiveButton("Enregistrer") { _, _ ->
                val targetCount = (etSlots.text.toString().toIntOrNull() ?: cfg.slotCount)
                    .coerceIn(KurtGridConfig.MIN_SLOTS, KurtGridConfig.MAX_SLOTS)
                cfg = cfg.copy(
                    slotCount = targetCount,
                    batchLimit = (etBatch.text.toString().toIntOrNull() ?: cfg.batchLimit).coerceIn(0, 5000),
                    cycleEvery = (etCycleEvery.text.toString().toIntOrNull() ?: cfg.cycleEvery).coerceIn(1, 200),
                    cycleBreakMinutes = (etCycleMin.text.toString().toIntOrNull() ?: cfg.cycleBreakMinutes).coerceIn(1, 120),
                    staggerStartMs = (etStagger.text.toString().toIntOrNull() ?: cfg.staggerStartMs).coerceIn(300, 5000)
                )
                KurtGridConfig.save(this, cfg)

                while (slots.size < targetCount) {
                    appendSlotView(slots.size + 1, priorityFront = false)
                }
                while (slots.size > targetCount) {
                    removeLastSlot()
                }
                slots.forEach { it.pushConfigOnly() }
                refreshGlobalSummary()
            }
            .setNeutralButton("Vider un slot") { _, _ ->
                showClearSlotDialog()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun showClearSlotDialog() {
        val labels = slots.map {
            if (it.accountHandle.isNotBlank()) "Slot #${it.index} (${it.accountHandle})" else "Slot #${it.index}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Déconnecter les cookies d'un slot")
            .setItems(labels) { _, idx ->
                val slot = slots.getOrNull(idx) ?: return@setItems
                slot.sendCommand("stop")
                slot.clear24hPause()
                runtime.storageController.clearDataForSessionContext(slot.contextId)
                slot.accountHandle = ""
                slot.balanceText = ""
                slot.prFirstPaintDone = false
                slot.updateUi()
                slot.loadInitial(priorityFront = true)
            }
            .setNegativeButton("Retour", null)
            .show()
    }

    override fun onDestroy() {
        handler.removeCallbacks(pauseTicker)
        slots.forEach { it.destroy() }
        slots.clear()
        super.onDestroy()
    }
}
