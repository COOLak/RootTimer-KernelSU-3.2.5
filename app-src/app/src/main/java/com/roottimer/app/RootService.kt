package com.roottimer.app

import android.content.Context
import android.os.Process
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Shizuku shell service for the verified S24 Ultra late-load chain. */
class RootService(private val context: Context) : IRootService.Stub() {
    private val running = AtomicBoolean(false)

    override fun isReady(): Boolean = Process.myUid() == 2000 || Process.myUid() == 0

    override fun isRooted(): Boolean = moduleLive()

    override fun destroy() {}

    override fun runExploit(callback: IRootCallback?) {
        if (callback == null) return
        if (!running.compareAndSet(false, true)) {
            callback.onLog("error: another run is already in progress")
            callback.onComplete(1, false)
            return
        }
        Thread({
            val code = try {
                runChain(callback)
            } catch (error: Exception) {
                callback.onLog("error: ${error.message}")
                1
            }
            runCatching { callback.onComplete(code, code == 0 && moduleLive()) }
            running.set(false)
        }, "samtimer-runner").start()
    }

    private fun moduleLive(): Boolean = try {
        File("/proc/modules").useLines { lines ->
            lines.any { it.startsWith("kernelsu ") }
        }
    } catch (_: Exception) {
        false
    }

    private fun stageAsset(name: String, destination: File): Boolean = try {
        destination.parentFile?.mkdirs()
        if (destination.exists()) destination.delete()
        context.assets.open(name).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        destination.setReadable(true, false)
        destination.setExecutable(true, false)
    } catch (_: Exception) {
        false
    }

    @Throws(IOException::class)
    private fun runChain(callback: IRootCallback): Int {
        val uid = Process.myUid()
        if (uid != 2000 && uid != 0) {
            callback.onLog("error: not running as shell/root (uid=$uid)")
            return 1
        }
        callback.onLog("shell context ok (uid=$uid)")
        if (moduleLive()) {
            callback.onLog("KernelSU module already live")
            return 0
        }
        val timer = File(context.applicationInfo.nativeLibraryDir, "libtimer.so")
        if (!timer.isFile) {
            callback.onLog("error: exploit binary missing: ${timer.absolutePath}")
            return 1
        }
        val work = File(WORK_DIR)
        if (!work.isDirectory && !work.mkdirs()) {
            callback.onLog("error: cannot create $WORK_DIR")
            return 1
        }
        val staged = stageAsset(ASSET_UHEXEC, File(work, ASSET_UHEXEC)) &&
            stageAsset(ASSET_ACTION, File(work, ASSET_ACTION)) &&
            stageAsset(ASSET_KSUD, File(KSUD_PATH)) &&
            stageAsset(ASSET_KSUD, File(KSUD_STAGE_PATH))
        if (!staged) {
            callback.onLog("error: failed to stage embedded files")
            return 1
        }
        callback.onLog("verified KernelSU payload staged")
        runCatching { File(TRACE_BUF).writeText("65536\n") }
        callback.onLog("starting exploit (umhpipe)...")
        val process = ProcessBuilder(timer.absolutePath, "umhpipe")
            .directory(work)
            .redirectErrorStream(true)
            .start()
        Thread({
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> runCatching { callback.onLog(line) } }
                }
            }
        }, "samtimer-tail").apply {
            isDaemon = true
            start()
        }

        // Never SIGKILL the exploit: a failed plant may own reclaimed kernel pages.
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(90)
        while (System.currentTimeMillis() < deadline) {
            if (moduleLive()) {
                callback.onLog("KERNELSU_LIVE")
                callback.onLog("success; exploit left parked (do not force-stop)")
                return 0
            }
            Thread.sleep(250)
        }
        callback.onLog("error: KernelSU did not appear within 90s (exploit left parked)")
        return 4
    }

    companion object {
        private const val ASSET_ACTION = "umh_action.sh"
        private const val ASSET_KSUD = "ksud-s25u-kdp"
        private const val ASSET_UHEXEC = "uhexec"
        private const val WORK_DIR = "/data/local/tmp/w"
        private const val KSUD_PATH = "/data/local/tmp/ksud-s25u-kdp"
        private const val KSUD_STAGE_PATH = "/data/local/tmp/.ksud-stage"
        private const val TRACE_BUF = "/sys/kernel/tracing/buffer_size_kb"
    }
}
