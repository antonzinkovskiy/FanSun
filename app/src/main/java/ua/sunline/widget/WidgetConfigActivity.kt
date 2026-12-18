package ua.sunline.widget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle

/**
 * Shown when a widget is added (or reconfigured): picks which account /
 * inverter it shows. With a single account there is nothing to ask.
 */
class WidgetConfigActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        // The widget stays even if the user backs out: it then shows the first account.
        setResult(RESULT_OK, result)

        val prefs = Prefs(this)
        val accounts = prefs.accounts
        when {
            accounts.isEmpty() || !prefs.isConfigured -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                finish()
            }
            accounts.size == 1 -> {
                done(prefs, widgetId, accounts[0].id)
            }
            else -> {
                val current = prefs.widgetAccount(widgetId)
                AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("Який інвертор показувати?")
                    .setSingleChoiceItems(
                        accounts.map { it.label }.toTypedArray(),
                        accounts.indexOfFirst { it.id == current },
                    ) { dialog, which ->
                        dialog.dismiss()
                        done(prefs, widgetId, accounts[which].id)
                    }
                    .setOnCancelListener { done(prefs, widgetId, current ?: accounts[0].id) }
                    .show()
            }
        }
    }

    private fun done(prefs: Prefs, widgetId: Int, accountId: String) {
        prefs.setWidgetAccount(widgetId, accountId)
        SunlineWidget.render(this)
        SunlineWidget.schedulePeriodic(this)
        finish()
    }
}
