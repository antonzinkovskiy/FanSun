package ua.sunline.widget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

/**
 * Creates a new account in the Sunline cloud, the same way the original
 * app's sign-up screen does, then adds it to FanSun.
 */
class RegisterActivity : Activity() {

    private lateinit var content: LinearLayout
    private lateinit var username: EditText
    private lateinit var email: EditText
    private lateinit var password: EditText
    private lateinit var repeat: EditText
    private lateinit var server2: RadioButton
    private lateinit var status: TextView
    private lateinit var submit: TextView
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.window(this, Ui.BG, darkBg = false)
        content = Ui.vbox(this, 12)
        setContentView(Ui.screen(this, Ui.padded(this, content), null))
        showForm()
    }

    private fun field(hint: String, type: Int): EditText = EditText(this).apply {
        this.hint = hint
        inputType = type
        setSingleLine()
        typeface = android.graphics.Typeface.DEFAULT
        textSize = 16f
        background = Ui.rounded(context, Ui.CARD, 14, Ui.LINE)
        setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
        minHeight = Ui.dp(context, 52)
    }

    private fun showForm() {
        val c = this
        content.removeAllViews()
        content.addView(Ui.hbox(c, 10).apply {
            addView(Ui.iconButton(c, R.drawable.ic_back, "Назад", Ui.CARD, Ui.TEXT) { finish() })
            addView(Ui.text(c, "Новий акаунт Sunline", 22, bold = true), Ui.weight())
        })
        content.addView(Ui.text(c, "Акаунт створюється в хмарі Sunline, як в оригінальному застосунку. Ним можна буде входити і там, і тут.", 14, Ui.MUTED))

        username = field("Логін (не email)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        email = field("Email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        password = field("Пароль (від 6 символів)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        repeat = field("Повторіть пароль", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        for (f in listOf(username, email, password, repeat)) content.addView(f, Ui.matchWidth())

        content.addView(Ui.text(c, "Сервер", 14, Ui.MUTED))
        val group = RadioGroup(c)
        val s1 = RadioButton(c).apply { text = "Сервер 1"; id = android.view.View.generateViewId(); isChecked = true; minHeight = Ui.dp(c, 44) }
        server2 = RadioButton(c).apply { text = "Сервер 2"; id = android.view.View.generateViewId(); minHeight = Ui.dp(c, 44) }
        group.addView(s1); group.addView(server2)
        content.addView(group)

        submit = Ui.button(c, "Зареєструватися", Ui.GRID, Ui.CARD) { submit() }
        content.addView(submit, Ui.matchWidth())
        status = Ui.text(c, "", 14, Ui.RED_DARK)
        content.addView(status)
        content.addView(Ui.text(c, "Вже є акаунт?  Увійти", 15, Ui.GRID_DARK, bold = true).apply {
            minHeight = Ui.dp(c, 44)
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                startActivity(Intent(c, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_NEW, true))
                finish()
            }
        })
        content.addView(Ui.text(c, "Пароль не зберігається: FanSun тримає лише його хеш, як і оригінальний застосунок. Зв'язок із сервером Sunline не шифрується (так працює їхній сервер).", 12, Ui.MUTED))
    }

    private fun submit() {
        if (busy) return
        val u = username.text.toString().trim()
        val e = email.text.toString().trim()
        val p = password.text.toString()
        val r = repeat.text.toString()
        SunlineApi.validateRegistration(u, e, p, r)?.let { status.text = it; return }
        val server = if (server2.isChecked) SunlineApi.SERVER_2 else SunlineApi.SERVER_1
        val md5 = SunlineApi.md5(p)
        busy = true
        submit.isEnabled = false
        submit.alpha = 0.6f
        status.setTextColor(Ui.MUTED)
        status.text = "Реєстрація…"
        Thread {
            val api = SunlineApi(server)
            val result = runCatching {
                api.register(u, md5, e)
                val login = runCatching { api.login(u, md5) }.getOrNull()
                val prefs = Prefs(this)
                val n = prefs.accounts.size
                val a = Account(
                    id = Account.newId(),
                    label = if (n == 0) "Дім" else "Інвертор ${n + 1}",
                    server = server,
                    account = u,
                    passwordMd5 = md5,
                    token = login?.token ?: "",
                    nickName = login?.nickName ?: "",
                )
                prefs.saveAccount(a)
                prefs.selectedAccountId = a.id
                a
            }
            runOnUiThread {
                busy = false
                submit.isEnabled = true
                submit.alpha = 1f
                result.onSuccess { showDone(it) }.onFailure {
                    status.setTextColor(Ui.RED_DARK)
                    status.text = "Не вдалося зареєструватися: ${it.message}"
                }
            }
        }.start()
    }

    private fun showDone(a: Account) {
        val c = this
        content.removeAllViews()
        content.addView(Ui.card(c, padDp = 20, gapDp = 12).apply {
            addView(Ui.text(c, "Акаунт створено ✓", 22, Ui.BAT_DARK, bold = true))
            addView(Ui.text(c, "Логін: ${a.account}", 16))
            addView(Ui.text(c, "Тепер до акаунта треба прив'язати інвертор:", 15, Ui.MUTED))
            addView(Ui.text(c, "1. Якщо Wi-Fi модуль ще не підключено до домашньої мережі, зробіть це в оригінальному застосунку Sunline (FanSun цього не вміє).\n2. Прив'яжіть інвертор за ID модуля в налаштуваннях FanSun або в застосунку Sunline.", 15))
            addView(Ui.button(c, "Прив'язати інвертор", Ui.GRID, Ui.CARD) {
                startActivity(Intent(c, SettingsActivity::class.java).putExtra(MainActivity.EXTRA_ACCOUNT, a.id))
                finish()
            }, Ui.matchWidth())
            addView(Ui.button(c, "До списку станцій", Ui.GRID_BG, Ui.GRID_DARK) {
                startActivity(Intent(c, StationsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                finish()
            }, Ui.matchWidth())
        }, Ui.matchWidth())
    }
}
