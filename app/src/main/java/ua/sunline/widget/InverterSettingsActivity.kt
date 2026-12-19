package ua.sunline.widget

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import kotlin.random.Random

/**
 * The inverter's own parameters (charge priorities, battery voltages,
 * buzzer…), read and changed like the original app does: commands go
 * through the cloud, the inverter answers on MQTT.
 */
class InverterSettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private var accountId: String? = null
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var thread: HandlerThread
    private lateinit var bg: Handler

    @Volatile private var mqtt: MqttWsClient? = null
    private var login: SunlineApi.Login? = null
    private var api: SunlineApi? = null
    private var deviceId: String? = null
    private var model = InverterSettings.Model()
    private var values: Map<Int, Int>? = null
    private var valuesAt = 0L
    private var pendingWrite: Pair<InverterSettings.Setting, Int>? = null
    private var attempts = 0

    private lateinit var content: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var status: TextView
    private lateinit var groups: LinearLayout

    private val readTimeout = Runnable {
        if (values != null) return@Runnable
        log("немає відповіді (спроба $attempts)")
        if (attempts < 3) requestValues()
        else {
            setStatus("Інвертор не відповів на запит налаштувань. Натисніть «Оновити». Якщо не допоможе, надішліть знімок діагностики нижче.", error = true)
            showLog(true)
        }
    }

    /** A short diagnostic log, shown when the inverter does not answer. */
    private val events = ArrayList<String>()
    private lateinit var logView: TextView

    private fun log(s: String) {
        events.add("${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())} $s")
        while (events.size > 30) events.removeAt(0)
        if (::logView.isInitialized) logView.text = events.joinToString("\n")
    }

    private fun showLog(show: Boolean) {
        (logView.parent as View).visibility = if (show) View.VISIBLE else View.GONE
    }
    private val writeTimeout = Runnable {
        val p = pendingWrite ?: return@Runnable
        pendingWrite = null
        setStatus("Немає відповіді на зміну «${p.first.title}». Оновлюю значення…", error = true)
        requestValues()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.window(this, Ui.BG, darkBg = false)
        prefs = Prefs(this)
        accountId = intent?.getStringExtra(MainActivity.EXTRA_ACCOUNT) ?: prefs.selectedAccountId
        thread = HandlerThread("inverter-settings").apply { start() }
        bg = Handler(thread.looper)
        build()
        setContentView(Ui.screen(this, Ui.padded(this, content), null))
    }

    override fun onResume() {
        super.onResume()
        connect()
    }

    override fun onPause() {
        super.onPause()
        disconnect()
    }

    override fun onDestroy() {
        super.onDestroy()
        thread.quitSafely()
    }

    private fun build() {
        val c = this
        val account = prefs.account(accountId)
        content = Ui.vbox(c, 12)
        content.addView(Ui.hbox(c, 10).apply {
            addView(Ui.iconButton(c, R.drawable.ic_back, "Назад", Ui.CARD, Ui.TEXT) { finish() })
            addView(Ui.vbox(c).apply {
                addView(Ui.text(c, "Налаштування інвертора", 20, bold = true))
                subtitle = Ui.text(c, account?.label ?: "", 13, Ui.MUTED)
                addView(subtitle)
            }, Ui.weight())
            addView(Ui.iconButton(c, R.drawable.ic_refresh, "Оновити", Ui.CARD, Ui.TEXT) { values = null; attempts = 0; render(); requestValues() })
        })
        content.addView(Ui.card(c, Ui.PV_BG, padDp = 14, gapDp = 4).apply {
            addView(Ui.text(c, "Обережно", 15, Ui.AMBER_TEXT, bold = true))
            addView(Ui.text(c, "Ці параметри записуються прямо в інвертор, так само як в оригінальному застосунку Sunline. Неправильні напруги чи тип батареї можуть пошкодити батарею. Якщо не впевнені — не змінюйте.", 14, Ui.AMBER_TEXT))
        }, Ui.matchWidth())
        status = Ui.text(c, "", 14, Ui.MUTED)
        content.addView(status)
        content.addView(Ui.card(c, padDp = 12, gapDp = 4).apply {
            addView(Ui.text(c, "Діагностика", 13, Ui.MUTED, bold = true))
            logView = Ui.text(c, "", 11, Ui.MUTED).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
            }
            addView(logView)
            visibility = View.GONE
        }, Ui.matchWidth())
        groups = Ui.vbox(c, 12)
        content.addView(groups, Ui.matchWidth())
        render()
    }

    private fun setStatus(text: String, error: Boolean = false) {
        status.text = text
        status.setTextColor(if (error) Ui.RED_DARK else Ui.MUTED)
    }

    private fun render() {
        val c = this
        groups.removeAllViews()
        val v = values
        subtitle.text = buildString {
            append(prefs.account(accountId)?.label ?: "")
            deviceId?.let { append(" · $it") }
            append(" · батарея ${model.batteryLabel}")
        }
        if (v == null) return
        val all = InverterSettings.all(model)
        for (g in InverterSettings.Group.values()) {
            val items = all.filter { it.group == g }
            if (items.isEmpty()) continue
            groups.addView(Ui.text(c, g.title, 17, bold = true).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 4), 0, 0) })
            groups.addView(Ui.card(c, padDp = 0, gapDp = 0).apply {
                clipToOutline = true
                items.forEachIndexed { i, s ->
                    if (i > 0) addView(View(c).apply { setBackgroundColor(Ui.LINE) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
                    addView(row(s, v[s.reg]), Ui.matchWidth())
                }
            }, Ui.matchWidth())
        }
    }

    private fun row(s: InverterSettings.Setting, raw: Int?): View {
        val c = this
        val disabled = s.kind is InverterSettings.Kind.Unsupported
        val busy = pendingWrite?.first?.reg == s.reg
        return Ui.hbox(c, 10).apply {
            minimumHeight = Ui.dp(c, 56)
            setPadding(Ui.dp(c, 16), Ui.dp(c, 10), Ui.dp(c, 16), Ui.dp(c, 10))
            background = Ui.pressable(c, Ui.CARD, 0)
            addView(Ui.vbox(c).apply {
                addView(Ui.text(c, s.title, 15, if (s.kind is InverterSettings.Kind.Action) Ui.RED_DARK else Ui.TEXT))
                val hint = when {
                    disabled -> "оригінальний застосунок не має значень для батареї ${model.batteryLabel}"
                    else -> s.hint
                }
                hint?.let { addView(Ui.text(c, it, 12, Ui.MUTED)) }
            }, Ui.weight())
            addView(Ui.text(c, if (busy) "запис…" else s.valueLabel(raw), 15, Ui.GRID_DARK, bold = true).apply {
                gravity = Gravity.END
                maxWidth = Ui.dp(c, 170)
            })
            contentDescription = "${s.title}: ${s.valueLabel(raw)}"
            if (!disabled) {
                isClickable = true
                setOnClickListener { edit(s, raw) }
            } else alpha = 0.5f
        }
    }

    // ---- editing ----

    private fun edit(s: InverterSettings.Setting, raw: Int?) {
        if (pendingWrite != null) {
            Toast.makeText(this, "Зачекайте, попередня зміна ще записується", Toast.LENGTH_SHORT).show()
            return
        }
        when (val k = s.kind) {
            is InverterSettings.Kind.Choice -> {
                val checked = k.options.indexOfFirst { it.value == raw }
                AlertDialog.Builder(this)
                    .setTitle(s.title)
                    .setSingleChoiceItems(k.options.map { it.label }.toTypedArray(), checked) { d, which ->
                        d.dismiss()
                        val o = k.options[which]
                        if (o.value != raw) confirm(s, o.value, o.label)
                    }
                    .setNegativeButton("Скасувати", null)
                    .show()
            }
            is InverterSettings.Kind.Range -> {
                val list = k.values
                val picker = NumberPicker(this).apply {
                    minValue = 0
                    maxValue = list.size - 1
                    displayedValues = list.map { k.label(it) }.toTypedArray()
                    value = list.indexOfFirst { it == raw }.takeIf { it >= 0 }
                        ?: list.indexOfFirst { raw != null && it >= raw }.coerceAtLeast(0)
                    wrapSelectorWheel = false
                    descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
                }
                AlertDialog.Builder(this)
                    .setTitle(s.title)
                    .setMessage(raw?.let { "Зараз: ${k.label(it)}" })
                    .setView(picker)
                    .setPositiveButton("Далі") { _, _ ->
                        val nv = list[picker.value]
                        if (nv != raw) confirm(s, nv, k.label(nv))
                    }
                    .setNegativeButton("Скасувати", null)
                    .show()
            }
            is InverterSettings.Kind.Action -> AlertDialog.Builder(this)
                .setTitle("${s.title}?")
                .setMessage(k.confirm)
                .setPositiveButton("Виконати") { _, _ -> write(s, k.value) }
                .setNegativeButton("Скасувати", null)
                .show()
            InverterSettings.Kind.Unsupported -> Unit
        }
    }

    private fun confirm(s: InverterSettings.Setting, value: Int, label: String) {
        val msg = buildString {
            append("Записати в інвертор: «${s.title}» = $label?")
            InverterSettings.warning(s, value)?.let { append("\n\n⚠ $it") }
        }
        AlertDialog.Builder(this)
            .setTitle("Змінити налаштування")
            .setMessage(msg)
            .setPositiveButton("Записати") { _, _ -> write(s, value) }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun write(s: InverterSettings.Setting, value: Int) {
        val id = deviceId
        val l = login
        val a = api
        if (id == null || l == null || a == null || mqtt == null) {
            setStatus("Немає з'єднання з інвертором", error = true)
            return
        }
        pendingWrite = s to value
        render()
        setStatus("Запис «${s.title}»…")
        ui.postDelayed(writeTimeout, 15_000)
        bg.post {
            val r = runCatching { a.control(l, id, InverterSettings.writeAction(s.reg, value)) }
            r.exceptionOrNull()?.let { e ->
                ui.post {
                    ui.removeCallbacks(writeTimeout)
                    pendingWrite = null
                    render()
                    setStatus("Не вдалося надіслати: ${e.message}", error = true)
                }
            }
        }
    }

    // ---- connection ----

    private fun connect() {
        val acc = accountId ?: return
        setStatus("Підключення до інвертора…")
        bg.post {
            val r = runCatching {
                Repository.withLogin(prefs, acc) { a, l ->
                    val device = Repository.currentDevice(prefs, acc, a.devices(l))
                    Triple(a, l, device)
                }
            }
            ui.post {
                r.onFailure { setStatus("Помилка: ${it.message}", error = true); log("вхід: ${it.message}") }
                r.onSuccess { (a, l, device) ->
                    api = a; login = l; deviceId = device.id
                    log("пристрій ${device.id}, ${if (device.online) "онлайн" else "офлайн за даними хмари"}")
                    device.lastData?.let { d ->
                        runCatching { model = InverterSettings.Model.from(InverterData.parseRegisters(d)) }
                    }
                    render()
                    openMqtt(prefs.account(acc)?.server ?: SunlineApi.SERVER_1, device.id)
                }
            }
        }
    }

    private fun openMqtt(server: String, devId: String) {
        mqtt?.close()
        val client = MqttWsClient(
            url = MqttWsClient.brokerUrl(server),
            clientId = "mqttjs_" + Random.nextLong().toULong().toString(16).take(8),
            // Broker login hard-coded in the original app (the broker's defaults).
            username = "admin",
            password = "public",
            keepAliveSec = 30,
            handler = bg,
            listener = object : MqttWsClient.Listener {
                override fun onConnected() {
                    // Like the original app: both topics of the device.
                    mqtt?.subscribe("$devId/up")
                    mqtt?.subscribe("$devId/down")
                    ui.post { log("MQTT підключено"); attempts = 0 }
                    // Give the broker a moment to apply the subscription.
                    ui.postDelayed({ requestValues() }, 800)
                }

                override fun onMessage(topic: String, payload: ByteArray) {
                    ui.post {
                        val head = payload.take(3).joinToString("-") { (it.toInt() and 0xFF).toString() }
                        log("${topic.substringAfter('/')}: ${payload.size} б [$head]")
                        if (topic.endsWith("/up") || InverterSettings.isSettingsFrame(payload)) onFrame(payload)
                    }
                }

                override fun onClosed(reason: String) {
                    ui.post {
                        log("MQTT закрито: $reason")
                        if (mqtt != null) setStatus("З'єднання розірвано: $reason. Натисніть «Оновити».", error = true)
                    }
                }
            },
        )
        mqtt = client
        bg.post { client.connect() }
    }

    private fun disconnect() {
        ui.removeCallbacks(readTimeout)
        ui.removeCallbacks(writeTimeout)
        val m = mqtt
        mqtt = null
        bg.post { m?.close() }
        pendingWrite = null
    }

    private fun requestValues() {
        if (mqtt == null) { connect(); return }
        val id = deviceId ?: return
        val l = login ?: return
        val a = api ?: return
        attempts++
        if (values == null) setStatus("Читання налаштувань з інвертора…")
        ui.removeCallbacks(readTimeout)
        ui.postDelayed(readTimeout, 12_000)
        // Only the settings request, as the original screen does: the Wi-Fi
        // module handles one command at a time and drops one sent right after.
        val action = InverterSettings.readAction()
        bg.post {
            val r = runCatching { a.control(l, id, action) }
            ui.post {
                r.onSuccess { log("запит $action надіслано") }
                    .onFailure { e -> log("запит не надіслано: ${e.message}"); setStatus("Помилка запиту: ${e.message}", error = true) }
            }
        }
    }

    private fun onFrame(b: ByteArray) {
        if (InverterData.isDataFrame(b)) {
            runCatching { InverterData.parseRegisters(b.map { it.toInt() and 0xFF }) }.getOrNull()?.let {
                val m = InverterSettings.Model.from(it)
                if (m != model) { model = m; render() }
            }
            return
        }
        if (InverterSettings.isSettingsFrame(b)) {
            ui.removeCallbacks(readTimeout)
            values = InverterSettings.parse(b)
            showLog(false)
            valuesAt = System.currentTimeMillis()
            if (pendingWrite == null) setStatus("Значення з інвертора · ${Ui.time(valuesAt)}. Натисніть на параметр, щоб змінити.")
            render()
            return
        }
        val ok = InverterSettings.writeResult(b) ?: return
        val p = pendingWrite ?: return
        ui.removeCallbacks(writeTimeout)
        pendingWrite = null
        if (ok) {
            Toast.makeText(this, "Збережено: ${p.first.title}", Toast.LENGTH_SHORT).show()
            setStatus("✓ «${p.first.title}» записано. Оновлюю значення…")
        } else {
            setStatus("Інвертор відхилив зміну «${p.first.title}»", error = true)
        }
        render()
        ui.postDelayed({ requestValues() }, 1_500)
    }
}
