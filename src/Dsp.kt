package com.soundsphere.eq

import android.content.SharedPreferences

private class Bq {
    var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
    var z1 = 0.0; var z2 = 0.0
    fun set(c: DoubleArray) { b0 = c[0]; b1 = c[1]; b2 = c[2]; a1 = c[3]; a2 = c[4] }
    fun run(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

/** RBJ cookbook filters. type 0 = peaking, 1 = low shelf, 2 = high shelf. */
private fun coef(type: Int, f: Double, g: Double, q: Double, sr: Double): DoubleArray {
    val a = Math.pow(10.0, g / 40.0)
    val w = 2 * Math.PI * f / sr
    val cw = Math.cos(w)
    val sw = Math.sin(w)
    val al = if (type == 0) sw / (2 * q) else sw / Math.sqrt(2.0)
    val sa = 2 * Math.sqrt(a) * al
    val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
    when (type) {
        0 -> {
            b0 = 1 + al * a; b1 = -2 * cw; b2 = 1 - al * a
            a0 = 1 + al / a; a1 = -2 * cw; a2 = 1 - al / a
        }
        1 -> {
            b0 = a * ((a + 1) - (a - 1) * cw + sa); b1 = 2 * a * ((a - 1) - (a + 1) * cw); b2 = a * ((a + 1) - (a - 1) * cw - sa)
            a0 = (a + 1) + (a - 1) * cw + sa; a1 = -2 * ((a - 1) + (a + 1) * cw); a2 = (a + 1) + (a - 1) * cw - sa
        }
        else -> {
            b0 = a * ((a + 1) + (a - 1) * cw + sa); b1 = -2 * a * ((a - 1) + (a + 1) * cw); b2 = a * ((a + 1) + (a - 1) * cw - sa)
            a0 = (a + 1) - (a - 1) * cw + sa; a1 = 2 * ((a - 1) - (a + 1) * cw); a2 = (a + 1) - (a - 1) * cw - sa
        }
    }
    return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
}

private class Dly(val n: Int) {
    val b = FloatArray(n)
    var w = 0
    fun put(x: Float) { b[w] = x; if (++w == n) w = 0 }
    /** Sample written d writes ago (d >= 1), linearly interpolated. */
    fun get(d: Double): Float {
        var p = w - d
        while (p < 0) p += n
        val i = p.toInt()
        val f = (p - i).toFloat()
        val x = b[i % n]
        val y = b[(i + 1) % n]
        return x + (y - x) * f
    }
}

private class Comb(val n: Int) {
    val b = FloatArray(n); var i = 0; var s = 0f
    fun p(x: Float, fb: Float, d: Float): Float {
        val o = b[i]
        s = o * (1 - d) + s * d
        b[i] = x + s * fb
        if (++i == n) i = 0
        return o
    }
}

private class Ap(val n: Int) {
    val b = FloatArray(n); var i = 0
    fun p(x: Float): Float {
        val o = b[i]
        b[i] = x + o * 0.5f
        if (++i == n) i = 0
        return o - x
    }
}

/** Freeverb style room: 8 comb filters + 4 all-pass filters per side. */
private class Rev(sr: Int) {
    private val cl = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
    private val al = intArrayOf(556, 441, 341, 225)
    private val sc = sr / 44100.0
    private val cL = Array(8) { Comb((cl[it] * sc).toInt()) }
    private val cR = Array(8) { Comb(((cl[it] + 23) * sc).toInt()) }
    private val aL = Array(4) { Ap((al[it] * sc).toInt()) }
    private val aR = Array(4) { Ap(((al[it] + 23) * sc).toInt()) }
    var wl = 0f; var wr = 0f
    fun run(l: Float, r: Float, fb: Float, damp: Float) {
        val x = (l + r) * 0.015f
        var a = 0f; var b = 0f
        for (i in 0 until 8) { a += cL[i].p(x, fb, damp); b += cR[i].p(x, fb, damp) }
        for (i in 0 until 4) { a = aL[i].p(a); b = aR[i].p(b) }
        wl = a; wr = b
    }
}

/**
 * The sound engine. Chain: 10-band EQ + bass shelves -> 8D rotation -> 3D widening -> echo -> reverb -> gain + soft limiter.
 * Settings are read from SharedPreferences on every block, so sliders react instantly.
 */
class Dsp(private val sp: SharedPreferences, private val sr: Int = 48000) {
    private val F = doubleArrayOf(60.0, 120.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 12000.0, 16000.0)
    private val bq = Array(2) { Array(12) { Bq() } }
    private val eL = Dly(sr + 4800)
    private val eR = Dly(sr + 4800)
    private val wd = Dly(2048)
    private val od = Dly(256)
    private val rev = Rev(sr)
    private var th = 0.0
    private var dSm = 0.38 * sr
    private var lpL = 0.0; private var lpR = 0.0
    private var shL = 0.0; private var shR = 0.0

    private fun cv(x: Double): Short {
        val a = Math.abs(x)
        val y = if (a < 0.8) x else Math.signum(x) * (0.8 + 0.2 * Math.tanh((a - 0.8) / 0.2))
        return (y * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
    }

    /** inp / out: interleaved stereo 16-bit, n = number of shorts. */
    fun process(inp: ShortArray, out: ShortArray, n: Int) {
        val s = sr.toDouble()
        for (i in 0 until 10) {
            val c = coef(if (i == 0) 1 else if (i == 9) 2 else 0, F[i], sp.getInt("eq$i", 0).toDouble(), 1.1, s)
            bq[0][i].set(c); bq[1][i].set(c)
        }
        val bs = sp.getInt("bass", 0) / 100.0
        val c1 = coef(1, 110.0, 15.0 * bs, 0.7, s)
        val c2 = coef(1, 55.0, 8.0 * bs, 0.7, s)
        for (ch in 0..1) { bq[ch][10].set(c1); bq[ch][11].set(c2) }
        val gain = Math.pow(10.0, sp.getInt("gain", 0) / 20.0)

        val d8 = sp.getInt("d8", 0) == 1
        val d8i = sp.getInt("d8i", 100) / 100.0
        val dth = 2 * Math.PI * sp.getInt("d8s", 8) / 60.0 / s
        val wdOn = sp.getInt("wdOn", 0) == 1
        val wk = sp.getInt("wdW", 200) / 100.0
        val wdep = sp.getInt("wdD", 40) / 100.0
        val ecOn = sp.getInt("ecOn", 0) == 1
        val dT = (sp.getInt("ecTime", 380) * s / 1000.0).coerceIn(2.0, s)
        val efb = sp.getInt("ecFb", 45) / 100.0
        val emix = sp.getInt("ecMix", 40) / 100.0
        val rvOn = sp.getInt("rev", 0) > 0
        val rm = sp.getInt("rvMix", 35) / 100f
        val fb = 0.7f + 0.28f * (sp.getInt("rvSize", 70) / 100f)
        val dmp = 0.4f * (sp.getInt("rvDamp", 40) / 100f)
        val wet = rm * 3f
        val dry = 1f - 0.5f * rm

        var i = 0
        while (i < n - 1) {
            var l = inp[i] / 32768.0
            var r = inp[i + 1] / 32768.0
            for (j in 0 until 12) { l = bq[0][j].run(l); r = bq[1][j].run(r) }

            if (d8) { // a virtual source circling your head: pan + ear delay + head shadow + "behind" dullness
                th += dth; if (th > 6.283185307179586) th -= 6.283185307179586
                val sn = Math.sin(th) * d8i
                val cs = Math.cos(th)
                val side = (l - r) * 0.2
                od.put(((l + r) * 0.5).toFloat())
                val near = od.get(1.0).toDouble()
                val far = od.get(1.0 + 31.0 * Math.abs(sn)).toDouble()
                val a = (sn + 1) * Math.PI / 4
                val bk = if (cs < 0) -cs * d8i else 0.0
                val g = 1.414 * (1 - 0.3 * bk)
                val xl = (if (sn > 0) far else near) * Math.cos(a) * g
                val xr = (if (sn > 0) near else far) * Math.sin(a) * g
                val fcN = 18000.0 * (1 - 0.55 * bk)
                val fcF = fcN * (1 - 0.85 * Math.abs(sn))
                val kl = Math.exp(-2 * Math.PI * (if (sn > 0) fcF else fcN) / s)
                val kr = Math.exp(-2 * Math.PI * (if (sn > 0) fcN else fcF) / s)
                shL = (1 - kl) * xl + kl * shL
                shR = (1 - kr) * xr + kr * shR
                l = shL + side; r = shR - side
            }

            if (wdOn) { // mid/side widening + decorrelated "3D" depth
                val m = (l + r) * 0.5
                val sd = (l - r) * 0.5 * wk
                wd.put(m.toFloat())
                val dm = wd.get(s * 0.016).toDouble() * wdep * 0.6
                l = m + sd + dm; r = m - sd - dm
            }

            if (ecOn) { // ping-pong echo with darker repeats
                dSm += (dT - dSm) * 0.0005
                val dl = eL.get(dSm).toDouble()
                val dr = eR.get(dSm).toDouble()
                lpL += (dl - lpL) * 0.55; lpR += (dr - lpR) * 0.55
                eL.put((l + lpR * efb).toFloat()); eR.put((r + lpL * efb).toFloat())
                l += dl * emix; r += dr * emix
            }

            if (rvOn) {
                rev.run(l.toFloat(), r.toFloat(), fb, dmp)
                l = l * dry + rev.wl * wet
                r = r * dry + rev.wr * wet
            }

            out[i] = cv(l * gain); out[i + 1] = cv(r * gain)
            i += 2
        }
    }
}
