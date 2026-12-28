// Updater.kt - the app's update on the phone: looked for when the screen opens and by a job each JOB_EVERY (also with
// the app closed); found - the open screen's popup, else a notification, once for a version (the user 2026-12-28). It is
// downloaded and given to Android's own installer by the button (Update.kt). Android asks in its own
// window the first time; from Android 12 on not again, once the app has installed itself (as Metrolist does). The APK
// is checked first: this app's package, a later version. UpdateReceiver (not exported): the installer's answers, and
// the app replaced - the server that ran goes on, a notification tells it.
package boombox.phone.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import boombox.phone.Update
import boombox.phone.VER
import boombox.phone.newerVersion
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

object Updater {
    private const val EVERY = 6 * 3600_000L       // (the screen opened again and again: not asked each time)
    private const val JOB_EVERY = 12 * 3600_000L
    private const val JOB = 1
    private const val NOTE = 2                    // (1: the server's)
    private const val CHANNEL = "updates"
    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    private var checked = 0L
    private var file: File? = null   // the downloaded one, not installed yet

    /** The version to be had ("" none), what is going on or went wrong ("" nothing). The main thread's. */
    var version = ""
        private set
    var text = ""
        private set
    var screen: Screen? = null   // (the open one)
    private var offered = ""     // the version the popup told of

    interface Screen {
        fun updateChanged()
        fun offerUpdate(version: String)
    }

    private fun changed() = screen?.updateChanged()

    /** The screen opened: the update found before told, a new one looked for. */
    fun opened(c: Context, s: Screen) {
        screen = s
        c.getSystemService(NotificationManager::class.java).cancel(NOTE)
        val jobs = c.getSystemService(JobScheduler::class.java)
        if (jobs.getPendingJob(JOB) == null) jobs.schedule(JobInfo.Builder(JOB, ComponentName(c, UpdateJob::class.java))
            .setPeriodic(JOB_EVERY).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        changed()
        offer(c)
        check(c, false)
    }

    private fun offer(c: Context) {
        val v = version
        if (v.isEmpty()) return
        val s = screen
        if (s == null) return notify(c, v)
        if (v == offered) return
        offered = v
        s.offerUpdate(v)
    }

    private fun notify(c: Context, v: String) {
        if (prefs(c).getString("told", "") == v) return
        prefs(c).edit().putString("told", v).apply()
        note(c, "Есть новая версия BoomboxCE Phone: $v", "Нажмите, чтобы скачать обновление")
    }

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)

    private fun note(c: Context, title: String, text: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Обновления", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(NOTE, Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build())
    }

    private fun say(t: String) = main.post { text = t; changed() }

    private fun work(what: () -> Unit, trouble: String, done: () -> Unit = {}) {
        if (busy) return done()
        busy = true
        thread(name = "update") {
            try {
                what()
            } catch (e: Exception) {
                Log.w("BoomboxCE", "update: $e")
                say(if (e is Refused) e.message!! else trouble)
            } finally {
                main.post { busy = false; done() }
            }
        }
    }

    private class Refused(text: String) : Exception(text)

    /** by: the button - always, its answer said; else once in EVERY, quietly. done: on the main thread. */
    fun check(c: Context, by: Boolean, done: () -> Unit = {}) {
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        if (!by && now - checked < EVERY) return done()
        if (by) { text = "Проверяю…"; changed() }
        work({
            val v = Update().latest()
            main.post {
                checked = now
                val had = version
                version = v?.takeIf { newerVersion(it, VER) } ?: ""
                if (version != had) file = null
                text = if (by && version.isEmpty()) "У вас последняя версия" else ""
                changed()
                if (by) offered = ""
                offer(app)
            }
        }, if (by) "Не удалось проверить: GitHub не отвечает" else "", done)
    }

    /** The version downloaded (once) and given to Android's installer. */
    fun install(c: Context) {
        val app = c.applicationContext
        val v = version
        work({
            val f = file?.takeIf { it.isFile } ?: File(app.cacheDir, "update.apk").also { to ->
                say("Скачиваю…")
                Update().download(v, to) { p -> say("Скачиваю… $p %") }
            }
            ours(app, f)
            file = f
            say("Устанавливаю… Приложение закроется, это нормально")
            prefs(app).edit().putBoolean("server", ServerService.running).commit()
            hand(app, f)
        }, "Не удалось скачать. Проверьте интернет и нажмите ещё раз")
    }

    private fun ours(c: Context, f: File) {
        val pm = c.packageManager
        val own = pm.getPackageInfo(c.packageName, 0)
        val got = pm.getPackageArchiveInfo(f.path, 0)
        if (got != null && got.packageName == c.packageName && codeOf(got) > codeOf(own)) return
        f.delete()
        throw Refused("Скачанный файл не подошёл. Нажмите ещё раз")
    }

    @Suppress("DEPRECATION")
    private fun codeOf(p: android.content.pm.PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    private fun hand(c: Context, f: File) {
        val pi = c.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            setSize(f.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        })
        try {
            pi.openSession(id).use { s ->
                s.openWrite("app", 0, f.length()).use { o ->
                    f.inputStream().use { it.copyTo(o) }
                    s.fsync(o)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                s.commit(PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java), flags).intentSender)
            }
        } catch (e: IOException) {
            pi.abandonSession(id)
            throw Refused("Не хватает места на телефоне")
        }
    }

    /** This version just put over the old one: the server that ran before starts again. */
    fun replaced(c: Context) {
        val ran = prefs(c).getBoolean("server", false)
        prefs(c).edit().remove("server").apply()
        val on = ran && try {
            c.startForegroundService(Intent(c, ServerService::class.java))
            true
        } catch (e: IllegalStateException) {   // (not let start from the background)
            Log.w("BoomboxCE", "update: $e")
            false
        }
        note(c, "BoomboxCE Phone обновлён до $VER",
            if (on) "Сервер снова работает" else "Нажмите, чтобы открыть и запустить сервер")
    }

    fun answered(c: Context, i: Intent) {
        val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i("BoomboxCE", "update: status $st ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        when (st) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                say("Нажмите «Обновить» в окне Android. Приложение закроется, это нормально")
                c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> say("")
            PackageInstaller.STATUS_FAILURE_ABORTED -> say("Установка отменена")
            PackageInstaller.STATUS_FAILURE_STORAGE -> say("Не хватает места на телефоне")
            else -> say("Android не установил обновление (код $st)")
        }
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        Updater.check(this, false) { jobFinished(p, false) }
        return true
    }

    override fun onStopJob(p: JobParameters) = false   // (the next period's)
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) =
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updater.replaced(c) else Updater.answered(c, i)
}
