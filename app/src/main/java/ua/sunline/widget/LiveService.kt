package ua.sunline.widget

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * Live mode: for every account, keeps an MQTT connection to the Sunline
 * broker and listens to "<deviceId>/up", where the inverter publishes its
 * data frames. If an inverter is silent for [Prefs.pollMinutes], asks it
 * for data through the cloud API (the same request the original app
 * sends). Updates the widgets, the status notification and the grid alerts.
 */
class LiveService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var prefs: Prefs
    private val sessions = LinkedHashMap<String, Session>()
    private var lastWidgetAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        GridNotifier.ensureChannels(this)
        thread = HandlerThread("sunline-live").apply { start() }
        handler = Handler(thread.looper)
        running = true
        stats.clear()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (!prefs.liveEnabled || !prefs.isConfigured) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_POKE -> handler.post { sessions.values.forEach { it.requestData("запит користувача") } }
            else -> handler.post { startSessions() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        handler.post {
            sessions.values.forEach { it.stop() }
            sessions.clear()
            thread.quitSafely()
        }
        super.onDestroy()
    }

    private fun startSessions() {
        for (a in prefs.configuredAccounts) {
            if (a.id !in sessions) sessions[a.id] = Session(a.id).also { it.connect() }
        }
        updateNotification()
    }

    private fun goForeground() {
        val n = statusNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFY_LIVE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFY_LIVE_ID, n)
        }
    }

    /** One account: its MQTT connection, frame cache and poll timer. All on [handler]. */
    private inner class Session(val accountId: String) {
        private var client: MqttWsClient? = null
        private var deviceId: String? = null
        private var deviceName = ""
        private var lastFrame: ByteArray? = null
        private var lastFrameAt = 0L
        private var lastRequestAt = 0L
        private var reconnectDelayMs = RECONNECT_MIN_MS
        private var stopped = false
        val stat: Stats = stats.getOrPut(accountId) { Stats() }
        var state = "підключення…"

        private val reconnect = Runnable { if (client == null && !stopped) connect() }

        /** Asks for data when the inverter has been quiet for the chosen interval. */
        private val watchdog = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                val interval = prefs.pollMinutes.coerceAtLeast(1) * 60_000L
                if (now - lastFrameAt >= interval && now - lastRequestAt >= interval) requestData("тиша ${prefs.pollMinutes} хв")
                handler.postDelayed(this, WATCHDOG_MS)
            }
        }

        fun connect() {
            handler.removeCallbacks(reconnect)
            state = "підключення…"
            updateNotification()
            val account = prefs.accounts.firstOrNull { it.id == accountId } ?: return
            val device = try {
                Repository.currentDevice(prefs, accountId, Repository.devices(prefs, accountId))
            } catch (e: Exception) {
                scheduleReconnect("вхід: ${e.message}")
                return
            }
            deviceId = device.id
            deviceName = device.name
            val c = MqttWsClient(
                url = MqttWsClient.brokerUrl(account.server),
                clientId = "mqttjs_" + Random.nextLong().toULong().toString(16).take(8),
                // Broker login hard-coded in the original app (the broker's defaults).
                username = "admin",
                password = "public",
                keepAliveSec = KEEP_ALIVE_SEC,
                handler = handler,
                listener = object : MqttWsClient.Listener {
                    override fun onConnected() {
                        reconnectDelayMs = RECONNECT_MIN_MS
                        stat.connects++
                        state = "наживо"
                        client?.subscribe("${device.id}/up")
                        updateNotification()
                        requestData("підключено")
                        handler.removeCallbacks(watchdog)
                        handler.postDelayed(watchdog, WATCHDOG_MS)
                    }

                    override fun onMessage(topic: String, payload: ByteArray) = onFrame(payload)

                    override fun onClosed(reason: String) {
                        client = null
                        handler.removeCallbacks(watchdog)
                        scheduleReconnect(reason)
                    }
                },
            )
            client = c
            c.connect()
        }

        fun stop() {
            stopped = true
            handler.removeCallbacks(reconnect)
            handler.removeCallbacks(watchdog)
            client?.close()
            client = null
        }

        private fun scheduleReconnect(reason: String) {
            if (stopped) return
            stat.lastError = reason
            state = "немає з'єднання: $reason"
            updateNotification()
            handler.removeCallbacks(reconnect)
            handler.postDelayed(reconnect, reconnectDelayMs)
            reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(RECONNECT_MAX_MS)
        }

        fun requestData(why: String) {
            val id = deviceId ?: return
            lastRequestAt = System.currentTimeMillis()
            try {
                Repository.withLogin(prefs, accountId) { api, login -> api.requestFreshData(login, id) }
                stat.requests++
                stat.lastRequest = "$why · ${time(lastRequestAt)}"
            } catch (e: Exception) {
                stat.lastError = "запит: ${e.message}"
            }
        }

        private fun onFrame(payload: ByteArray) {
            if (!InverterData.isDataFrame(payload)) {
                stat.otherMessages++
                return
            }
            val merged = InverterData.mergeFrame(lastFrame, payload)
            lastFrame = merged
            val reading = try {
                InverterData.toReading(InverterData.parseRegisters(merged.map { it.toInt() and 0xFF }))
            } catch (e: Exception) {
                stat.lastError = "кадр: ${e.message}"
                return
            }
            val now = System.currentTimeMillis()
            stat.frames++
            if (lastFrameAt > 0) stat.lastGapSec = (now - lastFrameAt) / 1000
            lastFrameAt = now

            val account = prefs.accounts.firstOrNull { it.id == accountId } ?: return
            val old = prefs.snapshot(accountId)
            val snap = Repository.buildSnapshot(
                account, reading, online = true, dataTimeMillis = now,
                deviceLine = "$deviceName ($deviceId)", source = Snapshot.SOURCE_LIVE,
            )
            prefs.setSnapshot(accountId, snap.copy(debug = snap.debug + "\n" + stat.text()))
            val pending = GridNotifier.onReading(this@LiveService, accountId, reading.gridOn, reading.batteryPercent, required = 2)
            // A possible grid change: ask for a confirming frame soon.
            if (pending && now - lastRequestAt > CONFIRM_DELAY_MS) {
                handler.postDelayed({ requestData("перевірка зміни мережі") }, CONFIRM_DELAY_MS)
            }

            state = "наживо"
            updateNotification()
            if (old?.gridOn != snap.gridOn || now - lastWidgetAt > WIDGET_MIN_INTERVAL_MS) {
                lastWidgetAt = now
                SunlineWidget.render(this@LiveService)
            }
        }
    }

    // ---- notification -----------------------------------------------------

    private fun statusNotification(): Notification {
        val accounts = prefs.configuredAccounts
        val lines = accounts.map { a ->
            val s = prefs.snapshot(a.id)
            val state = sessions[a.id]?.state ?: "підключення…"
            buildString {
                if (accounts.size > 1) append("${a.label}: ")
                append(
                    when (s?.gridOn) {
                        true -> "світло є"
                        false -> "світла немає"
                        null -> "?"
                    }
                )
                s?.batteryPercent?.let { append(" · АКБ $it%") }
                s?.loadW?.let { append(" · $it W") }
                if (s?.gridOn == false) append(" · ${InverterData.formatHours(s.runtimeHours)}")
                if (state != "наживо") append(" · $state")
            }
        }
        val first = accounts.firstOrNull()?.let { prefs.snapshot(it.id) }
        val title = when {
            accounts.size != 1 -> "FanSun наживо"
            first?.gridOn == true -> "Світло є"
            first?.gridOn == false -> "Світла немає"
            else -> "FanSun наживо"
        }
        val text = if (accounts.size == 1) lines.first().substringAfter(" · ", "") else lines.joinToString("\n")
        val anyOff = accounts.any { prefs.snapshot(it.id)?.gridOn == false }
        val allOn = accounts.isNotEmpty() && accounts.all { prefs.snapshot(it.id)?.gridOn == true }
        return GridNotifier.builder(this, GridNotifier.CHANNEL_LIVE)
            .setSmallIcon(
                when {
                    anyOff -> R.drawable.ic_grid_off
                    allOn -> R.drawable.ic_grid_on
                    else -> R.drawable.ic_grid_unknown
                }
            )
            .setContentTitle(title)
            .setContentText(text.substringBefore('\n'))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(GridNotifier.openAppIntent(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFY_LIVE_ID, statusNotification())
    }

    class Stats {
        var connects = 0
        var frames = 0
        var requests = 0
        var otherMessages = 0
        var lastGapSec = 0L
        var lastRequest = ""
        var lastError: String? = null

        fun text() = buildString {
            append("Наживо: підключень $connects, кадрів $frames, запитів $requests")
            if (otherMessages > 0) append(", інших повідомлень $otherMessages")
            if (lastGapSec > 0) append("\nМіж кадрами: $lastGapSec с")
            if (lastRequest.isNotEmpty()) append("\nОстанній запит: $lastRequest")
            lastError?.let { append("\nОстання помилка: $it") }
        }
    }

    companion object {
        const val ACTION_POKE = "ua.sunline.widget.POKE"
        private const val NOTIFY_LIVE_ID = 1
        private const val KEEP_ALIVE_SEC = 120
        private const val WATCHDOG_MS = 30_000L
        private const val CONFIRM_DELAY_MS = 10_000L
        private const val WIDGET_MIN_INTERVAL_MS = 60_000L
        private const val RECONNECT_MIN_MS = 5_000L
        private const val RECONNECT_MAX_MS = 5 * 60_000L

        @Volatile var running = false
            private set

        /** Per-account live statistics, shown in the settings' debug text. */
        val stats = java.util.concurrent.ConcurrentHashMap<String, Stats>()

        fun start(context: Context) {
            val i = Intent(context, LiveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i) else context.startService(i)
        }

        /** Asks the running service to request fresh data now. */
        fun poke(context: Context) {
            if (!running) return
            runCatching { context.startService(Intent(context, LiveService::class.java).setAction(ACTION_POKE)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LiveService::class.java))
        }

        /** Starts or stops the service to match the settings. */
        fun sync(context: Context) {
            val p = Prefs(context)
            if (p.liveEnabled && p.isConfigured) start(context) else if (running) stop(context)
        }

        private fun time(ms: Long) = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))
    }
}
