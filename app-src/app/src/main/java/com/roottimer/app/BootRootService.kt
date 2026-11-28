package com.roottimer.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps the boot chain alive while the system is reclaiming cached apps. */
class BootRootService : Service() {
    private val started = AtomicBoolean(false)
    private var args: Shizuku.UserServiceArgs? = null

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        startExploit()
    }
    private val binderDead = Shizuku.OnBinderDeadListener {
        Log.e(TAG, "Shizuku died before the root chain completed")
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder?.pingBinder() != true) {
                Log.e(TAG, "RootService binder is unavailable")
                return
            }
            val service = IRootService.Stub.asInterface(binder)
            val callback = object : IRootCallback.Stub() {
                override fun onLog(line: String) {
                    Log.i(TAG, line)
                }

                override fun onComplete(exitCode: Int, ksuLoaded: Boolean) {
                    val live = modulesHasKsu() && ksuLoaded
                    Log.i(TAG, "Auto-root complete: exit=$exitCode loaded=$live")
                    notifyState(if (live) "KernelSU 3.2.5s is active" else "Auto-root failed; network remains gated")
                    if (!live) {
                        getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
                            .edit().putBoolean(Prefs.AUTO_ROOT, false).apply()
                    }
                }
            }
            runCatching { service.runExploit(callback) }
                .onFailure { Log.e(TAG, "Cannot invoke RootService", it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "RootService disconnected")
        }
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "KernelSU boot", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notifyState("Preparing KernelSU 3.2.5s")
        if (modulesHasKsu()) {
            notifyState("KernelSU 3.2.5s is active")
            return START_STICKY
        }
        if (!getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
                .getBoolean(Prefs.AUTO_ROOT, false)
        ) {
            notifyState("Auto-root is disabled")
            return START_NOT_STICKY
        }
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        startExploit()
        return START_STICKY
    }

    private fun startExploit() {
        if (!started.compareAndSet(false, true)) return
        if (!Shizuku.pingBinder()) {
            started.set(false)
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "Shizuku permission is not granted")
            notifyState("Shizuku permission is missing")
            return
        }
        val serviceArgs = Shizuku.UserServiceArgs(
            ComponentName(packageName, RootService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("roottimer")
            .debuggable(false)
            .version(2)
        args = serviceArgs
        notifyState("Loading our KernelSU 3.2.5s")
        runCatching { Shizuku.bindUserService(serviceArgs, connection) }
            .onFailure {
                started.set(false)
                Log.e(TAG, "Cannot bind RootService", it)
            }
    }

    private fun notifyState(text: String) {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("RootTimer")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        // Do not force-stop RootService: the verified exploit may be parked.
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RootTimerBoot"
        private const val CHANNEL = "ksu_boot"
        private const val NOTIFICATION_ID = 32

        private fun modulesHasKsu(): Boolean = try {
            File("/proc/modules").useLines { lines ->
                lines.any { it.startsWith("kernelsu ") }
            }
        } catch (_: Exception) {
            false
        }
    }
}
