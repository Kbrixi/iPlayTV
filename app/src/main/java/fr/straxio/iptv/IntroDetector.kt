package fr.straxio.iptv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/*
 * Repérage automatique des génériques de début.
 *
 * Principe (proche de l'extension « Intro Skipper » de Jellyfin) :
 *  1. Pendant la lecture, on calcule une empreinte sonore : 10 valeurs de 16 bits par seconde,
 *     qui décrivent l'évolution du spectre entre 300 et 2000 Hz (méthode Haitsma-Kalker).
 *  2. Les empreintes des 10 premières minutes de chaque épisode sont gardées sur la box.
 *  3. En comparant deux épisodes d'une même saison, on trouve le passage commun de 12 s à 3 min :
 *     c'est le générique. Son empreinte devient la référence de la saison.
 *  4. Dans les épisodes suivants, on reconnaît la référence en direct, même si le générique
 *     arrive après une scène d'ouverture, et on propose de le passer.
 */

const val FP_RATE = 10                  // empreintes par seconde
const val FP_MAX_FRAMES = 10 * 60 * FP_RATE // 10 premières minutes
const val FP_INVALID = -1
private const val FFT_N = 1024
private const val BANDS = 17

/** Capte le son décodé (PCM 16 bits) sans le modifier, et en calcule l'empreinte. */
@OptIn(UnstableApi::class)
class FingerprintTap : BaseAudioProcessor() {
    /** Empreintes produites ; Int.MIN_VALUE signale un saut (avance, retour, changement de piste). */
    val frames = ConcurrentLinkedQueue<Int>()
    @Volatile var enabled = true

    private var channels = 2
    private var sampleRate = 48000
    private val block = FloatArray(FFT_N)
    private var blockFill = 0
    private val re = FloatArray(FFT_N)
    private val im = FloatArray(FFT_N)
    private val window = FloatArray(FFT_N) { (0.5 - 0.5 * cos(2 * PI * it / (FFT_N - 1))).toFloat() }
    private val hop = DoubleArray(BANDS)
    private var hopSamples = 0.0
    private var prev: DoubleArray? = null
    private var bandBins = IntArray(BANDS + 1)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        sampleRate = inputAudioFormat.sampleRate
        // Bandes logarithmiques de 300 à 2000 Hz.
        val lo = ln(300.0)
        val hi = ln(2000.0)
        bandBins = IntArray(BANDS + 1) { i ->
            val f = exp(lo + (hi - lo) * i / BANDS)
            (f * FFT_N / sampleRate).toInt().coerceIn(1, FFT_N / 2 - 1)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        if (enabled) {
            val src = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
            val frameCount = size / (2 * channels)
            for (f in 0 until frameCount) {
                var sum = 0
                for (c in 0 until channels) sum += src.short.toInt()
                block[blockFill++] = sum / (channels * 32768f)
                if (blockFill == FFT_N) { processBlock(); blockFill = 0 }
            }
        }
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        blockFill = 0
        hop.fill(0.0)
        hopSamples = 0.0
        prev = null
        frames.add(Int.MIN_VALUE)
    }

    private fun processBlock() {
        for (i in 0 until FFT_N) { re[i] = block[i] * window[i]; im[i] = 0f }
        fft(re, im)
        for (b in 0 until BANDS) {
            var e = 0.0
            for (k in bandBins[b] until bandBins[b + 1].coerceAtLeast(bandBins[b] + 1)) {
                e += (re[k] * re[k] + im[k] * im[k]).toDouble()
            }
            hop[b] += e
        }
        hopSamples += FFT_N
        val perFrame = sampleRate.toDouble() / FP_RATE
        if (hopSamples >= perFrame) {
            hopSamples -= perFrame
            emit()
        }
    }

    private fun emit() {
        val cur = hop.copyOf()
        hop.fill(0.0)
        val p = prev
        prev = cur
        if (p == null || cur.sum() < 1.0) { frames.add(FP_INVALID); return }
        var bits = 0
        for (m in 0 until BANDS - 1) {
            val d = (cur[m] - cur[m + 1]) - (p[m] - p[m + 1])
            if (d > 0) bits = bits or (1 shl m)
        }
        frames.add(bits)
    }

