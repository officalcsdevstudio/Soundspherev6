package com.soundsphere.eq

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import java.util.UUID

/** Music apps announce their audio session; we use it to silence the original sound (Power) or attach effects (Basic). */
class SessionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val svc = FxService.instance ?: return
        val s = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)
        if (s <= 0) return
        if (i.action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION) {
            svc.note("broadcast open s=$s pkg=${i.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)}")
            svc.attach(s)
        } else svc.release(s)
    }
}

/**
 * Basic engine: Android built-in effects on each music session.
 * Power engine: captures other apps' audio, runs it through Dsp, plays it back, and silences the original.
 */
class FxService : Service() {
    companion object {
        var instance: FxService? = null
        val CUT = floatArrayOf(60f, 120f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 12000f, 20000f)
        val FQ = doubleArrayOf(60.0, 120.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 12000.0, 16000.0)
        val REV = shortArrayOf(
            PresetReverb.PRESET_SMALLROOM, PresetReverb.PRESET_MEDIUMROOM, PresetReverb.PRESET_LARGEROOM,
            PresetReverb.PRESET_MEDIUMHALL, PresetReverb.PRESET_LARGEHALL, PresetReverb.PRESET_LARGEHALL,
            PresetReverb.PRESET_PLATE
        )
    }

    private class Chain(
        val dp: DynamicsProcessing?, val eq: Equalizer?, val bb: BassBoost?, val vz: Virtualizer?, val rv: PresetReverb?
    )

    private val chains = HashMap<Int, Chain>()
    private val scanned = HashSet<Int>()
    private val gone = HashMap<Int, Int>()
    private val rx = SessionReceiver()
    private val h = Handler(Looper.getMainLooper())
    private lateinit var sp: SharedPreferences
    private var ang = 0.0
    private var panned = false
    private var ourSession = -1
    private var lastNote = ""
    private var lastCfg = ""
    private val seenCfg = HashSet<String>()
    private var noMute = 0
    private var autoMute = 1
    private var activeSec = 0
    private var deadSec = 0
    private var sw = 0
    private var fast = false
    private var globalBad = false
    var power = false
        private set
    @Volatile var lvIn = 0
    @Volatile var lvOut = 0
    @Volatile private var run = false
    private var proj: MediaProjection? = null
    private var worker: Thread? = null

    override fun onBind(i: Intent?): IBinder? = null

    /** Short diagnostic log, shown inside the app so problems can be copied and shared. */
    @Synchronized
    fun note(m: String) {
        if (!::sp.isInitialized || m == lastNote) return
        lastNote = m
        val old = (sp.getString("diag", "") ?: "").split("\n").filter { it.isNotEmpty() }
        if (old.contains(m.take(220))) return
        sp.edit().putString("diag", (old + m.take(220)).takeLast(18).joinToString("\n")).apply()
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val code = i?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = i?.getParcelableExtra<Intent>("data")
        val wantPower = code != 0 && data != null

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("fx", "SoundSphere", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "fx")
            .setContentTitle("SoundSphere is on")
            .setContentText(if (wantPower) "Power engine is running" else "Effects are applied to your music")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .build()
        val type = if (wantPower) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        startForeground(1, n, type)

        if (instance == null) {
            instance = this
            sp = getSharedPreferences("fx", MODE_PRIVATE)
            sp.edit().remove("diag").apply()
            val f = IntentFilter(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            f.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, f, Context.RECEIVER_EXPORTED) else registerReceiver(rx, f)
            note("Android ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL}")
            try {
                val t = AudioEffect.queryEffects()?.map { it.type } ?: emptyList()
                val dpType = UUID.fromString("7261676f-6d75-7369-6364-28e2fd3ac39e")
                note(
                    "phone supports: DynamicsProcessing=${t.contains(dpType)} Equalizer=${t.contains(AudioEffect.EFFECT_TYPE_EQUALIZER)} " +
                        "Bass=${t.contains(AudioEffect.EFFECT_TYPE_BASS_BOOST)} Virtualizer=${t.contains(AudioEffect.EFFECT_TYPE_VIRTUALIZER)} " +
                        "Reverb=${t.contains(AudioEffect.EFFECT_TYPE_PRESET_REVERB)}"
                )
            } catch (e: Throwable) { note("queryEffects: $e") }
            h.post(tick)
            h.post(scanR)
        }
        if (wasModeChange(wantPower)) { for (s in chains.keys.toList()) release(s); scanned.clear() }
        if (code != 0 && data != null) startPower(code, data) else if (power) stopPower()
        refresh()
        return START_STICKY
    }

