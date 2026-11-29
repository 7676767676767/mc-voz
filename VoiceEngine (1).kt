package com.mcvoice.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** u-law de 8 bits: reduce el audio a la mitad sin que se note mucho en voz. */
object MuLaw {
    private const val BIAS = 0x84
    private const val CLIP = 32635

    private val table = ShortArray(256) { decodeSlow(it.toByte()) }

    private fun decodeSlow(b: Byte): Short {
        val u = (b.toInt() and 0xFF).inv() and 0xFF
        val sign = u and 0x80
        val exp = (u shr 4) and 7
        val mant = u and 0x0F
        var s = ((mant shl 3) + BIAS) shl exp
        s -= BIAS
        return (if (sign != 0) -s else s).toShort()
    }

    fun decode(b: Byte): Int = table[b.toInt() and 0xFF].toInt()

    fun encode(sample0: Int): Byte {
        var s = sample0
        val sign = if (s < 0) { s = -s; 0x80 } else 0
        if (s > CLIP) s = CLIP
        s += BIAS
        var exp = 7
        var mask = 0x4000
        while (exp > 0 && (s and mask) == 0) { exp--; mask = mask shr 1 }
        val mant = (s shr (exp + 3)) and 0x0F
        return ((sign or (exp shl 4) or mant).inv() and 0xFF).toByte()
    }
}

object VoiceEngine {
    const val RATE = 16000
    const val FRAME = 320            // 20 ms a 16 kHz
    private const val VAD_THRESHOLD = 40.0   // casi silencio digital
    private const val VAD_HANG = 25          // 500 ms extra tras hablar
    private const val OUT_GAIN = 1.8f        // sube el volumen de las voces recibidas
    private const val TAIL_FRAMES = 75   // 1,5 s de cola de eco

    data class Config(
        val server: String,
        val room: String,
        val name: String,
        val host: Boolean,
        val port: Int
    )

    data class Pos(val x: Double, val y: Double, val z: Double, val yaw: Double, val dim: Int)

    @Volatile var running = false
    @Volatile var muted = false
    @Volatile var maxDist = 32f
    @Volatile var deafened = false
    @Volatile var selfTest = false
    @Volatile var micLevel = 0
    val sentFrames = java.util.concurrent.atomic.AtomicLong()
    val recvFrames = java.util.concurrent.atomic.AtomicLong()
    @Volatile var caveEcho = true
    @Volatile var caveY = 50f
    @Volatile var relayState = "Desconectado"
    @Volatile var mcState = ""
    @Volatile var players: List<String> = emptyList()
    @Volatile var positions: Map<String, Pos> = emptyMap()
    @Volatile var lastPosAt = 0L

    @Volatile private var cfg: Config? = null
    @Volatile private var ws: WebSocket? = null
    @Volatile private var lastErr = ""
    private var client: OkHttpClient? = null
    private var scheduler: ScheduledExecutorService? = null
    private var bridge: McBridge? = null
    private val speakers = ConcurrentHashMap<String, Speaker>()
    private val hostPositions = ConcurrentHashMap<String, Pos>()

    fun statusText(): String {
        val sb = StringBuilder(relayState)
        if (cfg?.host == true && running) sb.append("\nMinecraft: ").append(mcState)
        val p = players
        if (p.isNotEmpty()) sb.append("\nEn la sala: ").append(p.joinToString(", "))
        if (running) {
            val n = (micLevel / 10).coerceIn(0, 10)
            sb.append("\nMic: ").append("▮".repeat(n)).append("▯".repeat(10 - n))
            if (muted) sb.append(" (silenciado)")
            if (deafened) sb.append("\nAudio recibido apagado")
            sb.append("\nEnviados: ").append(sentFrames.get())
                .append(" · Recibidos: ").append(recvFrames.get())
        }
        return sb.toString()
    }