    private fun fft(x: FloatArray, y: FloatArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = x[i]; x[i] = x[j]; x[j] = tr
                val ti = y[i]; y[i] = y[j]; y[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat()
            val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/** Stockage des empreintes et des références de génériques sur la box. */
class IntroStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "intro").apply { mkdirs() }

    private fun seasonPrefix(seriesId: String, season: Int) =
        "s_" + (seriesId.hashCode().toLong() and 0xffffffffL) + "_" + season + "_"

    fun episodeFile(seriesId: String, season: Int, url: String) =
        File(dir, seasonPrefix(seriesId, season) + (url.hashCode().toLong() and 0xffffffffL) + ".fp")

    fun refFile(seriesId: String, season: Int) =
        File(dir, "ref_" + (seriesId.hashCode().toLong() and 0xffffffffL) + "_" + season + ".fp")

    fun otherEpisodes(seriesId: String, season: Int, exclude: File): List<File> =
        dir.listFiles { f -> f.name.startsWith(seasonPrefix(seriesId, season)) && f != exclude }?.toList() ?: emptyList()

    fun write(f: File, data: IntArray) {
        val buf = ByteBuffer.allocate(data.size * 4)
        data.forEach { buf.putInt(it) }
        runCatching { f.writeBytes(buf.array()) }
    }

    fun read(f: File): IntArray? = runCatching {
        if (!f.exists()) return null
        val b = ByteBuffer.wrap(f.readBytes())
        IntArray(b.remaining() / 4) { b.int }
    }.getOrNull()
}

/** Comparaison d'empreintes. */
object IntroMatcher {
    private const val MIN_LEN = 12 * FP_RATE   // 12 s
    private const val MAX_LEN = 180 * FP_RATE  // 3 min

    class Common(val aStart: Int, val bStart: Int, val length: Int)

    private fun errors(a: Int, b: Int): Int =
        if (a == FP_INVALID || b == FP_INVALID) 8 else Integer.bitCount((a xor b) and 0xFFFF)

    /** Plus long passage commun (entre 12 s et 3 min) entre deux empreintes. */
    fun findCommon(a: IntArray, b: IntArray): Common? {
        // 1. Votes : décalages pour lesquels des valeurs (presque) identiques coïncident.
        val index = HashMap<Int, MutableList<Int>>()
        a.forEachIndexed { i, h -> if (h != FP_INVALID && h != 0) index.getOrPut(h) { ArrayList(2) }.add(i) }
        val votes = HashMap<Int, Int>()
        for (j in b.indices) {
            val h = b[j]
            if (h == FP_INVALID || h == 0) continue
            for (v in -1 until 16) {
                val key = if (v < 0) h else h xor (1 shl v)
                val list = index[key] ?: continue
                if (list.size > 40) continue // valeurs trop courantes (silences, bruit)
                for (i in list) votes.merge(j - i, 1, Int::plus)
            }
        }
        val candidates = votes.entries.filter { it.value >= 25 }.sortedByDescending { it.value }.take(4).map { it.key }

        // 2. Vérification : plus longue zone où le taux d'erreur moyen reste faible.
        var best: Common? = null
        for (d in candidates) {
            val i0 = maxOf(0, -d)
            val i1 = minOf(a.size, b.size - d)
            if (i1 - i0 < MIN_LEN) continue
            val w = 20
            var runStart = -1
            var sum = 0
            val err = IntArray(i1 - i0) { errors(a[i0 + it], b[i0 + it + d]) }
            for (k in err.indices) {
                sum += err[k]
                if (k >= w) sum -= err[k - w]
                val avg = sum.toDouble() / (minOf(k + 1, w) * 16)
                val good = avg < 0.30
                if (good && runStart < 0) runStart = maxOf(0, k - w + 1)
                if ((!good || k == err.size - 1) && runStart >= 0) {
                    val end = if (good) k + 1 else k - w / 2
                    val len = end - runStart
                    if (len in MIN_LEN..MAX_LEN && (best == null || len > best.length)) {
                        best = Common(i0 + runStart, i0 + runStart + d, len)
                    }
                    runStart = -1
                }
            }
        }
        return best
    }

    /**
     * Cherche la fin de [window] (dernières empreintes jouées) dans la référence.
     * Retourne la position dans la référence (en empreintes) juste après la fenêtre, ou -1.
     */
    fun locate(ref: IntArray, window: IntArray): Int {
        if (window.size > ref.size) return -1
        if (window.count { it != FP_INVALID } < window.size * 6 / 10) return -1
        var bestK = -1
        var bestErr = Double.MAX_VALUE
        for (k in 0..ref.size - window.size) {
            var e = 0
            for (t in window.indices) e += errors(ref[k + t], window[t])
            val rate = e.toDouble() / (window.size * 16)
            if (rate < bestErr) { bestErr = rate; bestK = k }
        }
        return if (bestErr < 0.25) bestK + window.size else -1
    }
}
