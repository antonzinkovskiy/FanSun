package ua.sunline.widget

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/**
 * Accounts (each a Sunline login with its inverter and battery) plus the
 * app-wide notification / live-mode settings.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private var devices: List<SunlineApi.Device> = emptyList()

    /** The account being edited; a new one is only stored on "Зберегти". */
    private lateinit var editing: Account
    private var isNew = false

    private lateinit var accountSpinner: Spinner
    private lateinit var label: EditText
    private lateinit var account: EditText
    private lateinit var password: EditText
    private lateinit var capacity: EditText
    private lateinit var minSoc: EditText
    private lateinit var server1: RadioButton
    private lateinit var server2: RadioButton
    private lateinit var deviceSpinner: Spinner
    private lateinit var status: TextView
    private lateinit var delete: Button
    private lateinit var deleteCloud: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)

        accountSpinner = findViewById(R.id.account_spinner)
        label = findViewById(R.id.label)
        account = findViewById(R.id.account)
        password = findViewById(R.id.password)
        capacity = findViewById(R.id.capacity)
        minSoc = findViewById(R.id.min_soc)
        server1 = findViewById(R.id.server1)
        server2 = findViewById(R.id.server2)
        deviceSpinner = findViewById(R.id.device_spinner)
        status = findViewById(R.id.status)
        delete = findViewById(R.id.delete_account)
        deleteCloud = findViewById(R.id.delete_cloud_account)
        deleteCloud.setOnClickListener { confirmDeleteCloudAccount() }
        findViewById<Button>(R.id.privacy).setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL))) }
        }
        val save = findViewById<Button>(R.id.save)
        val gridNotify = findViewById<CheckBox>(R.id.grid_notify)
        val live = findViewById<CheckBox>(R.id.live)
        val pollSpinner = findViewById<Spinner>(R.id.poll_spinner)
        val batteryOpt = findViewById<Button>(R.id.battery_opt)

        val start = intent?.getStringExtra(MainActivity.EXTRA_ACCOUNT)
        if (intent?.getBooleanExtra(EXTRA_NEW, false) == true) showAccount(null)
        else showAccount(prefs.account(start ?: prefs.selectedAccountId))

        findViewById<Button>(R.id.register_link).setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
            finish()
        }
        findViewById<Button>(R.id.bind_device).setOnClickListener { bindDevice() }
        findViewById<Button>(R.id.inverter_settings).setOnClickListener {
            if (isNew || !editing.isConfigured) status.text = "Спершу збережіть акаунт."
            else startActivity(Intent(this, InverterSettingsActivity::class.java).putExtra(MainActivity.EXTRA_ACCOUNT, editing.id))
        }

        accountSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val list = prefs.accounts
                when {
                    position < list.size -> if (list[position].id != editing.id) showAccount(list[position])
                    !isNew -> showAccount(null) // "+ Додати акаунт"
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        delete.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Прибрати «${editing.label}»?")
                .setMessage("Застосунок забуде цей акаунт і його дані. В оригінальному застосунку Sunline акаунт залишиться.")
                .setPositiveButton("Прибрати") { _, _ -> forget(editing.id) }
                .setNegativeButton("Скасувати", null)
                .show()
        }

        gridNotify.isChecked = prefs.gridNotify
        live.isChecked = prefs.liveEnabled
        pollSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            POLL_OPTIONS.map { "кожні $it хв" }
        )
        pollSpinner.setSelection(POLL_OPTIONS.indexOf(prefs.pollMinutes).coerceAtLeast(0))
        val askNotifications = { _: CompoundButton, checked: Boolean ->
            if (checked && Build.VERSION.SDK_INT >= 33 && !GridNotifier.canNotify(this)) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
        gridNotify.setOnCheckedChangeListener(askNotifications)
        live.setOnCheckedChangeListener(askNotifications)
        updateBatteryButton(batteryOpt)
        batteryOpt.setOnClickListener {
            // The system list, not a direct request: Google Play restricts the latter.
            Toast.makeText(this, "Знайдіть у списку FanSun і вимкніть економію заряду", Toast.LENGTH_LONG).show()
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }

        save.setOnClickListener {
            val newLogin = account.text.toString().trim()
            val newPassword = password.text.toString()
            val server = if (server2.isChecked) SunlineApi.SERVER_2 else SunlineApi.SERVER_1
            if (newLogin.isEmpty() || (editing.passwordMd5.isEmpty() && newPassword.isEmpty())) {
                status.text = "Введіть логін і пароль Sunline"
                return@setOnClickListener
            }
            val credentialsChanged = newLogin != editing.account || newPassword.isNotEmpty() || server != editing.server
            var a = editing.copy(
                label = label.text.toString().trim().ifEmpty { defaultLabel() },
                account = newLogin,
                server = server,
                passwordMd5 = if (newPassword.isNotEmpty()) SunlineApi.md5(newPassword) else editing.passwordMd5,
                capacityKwh = capacity.text.toString().replace(',', '.').toDoubleOrNull() ?: editing.capacityKwh,
                minSocPercent = minSoc.text.toString().toIntOrNull()?.coerceIn(0, 100) ?: editing.minSocPercent,
            )
            if (credentialsChanged) a = a.copy(token = "", nickName = "", deviceId = if (newLogin != editing.account) "" else a.deviceId)
            val pos = deviceSpinner.selectedItemPosition
            if (!credentialsChanged && pos in devices.indices) a = a.copy(deviceId = devices[pos].id)
            prefs.saveAccount(a)
            editing = a
            isNew = false
            delete.visibility = View.VISIBLE
            deleteCloud.visibility = View.VISIBLE
            prefs.selectedAccountId = a.id
            prefs.gridNotify = gridNotify.isChecked
            prefs.liveEnabled = live.isChecked
            prefs.pollMinutes = POLL_OPTIONS[pollSpinner.selectedItemPosition.coerceIn(POLL_OPTIONS.indices)]
            fillAccountSpinner()

            save.isEnabled = false
            status.text = "Підключення…"
            val id = a.id
            Thread {
                val snap = Repository.refresh(this, id)
                val list = runCatching { Repository.devices(prefs, id) }.getOrDefault(emptyList())
                runOnUiThread {
                    save.isEnabled = true
                    password.setText("")
                    password.hint = "•••••• (збережено)"
                    status.text = if (snap.error != null) "Помилка: ${snap.error}\n\n${snap.debug}" else "✓ Готово\n\n${snap.debug}"
                    if (list.isNotEmpty() && editing.id == id) showDevices(list, prefs.account(id)?.deviceId)
                    SunlineWidget.render(this)
                    SunlineWidget.schedulePeriodic(this)
                    restartLive()
                }
            }.start()
        }
    }

    /** Removes the account from this phone only. */
    private fun forget(id: String) {
        prefs.removeAccount(id)
        HistoryStore.forget(this, id)
        showAccount(prefs.accounts.firstOrNull())
        SunlineWidget.render(this)
        restartLive()
    }

    /** Deletes the account in the Sunline cloud; the user has to type a word to confirm. */
    private fun confirmDeleteCloudAccount() {
        val id = editing.id
        val login = editing.account
        val input = EditText(this).apply { hint = DELETE_WORD; setSingleLine() }
        AlertDialog.Builder(this)
            .setTitle("Видалити акаунт Sunline?")
            .setMessage("Акаунт «$login» буде видалено з хмари Sunline. Увійти в нього вже не вийде ні тут, ні в застосунку Sunline. Цю дію не можна скасувати.\n\nЩоб підтвердити, введіть слово $DELETE_WORD.")
            .setView(input)
            .setPositiveButton("Видалити назавжди") { _, _ ->
                if (!input.text.toString().trim().equals(DELETE_WORD, ignoreCase = true)) {
                    status.text = "Акаунт не видалено: слово підтвердження не збігається."
                    return@setPositiveButton
                }
                status.text = "Видалення акаунта…"
                deleteCloud.isEnabled = false
                Thread {
                    val r = runCatching { Repository.withLogin(prefs, id) { api, l -> api.unregister(l) } }
                    runOnUiThread {
                        deleteCloud.isEnabled = true
                        r.onSuccess {
                            forget(id)
                            status.text = "✓ Акаунт «$login» видалено з хмари Sunline"
                        }.onFailure { status.text = "Не вдалося видалити акаунт: ${it.message}" }
                    }
                }.start()
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    /** Asks for a device id and binds it to the account in the cloud. */
    private fun bindDevice() {
        if (isNew || !editing.isConfigured) {
            status.text = "Спершу збережіть акаунт (логін і пароль), потім прив'язуйте інвертор."
            return
        }
        val input = EditText(this).apply {
            hint = "ID пристрою (на наклейці Wi-Fi модуля)"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Прив'язати інвертор")
            .setMessage("Введіть ID Wi-Fi модуля інвертора. Сам модуль до Wi-Fi підключається в оригінальному застосунку Sunline.")
            .setView(input)
            .setPositiveButton("Прив'язати") { _, _ ->
                val devId = input.text.toString().trim()
                if (devId.isEmpty()) return@setPositiveButton
                val id = editing.id
                status.text = "Прив'язування…"
                Thread {
                    val r = runCatching {
                        Repository.withLogin(prefs, id) { api, login -> api.bindDevice(login, devId) }
                        Repository.devices(prefs, id)
                    }
                    runOnUiThread {
                        r.onSuccess { list ->
                            prefs.updateAccount(id) { it.copy(deviceId = devId) }
                            status.text = "✓ Інвертор $devId прив'язано"
                            if (editing.id == id) showDevices(list, devId)
                            Thread { Repository.refresh(this, id); runOnUiThread { SunlineWidget.render(this) } }.start()
                        }.onFailure { status.text = "Не вдалося прив'язати: ${it.message}" }
                    }
                }.start()
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        updateBatteryButton(findViewById(R.id.battery_opt))
    }

    /** Fills the form with [a], or with a new empty account if null. */
    private fun showAccount(a: Account?) {
        isNew = a == null
        editing = a ?: Account(id = Account.newId(), label = defaultLabel())
        label.setText(editing.label)
        account.setText(editing.account)
        password.setText("")
        password.hint = if (editing.passwordMd5.isNotEmpty()) "•••••• (збережено)" else "Пароль"
        capacity.setText(editing.capacityKwh.toString())
        minSoc.setText(editing.minSocPercent.toString())
        if (editing.server == SunlineApi.SERVER_2) server2.isChecked = true else server1.isChecked = true
        delete.visibility = if (isNew) View.GONE else View.VISIBLE
        deleteCloud.visibility = if (isNew || !editing.isConfigured) View.GONE else View.VISIBLE
        showDevices(emptyList(), null)
        status.text = if (isNew) "Новий акаунт: введіть логін і пароль Sunline та натисніть «Зберегти»."
        else prefs.snapshot(editing.id)?.let { it.debug.ifEmpty { it.error ?: "" } } ?: ""
        fillAccountSpinner()
    }

    private fun fillAccountSpinner() {
        val list = prefs.accounts
        val names = list.map { it.label } + (if (isNew) "➕ ${editing.label} (новий)" else "➕ Додати акаунт")
        accountSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        val i = list.indexOfFirst { it.id == editing.id }
        accountSpinner.setSelection(if (i >= 0) i else list.size, false)
    }

    private fun showDevices(list: List<SunlineApi.Device>, selected: String?) {
        devices = list
        deviceSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            list.map { "${it.name} (${it.id})" }.ifEmpty { listOf("— з'явиться після «Зберегти»") }
        )
        if (list.isNotEmpty()) deviceSpinner.setSelection(list.indexOfFirst { it.id == selected }.coerceAtLeast(0))
    }

    private fun defaultLabel(): String {
        val n = prefs.accounts.size + if (isNew) 1 else 0
        return if (n <= 1) "Дім" else "Інвертор $n"
    }

    private fun restartLive() {
        if (LiveService.running) LiveService.stop(this) // restart with the new settings
        runCatching { LiveService.sync(this) }
            .onFailure { status.append("\n\nНе вдалося запустити режим наживо: ${it.message}") }
    }

    private fun updateBatteryButton(b: Button) {
        val pm = getSystemService(PowerManager::class.java)
        b.text = if (pm.isIgnoringBatteryOptimizations(packageName)) "✓ Роботу у фоні дозволено"
        else "Дозволити роботу у фоні (без економії заряду)"
    }

    companion object {
        val POLL_OPTIONS = listOf(1, 3, 5, 10)
        private const val DELETE_WORD = "ВИДАЛИТИ"
        const val PRIVACY_URL = "https://antonzinkovskiy.github.io/FanSun/privacy/"
        const val EXTRA_NEW = "new_account"
    }
}
