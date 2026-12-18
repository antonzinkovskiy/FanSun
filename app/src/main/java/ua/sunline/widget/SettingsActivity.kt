package ua.sunline.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private var devices: List<SunlineApi.Device> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)

        // When opened as the widget's configuration screen, let the widget be
        // added even if the user just presses Back.
        val widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        }

        val account = findViewById<EditText>(R.id.account)
        val password = findViewById<EditText>(R.id.password)
        val capacity = findViewById<EditText>(R.id.capacity)
        val minSoc = findViewById<EditText>(R.id.min_soc)
        val server1 = findViewById<RadioButton>(R.id.server1)
        val server2 = findViewById<RadioButton>(R.id.server2)
        val deviceSpinner = findViewById<Spinner>(R.id.device_spinner)
        val status = findViewById<TextView>(R.id.status)
        val save = findViewById<Button>(R.id.save)
        val gridNotify = findViewById<CheckBox>(R.id.grid_notify)
        val live = findViewById<CheckBox>(R.id.live)
        val pollSpinner = findViewById<Spinner>(R.id.poll_spinner)
        val batteryOpt = findViewById<Button>(R.id.battery_opt)

        gridNotify.isChecked = prefs.gridNotify
        live.isChecked = prefs.liveEnabled
        pollSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            POLL_OPTIONS.map { "кожні $it хв" }
        )
        pollSpinner.setSelection(POLL_OPTIONS.indexOf(prefs.pollMinutes).coerceAtLeast(0))
        val askNotifications = { _: android.widget.CompoundButton, checked: Boolean ->
            if (checked && Build.VERSION.SDK_INT >= 33 && !GridNotifier.canNotify(this)) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
        gridNotify.setOnCheckedChangeListener(askNotifications)
        live.setOnCheckedChangeListener(askNotifications)
        updateBatteryButton(batteryOpt)
        batteryOpt.setOnClickListener {
            val pm = getSystemService(PowerManager::class.java)
            val intent = if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            } else {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
            runCatching { startActivity(intent) }
        }

        account.setText(prefs.account)
        if (prefs.passwordMd5.isNotEmpty()) password.hint = "•••••• (збережено)"
        capacity.setText(prefs.capacityKwh.toString())
        minSoc.setText(prefs.minSocPercent.toString())
        if (prefs.server == SunlineApi.SERVER_2) server2.isChecked = true else server1.isChecked = true
        prefs.snapshot?.let { status.text = it.debug.ifEmpty { it.error ?: "" } }

        save.setOnClickListener {
            val newAccount = account.text.toString().trim()
            val newPassword = password.text.toString()
            val server = if (server2.isChecked) SunlineApi.SERVER_2 else SunlineApi.SERVER_1

            val credentialsChanged = newAccount != prefs.account || newPassword.isNotEmpty() || server != prefs.server
            prefs.account = newAccount
            if (newPassword.isNotEmpty()) prefs.passwordMd5 = SunlineApi.md5(newPassword)
            prefs.server = server
            capacity.text.toString().replace(',', '.').toDoubleOrNull()?.let { prefs.capacityKwh = it }
            minSoc.text.toString().toIntOrNull()?.let { prefs.minSocPercent = it.coerceIn(0, 100) }
            if (credentialsChanged) {
                prefs.token = ""
                prefs.nickName = ""
            }
            prefs.gridNotify = gridNotify.isChecked
            prefs.liveEnabled = live.isChecked
            prefs.pollMinutes = POLL_OPTIONS[pollSpinner.selectedItemPosition.coerceIn(POLL_OPTIONS.indices)]
            val pos = deviceSpinner.selectedItemPosition
            if (pos in devices.indices) prefs.deviceId = devices[pos].id

            save.isEnabled = false
            status.text = "Підключення…"
            Thread {
                val snap = Repository.refresh(this)
                val list = runCatching { Repository.devices(prefs) }.getOrDefault(devices)
                runOnUiThread {
                    save.isEnabled = true
                    password.setText("")
                    if (prefs.passwordMd5.isNotEmpty()) password.hint = "•••••• (збережено)"
                    status.text = if (snap.error != null) "Помилка: ${snap.error}\n\n${snap.debug}" else "✓ Готово\n\n${snap.debug}"
                    if (list.isNotEmpty()) {
                        devices = list
                        deviceSpinner.adapter = ArrayAdapter(
                            this, android.R.layout.simple_spinner_dropdown_item,
                            list.map { "${it.name} (${it.id})" }
                        )
                        deviceSpinner.setSelection(list.indexOfFirst { it.id == prefs.deviceId }.coerceAtLeast(0))
                    }
                    SunlineWidget.render(this)
                    SunlineWidget.schedulePeriodic(this)
                    if (LiveService.running) LiveService.stop(this) // restart with the new settings
                    runCatching { LiveService.sync(this) }
                        .onFailure { status.append("\n\nНе вдалося запустити режим наживо: ${it.message}") }
                }
            }.start()
        }
    }

    override fun onResume() {
        super.onResume()
        updateBatteryButton(findViewById(R.id.battery_opt))
    }

    private fun updateBatteryButton(b: Button) {
        val pm = getSystemService(PowerManager::class.java)
        b.text = if (pm.isIgnoringBatteryOptimizations(packageName)) "✓ Роботу у фоні дозволено"
        else "Дозволити роботу у фоні (без економії заряду)"
    }

    companion object {
        val POLL_OPTIONS = listOf(1, 3, 5, 10)
    }
}
