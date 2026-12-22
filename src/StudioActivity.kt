package com.soundsphere.eq

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.*

class StudioActivity : Activity() {
    private lateinit var sp: SharedPreferences
    private lateinit var st: TextView
    private val bands = arrayOf("60", "120", "250", "500", "1k", "2k", "4k", "8k", "12k", "16k")

    // reverb "acoustic space" presets: size, damping, mix
    private val spaces = arrayOf(
        intArrayOf(0, 0, 0), intArrayOf(35, 55, 25), intArrayOf(55, 45, 30), intArrayOf(70, 40, 35),
        intArrayOf(80, 35, 40), intArrayOf(92, 30, 55), intArrayOf(98, 20, 60), intArrayOf(75, 10, 40)
    )

    private fun eq(vararg v: Int) = v.withIndex().associate { "eq${it.index}" to it.value }

    private val base = eq(0, 0, 0, 0, 0, 0, 0, 0, 0, 0) +
        mapOf("gain" to 0, "bass" to 0, "rev" to 0, "ecOn" to 0, "wdOn" to 0, "d8" to 0)

    private val modes = listOf(
        "Amplifier" to Defaults.amp,
        "Off" to base,
        "8D" to base + mapOf("d8" to 1, "d8s" to 8, "d8i" to 100, "rev" to 4, "rvSize" to 80, "rvDamp" to 35, "rvMix" to 30, "gain" to 3),
        "Concert hall" to base + eq(4, 3, 2, 1, -1, -1, 0, 2, 3, 4) +
            mapOf("rev" to 5, "rvSize" to 92, "rvDamp" to 30, "rvMix" to 55, "wdOn" to 1, "wdW" to 160, "wdD" to 30, "gain" to 3),
        "3D" to base + mapOf("wdOn" to 1, "wdW" to 300, "wdD" to 70, "rev" to 2, "rvSize" to 55, "rvDamp" to 45, "rvMix" to 20, "gain" to 3),
        "Bass" to base + eq(9, 8, 6, 3, 1, 0, 0, 0, 0, 0) + mapOf("bass" to 90, "gain" to 4),
        "Echo" to base + mapOf("ecOn" to 1, "ecTime" to 380, "ecFb" to 55, "ecMix" to 55, "rev" to 3, "rvSize" to 60, "rvDamp" to 40, "rvMix" to 20)
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(s: String, size: Float = 16f) = TextView(this).apply {
        text = s
        textSize = size
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun status(): String {
        val s = FxService.instance
        val e = sp.getString("err", null)
        val head = if (s == null) "Stopped"
        else if (s.power) "Power engine running (input ${s.lvIn}%, output ${s.lvOut}%)"
        else "Basic engine running"
        return "SoundSphere " + Updater.current() + "\n" + head + (if (e != null) "\nError: $e" else "") + "\n" + (sp.getString("diag", "") ?: "")
    }

    private val uiTick = object : Runnable {
        override fun run() {
            if (!st.hasSelection()) st.text = status()
            st.postDelayed(this, 1000)
        }
    }

    private fun slider(box: LinearLayout, name: String, key: String, lo: Int, hi: Int, def: Int, unit: String) {
        val t = label("")
        val s = SeekBar(this)
        s.max = hi - lo
        s.progress = sp.getInt(key, def) - lo
        fun show() { t.text = "$name: ${s.progress + lo} $unit" }
        show()
        s.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) {
                sp.edit().putInt(key, v + lo).apply()
                show()
            }
            override fun onStartTrackingTouch(b: SeekBar) {}
            override fun onStopTrackingTouch(b: SeekBar) { FxService.instance?.refresh() }
        })
        box.addView(t)
        box.addView(s)
    }

    private fun sw(box: LinearLayout, name: String, key: String, def: Int = 0) {
        box.addView(Switch(this).apply {
            text = name
            isChecked = sp.getInt(key, def) == 1
            setOnCheckedChangeListener { _, v ->
                sp.edit().putInt(key, if (v) 1 else 0).apply()
                FxService.instance?.refresh()
            }
        })
    }

    private fun setP(m: Map<String, Int>) {
        val e = sp.edit()
        for ((k, v) in m) e.putInt(k, v)
        e.apply()
        FxService.instance?.refresh()
        recreate()
    }

    private fun startPower() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 7)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 2 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startPower()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 7 && resultCode == RESULT_OK && data != null) {
            startForegroundService(Intent(this, FxService::class.java).putExtra("code", resultCode).putExtra("data", data))
        }
    }

    override fun onResume() {
        super.onResume()
        uiTick.run()
    }

    override fun onPause() {
        super.onPause()
        st.removeCallbacks(uiTick)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        sp = getSharedPreferences("fx", MODE_PRIVATE)
        Defaults.ensure(sp)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        setContentView(ScrollView(this).apply { addView(box) })

        box.addView(label("Studio settings", 26f))

        val eng = LinearLayout(this)
        eng.addView(Button(this).apply { text = "Power engine"; setOnClickListener { startPower() } })
        eng.addView(Button(this).apply {
            text = "Basic engine"
            setOnClickListener { startForegroundService(Intent(this@StudioActivity, FxService::class.java)) }
        })
        eng.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener { stopService(Intent(this@StudioActivity, FxService::class.java)) }
        })
        box.addView(HorizontalScrollView(this).apply { addView(eng) })
        box.addView(label("Power engine = strongest effects (asks for audio-capture permission). After starting, restart the song once. Basic engine uses only Android built-in effects.", 13f))

        st = label(status(), 12f)
        st.setTextIsSelectable(true)
        box.addView(st)

        box.addView(label("Mute original audio (Power engine)", 20f))
        val mu = Spinner(this)
        mu.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Off", "App sessions", "Global mix (experimental)", "Both", "Auto (recommended)")
        )
        mu.setSelection(sp.getInt("mute", 4))
        mu.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != sp.getInt("mute", 4)) {
                    sp.edit().putInt("mute", pos).apply()
                    FxService.instance?.refresh()
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(mu)
        box.addView(label("Auto uses App sessions and Global mix together. If the sound goes silent, try App sessions; if you hear double sound, try Both.", 13f))

        box.addView(label("Sound modes", 20f))
        val row = LinearLayout(this)
        for ((n, m) in modes) row.addView(Button(this).apply {
            text = n
            setOnClickListener { setP(m) }
        })
        box.addView(HorizontalScrollView(this).apply { addView(row) })

        box.addView(label("Equalizer (up to 15 dB)", 20f))
        for (i in 0 until 10) slider(box, bands[i] + " Hz", "eq$i", -15, 15, 0, "dB")

        box.addView(label("Output", 20f))
        slider(box, "Volume boost", "gain", 0, 12, 0, "dB")
        slider(box, "Bass boost", "bass", 0, 100, 0, "%")

        box.addView(label("Reverb: Acoustic Space", 20f))
        val sel = Spinner(this)
        sel.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Off", "Small room", "Medium room", "Large room", "Medium hall", "Concert hall", "Cathedral", "Plate")
        )
        sel.setSelection(sp.getInt("rev", 0))
        sel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != sp.getInt("rev", 0)) {
                    val x = spaces[pos]
                    sp.edit().putInt("rev", pos).putInt("rvSize", x[0]).putInt("rvDamp", x[1]).putInt("rvMix", x[2]).apply()
                    FxService.instance?.refresh()
                    recreate()
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(sel)
        slider(box, "Room size", "rvSize", 0, 100, 70, "%")
        slider(box, "Damping", "rvDamp", 0, 100, 40, "%")
        slider(box, "Reverb mix", "rvMix", 0, 100, 35, "%")

        box.addView(label("Echo Delay", 20f))
        sw(box, "Echo on", "ecOn")
        slider(box, "Delay time", "ecTime", 60, 1000, 380, "ms")
        slider(box, "Feedback (repeats)", "ecFb", 0, 90, 45, "%")
        slider(box, "Echo mix", "ecMix", 0, 100, 40, "%")

        box.addView(label("3D Stereo Widening", 20f))
        sw(box, "Widening on", "wdOn")
        slider(box, "Width", "wdW", 100, 400, 200, "%")
        slider(box, "3D depth", "wdD", 0, 100, 40, "%")

        box.addView(label("8D Rotating Stereo", 20f))
        sw(box, "8D on", "d8")
        slider(box, "Rotation speed", "d8s", 1, 30, 8, "rpm")
        slider(box, "Intensity", "d8i", 0, 100, 100, "%")
    }
}
