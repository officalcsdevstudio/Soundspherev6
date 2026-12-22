package com.soundsphere.eq

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

private val AMB = Color.parseColor("#FFB23D")
private val MUT = Color.parseColor("#A3ACD0")
private val LINE = Color.parseColor("#2B3354")
private val FG = Color.parseColor("#EEF1FB")
private val GREEN = Color.parseColor("#7FD6B4")

/** The big round power button: cool steel when off, warm amber glow when on. */
private class Knob(c: Context) : View(c) {
    private var glow = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        addUpdateListener { glow = it.animatedValue as Float; invalidate() }
    }
    var on = false
        set(v) {
            if (field == v) return
            field = v
            if (v) pulse.start() else { pulse.cancel(); glow = 0f }
            invalidate()
        }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (on) pulse.start() }
    override fun onDetachedFromWindow() { pulse.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = width / 2f * 0.8f
        if (on) {
            p.shader = RadialGradient(
                cx, cy, width / 2f,
                intArrayOf(Color.argb((70 + 60 * glow).toInt(), 255, 178, 61), Color.TRANSPARENT), null, Shader.TileMode.CLAMP
            )
            cv.drawCircle(cx, cy, width / 2f, p)
        }
        p.shader = SweepGradient(
            cx, cy,
            if (on) intArrayOf(0xFFFFD27A.toInt(), 0xFFE8870F.toInt(), 0xFFFFD27A.toInt(), 0xFFE8870F.toInt(), 0xFFFFD27A.toInt())
            else intArrayOf(0xFF4A5378.toInt(), 0xFF262D4B.toInt(), 0xFF4A5378.toInt(), 0xFF262D4B.toInt(), 0xFF4A5378.toInt()),
            floatArrayOf(0f, .25f, .5f, .75f, 1f)
        )
        cv.drawCircle(cx, cy, r, p)
        p.shader = RadialGradient(cx, cy - r * .3f, r, 0xFF1F2742.toInt(), 0xFF0D1122.toInt(), Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r * .86f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * .09f
        p.strokeCap = Paint.Cap.ROUND
        p.color = if (on) AMB else 0xFF8F99C2.toInt()
        val ir = r * .36f
        val dy = r * .04f
        cv.drawArc(RectF(cx - ir, cy - ir + dy, cx + ir, cy + ir + dy), -60f, 300f, false, p)
        cv.drawLine(cx, cy - ir * 1.15f, cx, cy - ir * .1f, p)
        p.style = Paint.Style.FILL
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(.96f).scaleY(.96f).setDuration(90).start()
            MotionEvent.ACTION_UP -> { animate().scaleX(1f).scaleY(1f).setDuration(140).start(); performClick() }
            MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(140).start()
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}

/** Little level bars; they move with the real output level while the amplifier runs. */
private class Meter(c: Context) : View(c) {
    var level = 0f
    var live = false
        set(v) { if (field == v) return; field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = floatArrayOf(.35f, .55f, .8f, .5f, .95f, .65f, 1f, .6f, .9f, .45f, .8f, 1f, .55f, .7f, .35f)

    override fun onDraw(cv: Canvas) {
        val n = shape.size
        val h = height.toFloat()
        val bw = h * .17f
        val gap = (width - n * bw) / (n - 1)
        val t = System.nanoTime() / 1e9
        p.color = if (live) AMB else LINE
        for (i in 0 until n) {
            val wob = if (live) (.75 + .25 * Math.sin(t * 6 + i * 1.7)).toFloat() else 1f
            val bh = if (live) h * .18f + h * .82f * level.coerceIn(0f, 1f) * shape[i] * wob else bw
            val x = i * (bw + gap)
            cv.drawRoundRect(x, h - bh, x + bw, h, bw / 2, bw / 2, p)
        }
        if (live) postInvalidateOnAnimation()
    }
}

/** Small line icons: 0 sound wave, 1 bolt, 2 sliders, 3 check in a circle. */
private class Icon(c: Context, val kind: Int, var color: Int) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(cv: Canvas) {
        val s = width / 24f
        p.color = color
        p.strokeWidth = 1.8f * s
        val a = Path()
        when (kind) {
            0 -> {
                a.moveTo(3 * s, 12 * s); a.lineTo(6 * s, 12 * s); a.lineTo(8 * s, 7 * s); a.lineTo(11 * s, 17 * s)
                a.lineTo(14 * s, 9 * s); a.lineTo(16 * s, 12 * s); a.lineTo(21 * s, 12 * s)
            }
            1 -> {
                a.moveTo(13 * s, 3 * s); a.lineTo(5 * s, 14 * s); a.lineTo(11 * s, 14 * s)
                a.lineTo(10 * s, 21 * s); a.lineTo(18 * s, 10 * s); a.lineTo(12 * s, 10 * s); a.close()
            }
            2 -> {
                a.moveTo(4 * s, 7 * s); a.lineTo(14 * s, 7 * s); a.moveTo(18 * s, 7 * s); a.lineTo(20 * s, 7 * s)
                a.moveTo(4 * s, 17 * s); a.lineTo(6 * s, 17 * s); a.moveTo(10 * s, 17 * s); a.lineTo(20 * s, 17 * s)
                a.addCircle(16 * s, 7 * s, 2 * s, Path.Direction.CW)
                a.addCircle(8 * s, 17 * s, 2 * s, Path.Direction.CW)
            }
            else -> {
                a.addCircle(12 * s, 12 * s, 9 * s, Path.Direction.CW)
                a.moveTo(7.5f * s, 12.5f * s); a.lineTo(11 * s, 16 * s); a.lineTo(16.5f * s, 8.5f * s)
            }
        }
        cv.drawPath(a, p)
    }
}

/** Selection dot on the engine cards. */
private class Badge(c: Context) : View(c) {
    var sel = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(cv: Canvas) {
        val r = width / 2f
        if (sel) {
            p.style = Paint.Style.FILL
            p.color = AMB
            cv.drawCircle(r, r, r, p)
            p.style = Paint.Style.STROKE
            p.color = 0xFF1B1300.toInt()
            p.strokeWidth = width * .12f
            p.strokeCap = Paint.Cap.ROUND
            p.strokeJoin = Paint.Join.ROUND
            val a = Path()
            a.moveTo(r * .55f, r * 1.05f); a.lineTo(r * .88f, r * 1.38f); a.lineTo(r * 1.5f, r * .68f)
            cv.drawPath(a, p)
        } else {
            val w = width * .08f
            p.style = Paint.Style.STROKE
            p.color = 0xFF4A5378.toInt()
            p.strokeWidth = w * 1.6f
            cv.drawCircle(r, r, r - w, p)
        }
    }
}

/** The simple client screen: one power button, Basic or Advanced, everything else is automatic. */
class MainActivity : Activity() {
    private lateinit var sp: SharedPreferences
    private lateinit var knob: Knob
    private lateinit var meter: Meter
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private val cards = ArrayList<LinearLayout>()
    private val icons = ArrayList<Icon>()
    private val badges = ArrayList<Badge>()
    private val h = Handler(Looper.getMainLooper())
    private var engine = 1
    private var pending = false
    private var pendingSince = 0L
    private var failMsg: String? = null
    private lateinit var updTv: TextView
    private var upd: UpdateInfo? = null
    private var updBusy = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun tv(s: CharSequence, size: Float, col: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(col)
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    private fun card(idx: Int, title: String, sub: String, kind: Int): LinearLayout {
        val ic = Icon(this, kind, MUT)
        val bd = Badge(this)
        icons.add(ic)
        badges.add(bd)
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(ic, LinearLayout.LayoutParams(dp(24), dp(24)))
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(bd, LinearLayout.LayoutParams(dp(20), dp(20)))
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            minimumHeight = dp(104)
            isClickable = true
            addView(top)
            addView(tv(title, 18f, FG, true).apply { setPadding(0, dp(14), 0, dp(2)) })
            addView(tv(sub, 13.5f, MUT))
            setOnClickListener { pickEngine(idx) }
        }
        cards.add(c)
        return c
    }

    private fun styleCards() {
        for (i in 0..1) {
            val sel = engine == i
            cards[i].background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (sel) 0x1AFFB23D else 0xFF151A2C.toInt())
                setStroke(dp(2), if (sel) AMB else LINE)
            }
            icons[i].color = if (sel) AMB else MUT
            icons[i].invalidate()
            badges[i].sel = sel
        }
    }

    private fun pickEngine(i: Int) {
        if (engine == i) return
        engine = i
        sp.edit().putInt("engine", i).apply()
        if (FxService.instance != null) stopService(Intent(this, FxService::class.java))
        pending = false
        failMsg = null
        styleCards()
        refreshUi()
    }

    // ---------------- start / stop ----------------
    private fun onPower() {
        failMsg = null
        if (FxService.instance != null) {
            stopService(Intent(this, FxService::class.java))
            pending = false
        } else {
            pending = true
            pendingSince = System.currentTimeMillis()
            if (engine == 1) startAdvanced() else startForegroundService(Intent(this, FxService::class.java))
        }
        refreshUi()
    }

    private fun startAdvanced() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 7)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 2) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startAdvanced()
            else { pending = false; failMsg = "Advanced needs the microphone permission. Please allow it and try again."; refreshUi() }
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 7) {
            if (resultCode == RESULT_OK && data != null) {
                startForegroundService(Intent(this, FxService::class.java).putExtra("code", resultCode).putExtra("data", data))
            } else {
                pending = false
                failMsg = "Advanced needs the audio-capture permission (only sound is captured). Please allow it and try again."
                refreshUi()
            }
        }
    }

    private fun openSite() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.csdevstudio.com"))) } catch (e: Throwable) {}
    }

    // ---------------- screen state ----------------
    private fun refreshUi() {
        val s = FxService.instance
        val up = s != null
        val adv = s?.power == true
        if (up && (adv || engine == 0)) pending = false
        if (pending && System.currentTimeMillis() - pendingSince > 7000) {
            pending = false
            failMsg = sp.getString("err", null) ?: "Could not start. Please try again."
        }
        knob.on = up
        meter.live = up
        meter.level = if (adv) (s?.lvOut ?: 0) / 100f else .45f
        when {
            failMsg != null -> { titleTv.text = "Couldn't start"; subTv.text = failMsg ?: "" }
            pending -> { titleTv.text = "Starting…"; subTv.text = "Setting things up for you" }
            up -> {
                titleTv.text = "Amplifier is on"
                subTv.text = if (adv) "Advanced is on and tuned automatically. If your music was already playing, pause and play it once." else if (sp.getInt("advBad", 0) == 1) "Advanced mode is not supported on this phone, so Basic is on." else "Basic engine is running."
            }
            else -> { titleTv.text = "Amplifier is off"; subTv.text = "Tap the button to turn it on" }
        }
        titleTv.setTextColor(if (up && !pending && failMsg == null) 0xFFFFD27A.toInt() else FG)
    }

    private val ui = object : Runnable {
        override fun run() { refreshUi(); h.postDelayed(this, 250) }
    }

    override fun onResume() {
        super.onResume()
        h.post(ui)
        if (sp.getString("updErr", null) != null) {
            sp.edit().remove("updErr").apply()
            updTv.text = "Update was not installed. Tap to retry"
        }
    }
    override fun onPause() { super.onPause(); h.removeCallbacks(ui) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        sp = getSharedPreferences("fx", MODE_PRIVATE)
        Defaults.ensure(sp)
        engine = sp.getInt("engine", 1)
        Updater.cleanup(this)
        window.statusBarColor = 0xFF131829.toInt()
        window.navigationBarColor = 0xFF0B0E18.toInt()
        window.decorView.setBackgroundColor(0xFF0B0E18.toInt())
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(8))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF131829.toInt(), 0xFF0B0E18.toInt()))
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        // header: name + settings button
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(tv("SoundSphere", 22f, FG, true), LinearLayout.LayoutParams(0, wrap, 1f))
        val gear = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Studio settings"
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF151A2C.toInt()); setStroke(dp(1), LINE) }
            addView(Icon(this@MainActivity, 2, MUT), LinearLayout.LayoutParams(dp(22), dp(22)))
            setOnClickListener { startActivity(Intent(this@MainActivity, StudioActivity::class.java)) }
        }
        header.addView(gear, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(header, LinearLayout.LayoutParams(match, dp(44)))

        // hero: power button, status text, level bars
        val hero = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        root.addView(hero, LinearLayout.LayoutParams(match, 0, 1f))
        knob = Knob(this)
        knob.contentDescription = "Power button"
        knob.setOnClickListener { onPower() }
        hero.addView(knob, LinearLayout.LayoutParams(dp(280), dp(280)))
        titleTv = tv("", 28f, FG, true).apply { gravity = Gravity.CENTER }
        subTv = tv("", 16f, MUT).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), 0) }
        hero.addView(titleTv, LinearLayout.LayoutParams(match, wrap))
        hero.addView(subTv, LinearLayout.LayoutParams(match, wrap))
        meter = Meter(this)
        hero.addView(meter, LinearLayout.LayoutParams(dp(220), dp(36)).apply { topMargin = dp(20); bottomMargin = dp(8) })

        // engine choice
        root.addView(tv("Engine", 15f, MUT, true), LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(8); bottomMargin = dp(10) })
        val row = LinearLayout(this)
        row.addView(card(0, "Basic", "Light and simple", 0), LinearLayout.LayoutParams(0, wrap, 1f).apply { rightMargin = dp(6) })
        row.addView(card(1, "Advanced", "Power amplifier", 1), LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = dp(6) })
        root.addView(row, LinearLayout.LayoutParams(match, wrap))
        styleCards()

        val auto = LinearLayout(this).apply { gravity = Gravity.TOP }
        auto.addView(Icon(this, 3, GREEN), LinearLayout.LayoutParams(dp(18), dp(18)).apply { topMargin = dp(2); rightMargin = dp(10) })
        auto.addView(
            tv("Auto setup is on. SoundSphere finds your music app and sets everything up for you.", 13.5f, MUT),
            LinearLayout.LayoutParams(0, wrap, 1f)
        )
        root.addView(auto, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(14) })

        // version + check for update
        val upRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        upRow.addView(tv("Version " + Updater.current(), 13f, MUT))
        updTv = tv("Check for update", 13f, AMB, true).apply {
            setPadding(dp(16), dp(12), dp(4), dp(12))
            setOnClickListener { onUpdateTap() }
        }
        upRow.addView(updTv)
        root.addView(upRow, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) })

        // footer link
        val full = "Powered by CS Dev Studio"
        val at = full.indexOf("CS Dev Studio")
        val ss = SpannableString(full)
        ss.setSpan(ForegroundColorSpan(AMB), at, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ss.setSpan(UnderlineSpan(), at, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ss.setSpan(StyleSpan(Typeface.BOLD), at, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val foot = tv(ss, 14f, MUT).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setOnClickListener { openSite() }
        }
        root.addView(foot, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(2) })
        autoCheck()
    }

    // ---------------- updates (from the latest GitHub release) ----------------
    /** Quiet check when the app opens (at most every 12 hours); only marks the link if something newer exists. */
    private fun autoCheck() {
        if (System.currentTimeMillis() - sp.getLong("updAt", 0L) < 12 * 3600 * 1000L) return
        Updater.check { info, _ ->
            if (info != null) {
                sp.edit().putLong("updAt", System.currentTimeMillis()).apply()
                if (Updater.newer(info.version, Updater.current())) { upd = info; updTv.text = "Update ${info.version} available" }
            }
        }
    }

    private fun onUpdateTap() {
        if (updBusy) return
        val u = upd
        if (u != null && Updater.newer(u.version, Updater.current())) { askInstall(u); return }
        updBusy = true
        updTv.text = "Checking…"
        Updater.check { info, err ->
            updBusy = false
            if (info != null) sp.edit().putLong("updAt", System.currentTimeMillis()).apply()
            when {
                err != null -> updTv.text = if (err.contains("404")) "No update published yet" else "Could not check. Tap to retry"
                info != null && Updater.newer(info.version, Updater.current()) -> {
                    upd = info
                    updTv.text = "Update ${info.version} available"
                    askInstall(info)
                }
                else -> { upd = null; updTv.text = "You have the latest version" }
            }
        }
    }

    private fun askInstall(u: UpdateInfo) {
        AlertDialog.Builder(this)
            .setTitle("Update available")
            .setMessage("Version ${u.version}\n\n" + u.notes.trim().take(400))
            .setPositiveButton("Update now") { _, _ -> startUpdate(u) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun startUpdate(u: UpdateInfo) {
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Allow updates")
                .setMessage("To install updates, allow SoundSphere to install apps. Turn the switch on in the next screen, then come back and tap Check for update.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val url = u.apkUrl
        if (url == null) { updTv.text = "Update is still being prepared. Try again in a few minutes"; return }
        val f = File(cacheDir, "updates/update.apk")
        if (f.exists() && sp.getString("updVer", "") == u.version) { finishInstall(f); return }
        updBusy = true
        updTv.text = "Downloading 0%"
        Updater.download(this, url, { p -> updTv.text = "Downloading $p%" }) { file, err ->
            updBusy = false
            if (file == null || err != null) updTv.text = "Download failed. Tap to retry"
            else { sp.edit().putString("updVer", u.version).apply(); finishInstall(file) }
        }
    }

    private fun finishInstall(f: File) {
        updTv.text = "Opening installer…"
        if (Updater.install(this, f) != null) updTv.text = "Install failed. Tap to retry"
    }
}
