package com.kurogane.dividend.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Reconciles opt-in work after reboot or replacement, including skipped app releases. */
class NotificationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = NotificationStore(context).settings()
        NotificationScheduler.sync(context, settings)
        // Package replacement reconciles work names without incurring another
        // provider request. Boot retains its existing opt-in refresh behavior.
        if (action == Intent.ACTION_BOOT_COMPLETED) {
            if (settings.dividendChangeEnabled) NotificationScheduler.enqueueDividendChangeRefresh(context)
            if (settings.dividendEnabled) NotificationScheduler.enqueueDividendRightsRefresh(context)
        }
    }
}