    @Synchronized
    fun start(c: Config) {
        if (running) return
        running = true
        cfg = c
        lastErr = ""
        relayState = "Conectando al relé…"
        sentFrames.set(0)
        recvFrames.set(0)
        micLevel = 0
        mcState = "esperando… (/wsserver localhost:${c.port})"
        positions = emptyMap()
        players = emptyList()
        hostPositions.clear()
        client = OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
        scheduler = Executors.newScheduledThreadPool(2)
        connectRelay()
        startCapture()
        if (c.host) startBridge(c)
    }

    @Synchronized
    fun stop() {
        running = false
        val w = ws
        ws = null
        try { w?.close(1000, "bye") } catch (_: Exception) {}
        scheduler?.shutdownNow()
        scheduler = null
        try { bridge?.stop(300) } catch (_: Exception) {}
        bridge = null
        try { client?.dispatcher?.executorService?.shutdown() } catch (_: Exception) {}
        client = null
        speakers.values.forEach { it.release() }
        speakers.clear()
        players = emptyList()
        positions = emptyMap()
        hostPositions.clear()
        relayState = "Desconectado"
        mcState = ""
    }

    // ---------------------------------------------------------------- relé

    private fun connectRelay() {
        val c = cfg ?: return
        if (!running) return
        var base = c.server.trim().trimEnd('/')
        if (!base.startsWith("ws://") && !base.startsWith("wss://") &&
            !base.startsWith("http://") && !base.startsWith("https://")
        ) base = "wss://$base"
        val url = "$base/?room=${Uri.encode(c.room)}&name=${Uri.encode(c.name)}&host=${if (c.host) 1 else 0}"
        try {
            val req = Request.Builder().url(url).build()
            ws = client!!.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (webSocket === ws) relayState = "Conectado a la sala «${c.room}»"
                }

                override fun onMessage(webSocket: WebSocket, text: String) = handleText(text)

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                    handleAudio(bytes.toByteArray())

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) =
                    relayLost(webSocket, "Relé cerrado")

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    relayLost(webSocket, "Sin conexión con el relé")
            })
        } catch (e: Exception) {
            relayState = "La dirección del servidor no es válida"
        }
    }

    private fun relayLost(w: WebSocket, msg: String) {
        if (w !== ws) return
        relayState = (if (lastErr.isNotEmpty()) lastErr else msg) + " – reintentando…"
        lastErr = ""
        players = emptyList()
        if (running) {
            try {
                scheduler?.schedule({ connectRelay() }, 3, TimeUnit.SECONDS)
            } catch (_: Exception) {}
        }
    }

    private fun handleText(text: String) {
        try {
            val o = JSONObject(text)
            when (o.optString("t")) {
                "players" -> {
                    val a = o.getJSONArray("list")
                    val l = List(a.length()) { a.getString(it) }
                    players = l
                    speakers.keys.filter { it !in l }.forEach { speakers.remove(it)?.release() }
                }
                "pos" -> {
                    val p = o.getJSONObject("p")
                    val m = HashMap<String, Pos>()
                    for (k in p.keys()) {
                        val v = p.getJSONObject(k)
                        m[k] = Pos(
                            v.getDouble("x"), v.getDouble("y"), v.getDouble("z"),
                            v.optDouble("yaw", 0.0), v.optInt("dim", 0)
                        )
                    }
                    positions = m
                    lastPosAt = System.currentTimeMillis()
                }
                "err" -> lastErr = o.optString("msg")
            }
        } catch (_: Exception) {}
    }

    private fun handleAudio(b: ByteArray) {
        if (b.size < 3) return
        val nl = b[0].toInt() and 0xFF
        if (b.size < nl + 2) return
        val name = String(b, 1, nl, Charsets.UTF_8)
        val payload = b.copyOfRange(1 + nl, b.size)
        recvFrames.incrementAndGet()
        if (deafened) return
        speakers.computeIfAbsent(name) { Speaker(name) }.offer(payload)
    }

    // ---------------------------------------------------------------- micro

    private fun startCapture() {
        val minBuf = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec: AudioRecord
        try {
            rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, FRAME * 2 * 4)
            )
        } catch (e: Exception) {
            relayState = "No se pudo abrir el micrófono"
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            relayState = "No se pudo abrir el micrófono"
            return
        }
        rec.startRecording()
        Thread({
            val pcm = ShortArray(FRAME)
            var hang = 0
            try {
                while (running) {
                    var got = 0
                    while (got < FRAME && running) {
                        val n = rec.read(pcm, got, FRAME - got)
                        if (n < 0) { Thread.sleep(20); break }
                        got += n
                    }
                    if (got < FRAME) continue
                    var sum = 0.0
                    for (s in pcm) sum += s.toDouble() * s
                    val rms = sqrt(sum / FRAME)
                    micLevel = (rms / 30.0).toInt().coerceIn(0, 100)
                    if (muted) { hang = 0; continue }
                    if (rms > VAD_THRESHOLD) hang = VAD_HANG
                    else if (hang > 0) hang--
                    else continue
                    val out = ByteArray(FRAME) { MuLaw.encode(pcm[it].toInt()) }
                    if (ws?.send(out.toByteString()) == true) sentFrames.incrementAndGet()
                    if (selfTest) speakers.computeIfAbsent("(yo)") { Speaker("(yo)") }.offer(out)
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
        }, "mic-capture").start()
    }

    // ---------------------------------------------------------------- anfitrión

    private fun startBridge(c: Config) {
        val b = McBridge(
            c.port,
            onPos = { name, pos ->
                if (pos == null) hostPositions.remove(name) else hostPositions[name] = pos
            },
            onState = { connected ->
                mcState = if (connected) "conectado ✔"
                else "esperando… (/wsserver localhost:${c.port})"
                if (!connected) hostPositions.clear()
            },
            onFail = { msg -> mcState = msg }
        )
        bridge = b
        try {
            b.isReuseAddr = true
            b.start()
        } catch (e: Exception) {
            mcState = "no se pudo abrir el puerto ${c.port}"
        }
        scheduler?.scheduleWithFixedDelay({ hostTick() }, 500, 250, TimeUnit.MILLISECONDS)
    }

    private fun hostTick() {
        try {
            val b = bridge ?: return
            for (n in players) b.query(n)
            val snap = HashMap(hostPositions)
            positions = snap
            lastPosAt = System.currentTimeMillis()
            val p = JSONObject()
            for ((k, v) in snap) {
                p.put(
                    k, JSONObject()
                        .put("x", v.x).put("y", v.y).put("z", v.z)
                        .put("yaw", v.yaw).put("dim", v.dim)
                )
            }
            ws?.send(JSONObject().put("t", "pos").put("p", p).toString())
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- volumen / paneo

    /** Calcula ganancia izquierda/derecha para la voz de [name] según la distancia. */
    fun gains(name: String, out: FloatArray) {
        out[0] = 1f
        out[1] = 1f
        val me = cfg?.name ?: return
        if (System.currentTimeMillis() - lastPosAt > 4000) return   // sin datos: volumen normal
        val pos = positions
        val a = pos[me] ?: return
        val b = pos[name] ?: return
        if (a.dim != b.dim) { out[0] = 0f; out[1] = 0f; return }
        val dx = b.x - a.x
        val dy = b.y - a.y
        val dz = b.z - a.z
        val d = sqrt(dx * dx + dy * dy + dz * dz)
        val t = (1.0 - d / maxDist).coerceIn(0.0, 1.0)
        val vol = t * t * (3 - 2 * t)
        var pan = 0.0
        val dh = sqrt(dx * dx + dz * dz)
        if (dh > 0.5) {
            val yaw = Math.toRadians(a.yaw)
            // En Minecraft yaw 0 mira al +Z; la derecha del jugador es (-cos, -sin)
            val rx = -cos(yaw)
            val rz = -sin(yaw)
            pan = ((dx * rx + dz * rz) / dh).coerceIn(-1.0, 1.0) * 0.8
        }
        val ang = (pan + 1) * PI / 4
        out[0] = (vol * cos(ang) * 1.4142).toFloat().coerceAtMost(1f)
        out[1] = (vol * sin(ang) * 1.4142).toFloat().coerceAtMost(1f)
    }

    /** 0..1: cuánto eco aplicar a la voz de [name] (cuevas = Overworld por debajo de caveY). */
    fun echoAmount(name: String): Float {
        if (!caveEcho) return 0f
        val me = cfg?.name ?: return 0f
        if (System.currentTimeMillis() - lastPosAt > 4000) return 0f
        val pos = positions
        return maxOf(caveFactor(pos[me]), caveFactor(pos[name]))
    }

    private fun caveFactor(p: Pos?): Float {
        if (p == null || p.dim != 0) return 0f
        val top = caveY.toDouble()
        val deep = top - 25.0
        return ((top - p.y) / (top - deep)).coerceIn(0.0, 1.0).toFloat()
    }

    // ---------------------------------------------------------------- reproducción

    private class Speaker(val name: String) {
        private val q = LinkedBlockingQueue<ByteArray>()
        @Volatile private var alive = true
        private val track: AudioTrack
        private val thread: Thread

        // Eco: dos líneas de retardo con realimentación (120 ms y 200 ms)
        private val d1 = FloatArray(1920)
        private val d2 = FloatArray(3200)
        private var i1 = 0
        private var i2 = 0
        private var lp1 = 0f
        private var lp2 = 0f
        private var idle = 0
        private var hadEcho = false

        init {
            val minBuf = AudioTrack.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, 12800))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            thread = Thread({ loop() }, "spk-$name").also {
                it.isDaemon = true
                it.start()
            }
        }

        fun offer(b: ByteArray) {
            q.offer(b)
        }

        private fun loop() {
            val g = FloatArray(2)
            val out = ShortArray(FRAME * 2)
            while (alive) {
                try {
                    val f = try {
                        q.poll(18, TimeUnit.MILLISECONDS)
                    } catch (e: InterruptedException) {
                        null
                    }
                    if (deafened) { q.clear(); continue }
                    if (f != null) {
                        idle = 0
                        while (q.size > 6) q.poll()          // evita acumular retraso
                    } else {
                        idle++
                        if (idle > TAIL_FRAMES) { idle = TAIL_FRAMES + 1; continue }
                    }
                    val mix = echoAmount(name)
                    if (f == null && mix < 0.01f) continue     // sin voz ni eco: nada que tocar
                    if (mix < 0.01f) {
                        if (hadEcho) {
                            java.util.Arrays.fill(d1, 0f)
                            java.util.Arrays.fill(d2, 0f)
                            lp1 = 0f; lp2 = 0f
                            hadEcho = false
                        }
                    } else hadEcho = true
                    gains(name, g)
                    if (g[0] < 0.002f && g[1] < 0.002f) continue
                    val n = if (f != null) minOf(f.size, FRAME) else FRAME
                    for (i in 0 until n) {
                        val x = if (f != null) MuLaw.decode(f[i]).toFloat() else 0f
                        var y = x
                        if (mix >= 0.01f) {
                            lp1 += 0.45f * (d1[i1] - lp1)
                            lp2 += 0.45f * (d2[i2] - lp2)
                            d1[i1] = x + lp1 * 0.5f
                            d2[i2] = x + lp2 * 0.42f
                            if (++i1 >= d1.size) i1 = 0
                            if (++i2 >= d2.size) i2 = 0
                            y = x + (lp1 + lp2) * 0.55f * mix
                        }
                        out[2 * i] = (y * g[0] * OUT_GAIN).toInt().coerceIn(-32768, 32767).toShort()
                        out[2 * i + 1] = (y * g[1] * OUT_GAIN).toInt().coerceIn(-32768, 32767).toShort()
                    }
                    track.write(out, 0, n * 2)
                } catch (e: Exception) {
                    if (!alive) break
                }
            }
        }

        fun release() {
            alive = false
            try { track.stop() } catch (_: Exception) {}
            try { thread.join(300) } catch (_: Exception) {}
            try { track.release() } catch (_: Exception) {}
        }
    }
}
