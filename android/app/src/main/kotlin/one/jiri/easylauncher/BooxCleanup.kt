package one.jiri.easylauncher

import android.app.Activity
import android.content.SharedPreferences
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.provider.Settings
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

/**
 * The firmware keeps the BOOX app in memory after its settings close, and the running app keeps turning
 * the BOOX sleep picture on. Only the shell can stop it. Shizuku may start much later than the launcher,
 * so an unfinished cleanup stays in the store.
 */
class BooxCleanup(private val activity: Activity, private val store: SharedPreferences) :
    Shizuku.OnBinderReceivedListener {
    private var home = false
    private var running = false
    private var visits = 0

    init {
        Shizuku.addBinderReceivedListener(this)
    }

    fun close() {
        Shizuku.removeBinderReceivedListener(this)
    }

    fun after(launch: () -> Unit) {
        val sleepPicture = sleepPicture()
        launch()
        visits++
        val changes = store.edit().remove(ASKED)
        // Until a cleanup succeeds, the switch shows what the BOOX app set, not what the user chose.
        if (!store.contains(BEFORE)) changes.putInt(BEFORE, sleepPicture)
        changes.apply()
    }

    fun setHome(visible: Boolean) {
        home = visible
        run()
    }

    override fun onBinderReceived() = run()

    private fun run() {
        if (!home || running || !store.contains(BEFORE) || !Shizuku.pingBinder()) return
        // Shizuku may stop between any two calls.
        runCatching {
            if (Shizuku.checkSelfPermission() != PERMISSION_GRANTED) return ask()
            val visit = visits
            val turnOff = store.getInt(BEFORE, 1) == 0
            running = true
            thread {
                val done = runCatching { stop() && (!turnOff || turnOffSleepPicture()) }.getOrDefault(false)
                activity.runOnUiThread {
                    running = false
                    if (visit != visits) run() else if (done) store.edit().remove(BEFORE).apply()
                }
            }
        }
    }

    private fun ask() {
        if (store.getBoolean(ASKED, false) || Shizuku.shouldShowRequestPermissionRationale()) return
        store.edit().putBoolean(ASKED, true).apply()
        Shizuku.requestPermission(0)
    }

    private fun stop(): Boolean {
        if (PACKAGES.any { shell("am", "force-stop", it) != 0 }) return false
        repeat(10) {
            if (shell("pidof", *PACKAGES) == NOT_FOUND) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun sleepPicture() =
        runCatching { Settings.Secure.getInt(activity.contentResolver, SLEEP_PICTURE, 1) }.getOrDefault(1)

    private fun turnOffSleepPicture() =
        shell("settings", "put", "secure", SLEEP_PICTURE, "0") == 0 && sleepPicture() == 0

    private fun shell(vararg command: String) =
        IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(command, null, null).waitFor()

    private companion object {
        // The sync app would bring the BOOX app back, and the other way round.
        val PACKAGES = arrayOf("com.onyx", "com.onyx.android.ksync")
        const val SLEEP_PICTURE = "doze_enabled"
        const val BEFORE = "booxSleepPictureBefore"
        const val ASKED = "booxCleanupAsked"
        const val NOT_FOUND = 1
    }
}
