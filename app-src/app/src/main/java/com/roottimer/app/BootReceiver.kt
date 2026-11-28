package com.roottimer.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.WorkManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(Prefs.AUTO_ROOT, false)) return
        try {
            context.startForegroundService(Intent(context, BootRootService::class.java))
            // Remove the fragile delayed job used by earlier releases.
            WorkManager.getInstance(context).cancelUniqueWork(Prefs.AUTO_ROOT)
        } catch (error: Exception) {
            Log.e("RootTimerBoot", "Cannot start the foreground root service", error)
        }
    }
}
