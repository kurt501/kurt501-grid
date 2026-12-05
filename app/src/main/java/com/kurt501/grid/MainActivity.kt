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
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var app: KurtGridApp
    private lateinit var cfg: KurtGridConfig
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var gridRootContainer: LinearLayout
    private lateinit var gridRowsContainer: LinearLayout
    private lateinit var tvGlobalSummary: TextView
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
    private lateinit var fullscreenGeckoHost: FrameLayout
    private var fullscreenGeckoView: GeckoView? = null

    private var fullscreenSlot: BrowserSlot? = null
    private var fullscreenOnInstagram: Boolean = false

    private val slots = mutableListOf<BrowserSlot>()

    inner class BrowserSlot(
        val index: Int,
        val contextId: String,
        val cardView: View
    ) {
        val tvTitle: TextView = cardView.findViewById(R.id.tvSlotTitle)
        val tvStatus: TextView = cardView.findViewById(R.id.tvSlotStatus)
        val btnZoom: Button = cardView.findViewById(R.id.btnSlotZoom)
        val geckoHost: FrameLayout = cardView.findViewById(R.id.slotGeckoHost)
        val tvStats: TextView = cardView.findViewById(R.id.tvSlotStats)
        val tvPhase: TextView = cardView.findViewById(R.id.tvSlotPhase)
        val btnPlayPause: Button = cardView.findViewById(R.id.btnSlotPlayPause)
        val btnStop: Button = cardView.findViewById(R.id.btnSlotStop)
        val pbProgress: ProgressBar = cardView.findViewById(R.id.pbSlotProgress)

        val gridGeckoView: GeckoView = GeckoView(this@MainActivity).apply {
            setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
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
        var accountHandle: String = ""
        var balanceText: String = ""
        var running: Boolean = false
        var paused: Boolean = false
        var phaseLabel: String = "Prêt"
        var remMs: Long = 0L
        var totMs: Long = 0L
        var done: Int = 0
        var fail: Int = 0
        var earned: Double = 0.0
        var cycleDone: Int = 0

        init {
            geckoHost.addView(gridGeckoView)
            prSession.open(app.geckoRuntime)
            prSession.setActive(true)
            gridGeckoView.setSession(prSession)

            bindSessionDelegates(prSession, isAutoIg = false)

            btnZoom.setOnClickListener { openFullscreen(this) }
            btnPlayPause.setOnClickListener {
                if (!running) {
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

        private fun createIsolatedSession(): GeckoSession {
            val s = GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .contextId(contextId)
                .allowJavascript(true)
                .build()
            return GeckoSession(s)
        }

        private fun bindSessionDelegates(session: GeckoSession, isAutoIg: Boolean) {
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(
                    s: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest
                ): GeckoResult<AllowOrDeny> {
                    val uri = request.uri
                    // Bloquer les liens intent:// ou instagram:// pour rester 100% dans la case isolée
                    if (!uri.startsWith("http://") && !uri.startsWith("https://") && uri != "about:blank") {
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }

                override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                    // Ouvrir les popups dans la même session isolée ou rejeter l'ouverture externe
                    if (uri.startsWith("https://") || uri.startsWith("http://")) {
                        s.loadUri(uri)
                    }
                    return null
                }
            }

            app.withExtension { ext ->
                session.webExtensionController.setMessageDelegate(
                    ext,
                    object : WebExtension.MessageDelegate {
                        override fun onConnect(port: WebExtension.Port) {
                            if (!isAutoIg) {
                                prPort = port
                                sendSyncState(port)
                            }
                            port.setDelegate(object : WebExtension.PortDelegate {
                                override fun onPortMessage(message: Any, p: WebExtension.Port) {
                                    handleExtensionMessage(message)
                                }

                                override fun onDisconnect(p: WebExtension.Port) {
                                    if (!isAutoIg && prPort === p) {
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
                prSession.loadUri("https://pr.social/tasks")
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
                        val h = obj.optString("accountHandle", "")
                        if (h.isNotBlank()) accountHandle = h
                        val bal = obj.optString("balanceText", "")
                        if (bal.isNotBlank()) balanceText = bal
                        running = obj.optBoolean("running", running)
                        paused = obj.optBoolean("paused", paused)
                        phaseLabel = obj.optString("phaseLabel", phaseLabel)
                        remMs = obj.optLong("remMs", 0L)
                        totMs = obj.optLong("totMs", 0L)
                        done = obj.optInt("done", done)
                        fail = obj.optInt("fail", fail)
                        earned = obj.optDouble("earned", earned)
                        cycleDone = obj.optInt("cycleDone", cycleDone)
                        updateUi()
                        refreshGlobalSummary()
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
                    }
                }
            }
        }

        private fun runIsolatedIgFollow(url: String) {
            closeAutoIgSession()
            val s = createIsolatedSession()
            igAutoSession = s
            s.open(app.geckoRuntime)
            s.setActive(true)
            bindSessionDelegates(s, isAutoIg = true)
            s.loadUri(url)

            val wd = Runnable {
                if (igAutoSession === s) {
                    closeAutoIgSession()
                    notifyPrIgDone(false, "timeout")
                }
            }
            igWatchdog = wd
            handler.postDelayed(wd, 20000L)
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

        fun loadInitial(delayMs: Long) {
            handler.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    prSession.loadUri("https://pr.social/tasks")
                }
            }, delayMs)
        }

        fun updateUi() {
            val label = if (accountHandle.isNotBlank()) "#$index · $accountHandle" else "#$index · Compte $index"
            tvTitle.text = label
            if (fullscreenSlot === this) {
                tvFsTitle.text = label
            }

            when {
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

            val timePart = if (remMs > 0L) {
                if (remMs >= 60000L) {
                    val s = (remMs / 1000L).toInt()
                    String.format(Locale.US, " (%dm%02d)", s / 60, s % 60)
                } else {
                    String.format(Locale.US, " (%.0fs)", remMs / 1000.0)
                }
            } else {
                ""
            }
            tvPhase.text = "$phaseLabel$timePart"

            val pct = if (totMs > 0L) {
                (((totMs - remMs).toDouble() / totMs.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            } else {
                0
            }
            pbProgress.progress = pct
        }

        fun destroy() {
            closeAutoIgSession()
            fsIgSession?.let {
                try {
                    it.close()
                } catch (_: Throwable) {
                }
            }
            fsIgSession = null
            try {
                gridGeckoView.releaseSession()
                prSession.close()
            } catch (_: Throwable) {
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        app = application as KurtGridApp
        cfg = KurtGridConfig.load(this)

        gridRootContainer = findViewById(R.id.gridRootContainer)
        gridRowsContainer = findViewById(R.id.gridRowsContainer)
        tvGlobalSummary = findViewById(R.id.tvGlobalSummary)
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
        fullscreenGeckoHost = findViewById(R.id.fullscreenGeckoHost)

        btnStartAll.setOnClickListener { startAllStaggered() }
        btnPauseAll.setOnClickListener { slots.forEach { it.sendCommand("pause") } }
        btnStopAll.setOnClickListener { slots.forEach { it.sendCommand("stop") } }
        btnReloadAll.setOnClickListener {
            slots.forEachIndexed { idx, s -> s.loadInitial(idx * 350L) }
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
    }

    private fun rebuildGrid() {
        closeFullscreen()
        slots.forEach { it.destroy() }
        slots.clear()
        gridRowsContainer.removeAllViews()

        val inflater = LayoutInflater.from(this)
        val count = cfg.slotCount.coerceIn(2, 12)
        val marginPx = (3 * resources.displayMetrics.density).toInt()

        var i = 1
        while (i <= count) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 2f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            for (col in 0 until 2) {
                val slotIndex = i + col
                if (slotIndex <= count) {
                    val card = inflater.inflate(R.layout.item_slot_card, row, false)
                    val lp = LinearLayout.LayoutParams(0, card.layoutParams.height, 1f).apply {
                        setMargins(marginPx, marginPx, marginPx, marginPx)
                    }
                    card.layoutParams = lp
                    row.addView(card)

                    val slot = BrowserSlot(slotIndex, "kurt501_slot_$slotIndex", card)
                    slots.add(slot)
                    slot.loadInitial((slotIndex - 1) * 450L)
                } else {
                    val spacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                            setMargins(marginPx, marginPx, marginPx, marginPx)
                        }
                    }
                    row.addView(spacer)
                }
            }

            gridRowsContainer.addView(row)
            i += 2
        }

        refreshGlobalSummary()
    }

    private fun startAllStaggered() {
        slots.forEachIndexed { idx, slot ->
            val delay = idx * cfg.staggerStartMs.toLong()
            handler.postDelayed({
                if (!isFinishing && !isDestroyed) {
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

        if (active > 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun openFullscreen(slot: BrowserSlot) {
        if (fullscreenSlot != null) closeFullscreen()
        fullscreenSlot = slot
        fullscreenOnInstagram = false

        gridRootContainer.visibility = View.GONE
        fullscreenContainer.visibility = View.VISIBLE

        val fsView = GeckoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        fullscreenGeckoHost.removeAllViews()
        fullscreenGeckoHost.addView(fsView)
        fullscreenGeckoView = fsView

        slot.gridGeckoView.releaseSession()
        fsView.setSession(slot.prSession)

        tvFsTitle.text = if (slot.accountHandle.isNotBlank()) "#${slot.index} · ${slot.accountHandle}" else "#${slot.index} · Connexion"
        updateFsTabButtons()
    }

    private fun switchFullscreenTab(toInstagram: Boolean) {
        val slot = fullscreenSlot ?: return
        val fsView = fullscreenGeckoView ?: return
        if (fullscreenOnInstagram == toInstagram) return
        fullscreenOnInstagram = toInstagram

        fsView.releaseSession()
        if (toInstagram) {
            var igS = slot.fsIgSession
            if (igS == null) {
                val settings = GeckoSessionSettings.Builder()
                    .usePrivateMode(false)
                    .contextId(slot.contextId)
                    .allowJavascript(true)
                    .build()
                igS = GeckoSession(settings).apply {
                    open(app.geckoRuntime)
                    setActive(true)
                    navigationDelegate = object : GeckoSession.NavigationDelegate {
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
                    }
                    loadUri("https://www.instagram.com/accounts/login/")
                }
                slot.fsIgSession = igS
            }
            fsView.setSession(igS)
        } else {
            fsView.setSession(slot.prSession)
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

        fullscreenGeckoView?.releaseSession()
        fullscreenGeckoHost.removeAllViews()
        fullscreenGeckoView = null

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

        val etSlots = addField("Nombre de comptes dans la grille (2 à 12)", cfg.slotCount.toString())
        val etBatch = addField("Limite par session et par compte (0 = illimité)", cfg.batchLimit.toString())
        val etCycleEvery = addField("Pause anti-ban toutes les X tâches", cfg.cycleEvery.toString())
        val etCycleMin = addField("Durée pause anti-ban (minutes)", cfg.cycleBreakMinutes.toString())
        val etStagger = addField("Décalage entre comptes au lancement (ms)", cfg.staggerStartMs.toString())

        AlertDialog.Builder(this)
            .setTitle("Réglages KURT501 Grid")
            .setView(wrap)
            .setPositiveButton("Enregistrer") { _, _ ->
                val prevCount = cfg.slotCount
                cfg = cfg.copy(
                    slotCount = (etSlots.text.toString().toIntOrNull() ?: cfg.slotCount).coerceIn(2, 12),
                    batchLimit = (etBatch.text.toString().toIntOrNull() ?: cfg.batchLimit).coerceIn(0, 5000),
                    cycleEvery = (etCycleEvery.text.toString().toIntOrNull() ?: cfg.cycleEvery).coerceIn(1, 200),
                    cycleBreakMinutes = (etCycleMin.text.toString().toIntOrNull() ?: cfg.cycleBreakMinutes).coerceIn(1, 120),
                    staggerStartMs = (etStagger.text.toString().toIntOrNull() ?: cfg.staggerStartMs).coerceIn(300, 5000)
                )
                KurtGridConfig.save(this, cfg)
                if (cfg.slotCount != prevCount) {
                    rebuildGrid()
                } else {
                    slots.forEach { it.pushConfigOnly() }
                }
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
                app.geckoRuntime.storageController.clearDataForSessionContext(slot.contextId)
                slot.accountHandle = ""
                slot.balanceText = ""
                slot.updateUi()
                slot.loadInitial(250L)
            }
            .setNegativeButton("Retour", null)
            .show()
    }

    override fun onDestroy() {
        slots.forEach { it.destroy() }
        slots.clear()
        super.onDestroy()
    }
}
