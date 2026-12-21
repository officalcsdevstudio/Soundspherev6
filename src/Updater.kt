package com.soundsphere.eq

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** What the newest GitHub release offers. */
class UpdateInfo(val version: String, val apkUrl: String?, val notes: String)

/** Reads the latest GitHub release of this app's repository, downloads its APK and hands it to the system installer. */
object Updater {
    private fun nums(v: String) = Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    /** True when version a is newer than version b (compares the numbers: v6.10 is newer than 6.9). */
    fun newer(a: String, b: String): Boolean {
        val x = nums(a)
        val y = nums(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    fun current(): String = BuildConfig.VERSION_NAME

    /** Asks GitHub for the latest release. done(info, error) runs on the main thread. */
    fun check(done: (UpdateInfo?, String?) -> Unit) {
        Thread {
            var info: UpdateInfo? = null
            var err: String? = null
            try {
                if (BuildConfig.REPO.isBlank()) throw IllegalStateException("Updates are not set up in this build")
                val c = URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                if (c.responseCode != 200) throw IllegalStateException("Update server answered ${c.responseCode}")
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                var url: String? = null
                val assets = j.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val o = assets.getJSONObject(i)
                    if (o.optString("name").endsWith(".apk", true)) { url = o.getString("browser_download_url"); break }
                }
                info = UpdateInfo(j.optString("tag_name"), url, j.optString("body"))
            } catch (e: Throwable) {
                err = e.message ?: e.javaClass.simpleName
            }
            Handler(Looper.getMainLooper()).post { done(info, err) }
        }.start()
    }

    /** Downloads the APK into the app's private cache. progress(0..100) and done(file, error) run on the main thread. */
    fun download(ctx: Context, url: String, progress: (Int) -> Unit, done: (File?, String?) -> Unit) {
        Thread {
            val h = Handler(Looper.getMainLooper())
            var out: File? = null
            var err: String? = null
            try {
                val dir = File(ctx.cacheDir, "updates")
                dir.mkdirs()
                val f = File(dir, "update.apk")
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 30000
                if (c.responseCode != 200) throw IllegalStateException("Download failed (${c.responseCode})")
                val total = c.contentLengthLong
                c.inputStream.use { ins ->
                    f.outputStream().use { os ->
                        val buf = ByteArray(32768)
                        var read = 0L
                        var last = -1
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            read += n
                            if (total > 0) {
                                val p = (read * 100 / total).toInt()
                                if (p != last) { last = p; h.post { progress(p) } }
                            }
                        }
                    }
                }
                out = f
            } catch (e: Throwable) {
                err = e.message ?: e.javaClass.simpleName
            }
            h.post { done(out, err) }
        }.start()
    }

    /** Gives the APK to Android's installer; the system then asks the user to confirm. Returns an error text or null. */
    fun install(ctx: Context, f: File): String? {
        return try {
            val pi = ctx.packageManager.packageInstaller
            val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
            pi.openSession(id).use { s ->
                f.inputStream().use { ins ->
                    s.openWrite("update.apk", 0, f.length()).use { os ->
                        ins.copyTo(os)
                        s.fsync(os)
                    }
                }
                val i = Intent(ctx, UpdateReceiver::class.java)
                val fl = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(PendingIntent.getBroadcast(ctx, id, i, fl).intentSender)
            }
            null
        } catch (e: Throwable) {
            e.message ?: e.javaClass.simpleName
        }
    }

    /** Erases the downloaded update file as soon as it is no longer needed (the new version is already running). */
    fun cleanup(ctx: Context) {
        val sp = ctx.getSharedPreferences("fx", Context.MODE_PRIVATE)
        val pending = sp.getString("updVer", null)
        if (pending == null || !newer(pending, current())) {
            File(ctx.cacheDir, "updates").deleteRecursively()
            sp.edit().remove("updVer").apply()
        }
    }
}

/** Receives the installer's answer and opens the "install this update?" screen. */
class UpdateReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(c: Context, i: Intent) {
        val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val go = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(go)
        } else if (st != PackageInstaller.STATUS_SUCCESS) {
            c.getSharedPreferences("fx", Context.MODE_PRIVATE).edit()
                .putString("updErr", i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install failed ($st)").apply()
        }
    }
}