    private fun wasModeChange(wantPower: Boolean) = wantPower != power

    // ---------------- Power engine ----------------
    private fun startPower(code: Int, data: Intent) {
        stopPower()
        panned = false
        sp.edit().remove("err").apply()
        try {
            val am = getSystemService(AudioManager::class.java)
            val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
            val fpb = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 256
            val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { if (power) stopSelf() }
            }, h)
            val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid())
                .build()
            val inFmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            val outFmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val minIn = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val minOut = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(inFmt)
                .setBufferSizeInBytes(maxOf(32768, minIn * 2)).build()
            val trk = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
                )
                .setAudioFormat(outFmt)
                .setBufferSizeInBytes(maxOf(minOut, fpb * 16))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            ourSession = trk.audioSessionId
            fast = trk.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
            autoMute = 3; activeSec = 0; deadSec = 0; sw = 0; globalBad = false; noMute = 0
            sp.edit().remove("advBad").apply()
            note("mute plan: auto = app sessions + global mix (fastTrack=$fast)")
            note("capture ok: rate=$sr burst=$fpb fastTrack=${trk.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY} ourSession=$ourSession")
            proj = mp
            power = true
            run = true
            worker = Thread { loop(rec, trk, sr) }.also { it.start() }
        } catch (e: Throwable) {
            sp.edit().putString("err", e.toString()).apply()
            power = false
            try { proj?.stop() } catch (x: Throwable) {}
            proj = null
        }
    }

    private fun loop(rec: AudioRecord, trk: AudioTrack, sr: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            val dsp = Dsp(sp, sr)
            val a = ShortArray(2048)
            val b = ShortArray(2048)
            rec.startRecording()
            trk.play()
            while (run) {
                val n = rec.read(a, 0, a.size)
                if (n < 0) break
                if (n > 0) {
                    dsp.process(a, b, n)
                    var pi = 0
                    var po = 0
                    for (k in 0 until n) {
                        val x = Math.abs(a[k].toInt()); if (x > pi) pi = x
                        val y = Math.abs(b[k].toInt()); if (y > po) po = y
                    }
                    lvIn = maxOf(pi * 100 / 32768, lvIn * 9 / 10)
                    lvOut = maxOf(po * 100 / 32768, lvOut * 9 / 10)
                    trk.write(b, 0, n)
                }
            }
        } catch (e: Throwable) {
            sp.edit().putString("err", e.toString()).apply()
        }
        try { rec.stop() } catch (e: Throwable) {}
        rec.release()
        try { trk.stop() } catch (e: Throwable) {}
        trk.release()
    }

    private fun stopPower() {
        power = false
        run = false
        try { worker?.join(800) } catch (e: Throwable) {}
        worker = null
        try { proj?.stop() } catch (e: Throwable) {}
        proj = null
        ourSession = -1
    }

    // ---------------- Sessions / effects ----------------
    /** Mute method: 0 off, 1 app sessions, 2 global mix, 3 both, 4 auto (starts with app sessions). Key 0 = global output mix. */
    private fun curMute(): Int { val m = sp.getInt("mute", 4); return if (m == 4) autoMute else m }

    /** Auto mode: starts with app sessions + global mix together (when the fast output path exists); steps back to app sessions only if the capture goes silent. */
    private fun watch() {
        if (!power || sp.getInt("mute", 4) != 4) return
        val flowing = lvIn >= 4
        if (chains.isEmpty() && flowing) noMute++ else noMute = 0
        if (noMute >= 8) {
            noMute = 0
            note("auto: nothing could silence the original app on this phone, switched to Basic")
            sp.edit().putInt("advBad", 1).apply()
            stopPower()
            refresh()
            return
        }
        if (autoMute == 1) {
            if (flowing) activeSec++
            if (activeSec >= 6 && !globalBad && chains.keys.none { it != 0 }) {
                autoMute = 3; sw = 0; deadSec = 0
                note("auto: no app session found, adding global mix")
                refresh()
            }
        } else if (autoMute == 3 && sw < 20 && scanned.isNotEmpty()) {
            sw++
            if (lvIn < 1) deadSec++ else deadSec = 0
            if (deadSec >= 5) {
                autoMute = 1; activeSec = 0; globalBad = true
                note("auto: capture went silent with global mix, switched back")
                refresh()
            }
        }
    }

    private fun muted(k: Int): Boolean {
        val m = curMute()
        return power && (if (k == 0) (m == 2 || m == 3) else (m == 1 || m == 3))
    }

    fun attach(s: Int) {
        if (chains.containsKey(s)) return
        var why = ""
        val dp = try {
            DynamicsProcessing(0, s, DynamicsProcessing.Config.Builder(1, 2, true, 10, false, 0, false, 0, true).build())
        } catch (e: Throwable) { why += " dp:${e.javaClass.simpleName}"; null }
        val eq = try { Equalizer(0, s) } catch (e: Throwable) { why += " eq:${e.javaClass.simpleName}"; null }
        val full = !power
        val bb = if (full) { try { BassBoost(0, s) } catch (e: Throwable) { null } } else null
        val vz = if (full) { try { Virtualizer(0, s) } catch (e: Throwable) { null } } else null
        val rv = if (full) { try { PresetReverb(0, s) } catch (e: Throwable) { null } } else null
        note("attach session=$s dp=${dp != null} eq=${eq != null}$why")
        if (dp == null && eq == null && bb == null && vz == null && rv == null) return
        val c = Chain(dp, eq, bb, vz, rv)
        chains[s] = c
        applyOne(s, c)
    }

    fun release(s: Int) {
        chains.remove(s)?.let { c -> c.dp?.release(); c.eq?.release(); c.bb?.release(); c.vz?.release(); c.rv?.release() }
    }

    private fun applyOne(k: Int, c: Chain) {
        val g = IntArray(10) { sp.getInt("eq$it", 0) }
        val bass = sp.getInt("bass", 0)
        val virt = if (sp.getInt("wdOn", 0) == 1) ((sp.getInt("wdW", 200) - 100) / 3).coerceIn(0, 100) else 0
        val rev = sp.getInt("rev", 0)
        val mu = muted(k)
        try {
            c.dp?.let { x ->
                if (power) {
                    // Power engine does the sound work itself; here the original app is silenced.
                    x.setInputGainAllChannelsTo(if (mu) -90f else 0f)
                    x.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, if (mu) -90f else 0f))
                } else {
                    for (i in 0 until 10) x.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, CUT[i], g[i].toFloat()))
                    x.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
                    x.setInputGainAllChannelsTo(0f)
                }
                x.setEnabled(true)
            }
            c.eq?.let { q ->
                // System equalizer: used for EQ on phones without DynamicsProcessing, and as a second way to quiet the original.
                val r = q.bandLevelRange
                for (b in 0 until q.numberOfBands.toInt()) {
                    val f = q.getCenterFreq(b.toShort()) / 1000.0
                    var j = 0
                    var best = 1e9
                    for (i in 0 until 10) { val d = Math.abs(Math.log(f / FQ[i])); if (d < best) { best = d; j = i } }
                    val lvl = if (power) (if (mu) r[0].toInt() else 0) else if (c.dp == null) g[j] * 100 else 0
                    q.setBandLevel(b.toShort(), lvl.coerceIn(r[0].toInt(), r[1].toInt()).toShort())
                }
                q.setEnabled(true)
            }
            c.bb?.let { x -> x.setStrength((bass * 10).toShort()); x.setEnabled(!power && bass > 0) }
            c.vz?.let { x -> x.setStrength((virt * 10).toShort()); x.setEnabled(!power && virt > 0) }
            c.rv?.let { x -> if (rev > 0) x.setPreset(REV[rev - 1]); x.setEnabled(!power && rev > 0) }
        } catch (e: Throwable) { note("apply session=$k: ${e.javaClass.simpleName} ${e.message}") }
    }

    fun refresh() {
        val mm = curMute()
        if (!power || mm == 2 || mm == 3) { if (!chains.containsKey(0)) attach(0) } else release(0)
        for ((k, c) in chains.entries.toList()) applyOne(k, c)
        if (power) note("mute method=$mm, effects on sessions: ${chains.keys.sorted()}")
    }

    /** Looks for apps that are playing music and attaches to their audio sessions (works even without a broadcast). */
    private fun scan() {
        try {
            val am = getSystemService(AudioManager::class.java)
            val ids = HashSet<Int>()
            for (c in am.activePlaybackConfigurations) {
                val u = c.audioAttributes.usage
                if (u != AudioAttributes.USAGE_MEDIA && u != AudioAttributes.USAGE_GAME && u != AudioAttributes.USAGE_UNKNOWN) continue
                val t = c.toString()
                var sid = try { c.javaClass.getMethod("getSessionId").invoke(c) as Int } catch (e: Throwable) { 0 }
                if (sid <= 0) sid = Regex("(?i)session\\s*id\\s*[:=]\\s*(\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val sig = t.replace(Regex("piid:\\d+"), "").replace("  ", " ").take(150)
                if (seenCfg.size < 4 && seenCfg.add(sig)) note("player: $sig")
                if (sid > 0 && sid != ourSession) ids.add(sid)
            }
            for (s in ids) if (!chains.containsKey(s)) attach(s)
            for (s in scanned.toList()) {
                if (s in ids) gone.remove(s)
                else {
                    val n = (gone[s] ?: 0) + 1
                    if (n >= 5) { release(s); gone.remove(s); scanned.remove(s) } else gone[s] = n
                }
            }
            scanned.addAll(ids)
        } catch (e: Throwable) { note("scan: ${e.javaClass.simpleName} ${e.message}") }
    }

    private val scanR = object : Runnable {
        override fun run() { scan(); watch(); h.postDelayed(this, 1000L) }
    }

    /** Basic-engine 8D: sweeps sound left/right through the system effect. */
    private val tick = object : Runnable {
        override fun run() {
            val on = !power && sp.getInt("d8", 0) == 1
            if (on) {
                ang += 2 * Math.PI * sp.getInt("d8s", 8) / 60.0 * 0.05
                val a = (Math.sin(ang) + 1) * Math.PI / 4
                val far = -2.0 * (1 - Math.cos(ang))
                pan(20 * Math.log10(Math.max(Math.cos(a), 0.01)) + far, 20 * Math.log10(Math.max(Math.sin(a), 0.01)) + far)
                panned = true
            } else if (panned) {
                if (!power) pan(0.0, 0.0)
                panned = false
            }
            h.postDelayed(this, if (on) 50L else 500L)
        }
    }

    private fun pan(l: Double, r: Double) {
        for (c in chains.values) try {
            c.dp?.setInputGainbyChannel(0, l.toFloat())
            c.dp?.setInputGainbyChannel(1, r.toFloat())
        } catch (e: Throwable) {}
    }

    override fun onDestroy() {
        stopPower()
        h.removeCallbacks(tick)
        h.removeCallbacks(scanR)
        try { unregisterReceiver(rx) } catch (e: Throwable) {}
        for (s in chains.keys.toList()) release(s)
        instance = null
        super.onDestroy()
    }
}
