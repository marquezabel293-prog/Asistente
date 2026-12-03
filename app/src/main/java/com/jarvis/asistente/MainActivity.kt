package com.jarvis.asistente

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class Persona(val key: String, val label: String, val color: Int, val rate: Float, val pitch: Float, val ack: String, val prompt: String)

/* ---------- Interfaz HUD con red neuronal ---------- */
class NeuralView(ctx: Context) : View(ctx) {
    var color = Color.CYAN
    var energy = 0.25f
    var label = ""
    private val n = 36
    private val xs = FloatArray(n) { Random.nextFloat() }
    private val ys = FloatArray(n) { Random.nextFloat() }
    private val vx = FloatArray(n) { (Random.nextFloat() - .5f) * .0008f }
    private val vy = FloatArray(n) { (Random.nextFloat() - .5f) * .0008f }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var t = 0f
    private val d = ctx.resources.displayMetrics.density
    private val barColors = intArrayOf(0, 0xFFFFFFFF.toInt(), 0xFFFFA726.toInt(), 0xFFB388FF.toInt(), 0xFF4ADE80.toInt())

    private fun al(c: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun bracket(cv: Canvas, l: Float, tp: Float, r: Float, b: Float) {
        val s = 12 * d
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = al(color, .18f)
        cv.drawRect(l, tp, r, b, p)
        p.strokeWidth = 2.5f; p.color = al(color, .9f)
        cv.drawLine(l, tp, l + s, tp, p); cv.drawLine(l, tp, l, tp + s, p)
        cv.drawLine(r, tp, r - s, tp, p); cv.drawLine(r, tp, r, tp + s, p)
        cv.drawLine(l, b, l + s, b, p); cv.drawLine(l, b, l, b - s, p)
        cv.drawLine(r, b, r - s, b, p); cv.drawLine(r, b, r, b - s, p)
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, 0xFF020A18.toInt(), 0xFF07224A.toInt(), Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, h, p)
        p.shader = null
        t += 0.016f * (0.6f + energy)
        val sp = 1f + energy * 3f
        for (i in 0 until n) {
            xs[i] += vx[i] * sp; ys[i] += vy[i] * sp
            if (xs[i] < 0.03f || xs[i] > 0.97f) vx[i] = -vx[i]
            if (ys[i] < 0.03f || ys[i] > 0.97f) vy[i] = -vy[i]
        }
        val m = 14 * d
        val wy0 = 92 * d; val wy1 = wy0 + 44 * d
        val py1 = h - 215 * d; val py0 = py1 - 104 * d
        val top = wy1 + 8 * d
        val cx = w / 2; val cy = (top + py0) / 2
        val th = w * 0.3f
        val nx = { i: Int -> xs[i] * w }
        val ny = { i: Int -> top + ys[i] * (py0 - top) }

        // red neuronal
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f
        for (i in 0 until n) for (j in i + 1 until n) {
            val dd = hypot(nx(i) - nx(j), ny(i) - ny(j))
            if (dd < th) { p.color = al(color, (1f - dd / th) * (0.2f + energy * 0.4f)); cv.drawLine(nx(i), ny(i), nx(j), ny(j), p) }
        }
        for (k in 0 until 12) {
            p.color = al(color, 0.10f + energy * 0.15f)
            cv.drawLine(nx(k * 3), ny(k * 3), cx, cy, p)
        }
        p.style = Paint.Style.FILL
        for (i in 0 until n) {
            p.color = al(color, 0.85f)
            cv.drawCircle(nx(i), ny(i), 2.5f + 2f * (0.5f + 0.5f * sin(t * 2f + i)), p)
        }
        for (k in 0 until 12) {
            val i = k * 3
            val f = (t * 0.8f + k * 0.17f) % 1f
            p.color = al(Color.WHITE, 0.5f + energy * 0.5f)
            cv.drawCircle(nx(i) + (cx - nx(i)) * f, ny(i) + (cy - ny(i)) * f, 3.5f, p)
        }

        // onda de voz
        bracket(cv, m, wy0, w - m, wy1)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f
        val mid = (wy0 + wy1) / 2
        for (layer in 0 until 2) {
            path.reset()
            val amp = (wy1 - wy0) * (0.12f + 0.30f * energy) * (if (layer == 0) 1f else 0.6f)
            var x = m + 6 * d
            path.moveTo(x, mid)
            while (x < w - m - 6 * d) {
                x += 6f
                path.lineTo(x, mid + amp * sin(x * 0.03f + t * (3f + layer * 2f)) * sin(x * 0.007f + t))
            }
            p.color = al(if (layer == 0) color else Color.WHITE, if (layer == 0) .9f else .4f)
            cv.drawPath(path, p)
        }

        // radar
        bracket(cv, m, py0, w / 2 - m / 2, py1)
        val rx = (m + w / 2 - m / 2) / 2; val ry = (py0 + py1) / 2
        val rad = (py1 - py0) * 0.36f
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = al(color, .25f)
        for (ring in 1..2) {
            path.reset()
            for (k in 0 until 6) {
                val ang = (k * 60 - 90) * 0.0174533f
                val px = rx + rad * ring / 2f * cos(ang); val pyy = ry + rad * ring / 2f * sin(ang)
                if (k == 0) path.moveTo(px, pyy) else path.lineTo(px, pyy)
            }
            path.close(); cv.drawPath(path, p)
        }
        path.reset()
        for (k in 0 until 6) {
            val ang = (k * 60 - 90) * 0.0174533f
            val v = (0.45f + 0.4f * (0.5f + 0.5f * sin(t * 1.3f + k * 1.7f)) * (0.6f + energy * 0.5f)).coerceAtMost(1f)
            val px = rx + rad * v * cos(ang); val pyy = ry + rad * v * sin(ang)
            if (k == 0) path.moveTo(px, pyy) else path.lineTo(px, pyy)
        }
        path.close()
        p.style = Paint.Style.FILL; p.color = al(color, .22f); cv.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f; p.color = al(color, .95f); cv.drawPath(path, p)

        // barras
        bracket(cv, w / 2 + m / 2, py0, w - m, py1)
        val bx0 = w / 2 + m / 2 + 10 * d; val bx1 = w - m - 10 * d
        p.strokeCap = Paint.Cap.ROUND
        for (j in 0 until 5) {
            val y = py0 + (j + 1) * (py1 - py0) / 6f
            val v = 0.3f + 0.65f * (0.5f + 0.5f * sin(t * 0.9f + j * 1.9f)) * (0.7f + energy * 0.4f)
            p.strokeWidth = 1f; p.color = al(color, .2f); cv.drawLine(bx0, y, bx1, y, p)
            p.strokeWidth = 6f; p.color = al(if (j == 0) color else barColors[j], .95f)
            cv.drawLine(bx0, y, bx0 + (bx1 - bx0) * v.coerceAtMost(1f), y, p)
        }
        p.strokeCap = Paint.Cap.BUTT

        // orbe central
        val r = minOf(w * 0.13f, (py0 - top) * 0.22f) * (1f + 0.08f * sin(t * 3f) * (0.5f + energy))
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(cx, cy, r * 2.2f, intArrayOf(al(color, .9f), al(color, .35f), al(color, 0f)), floatArrayOf(0.2f, 0.55f, 1f), Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r * 2.2f, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f
        p.color = al(color, .95f); cv.drawCircle(cx, cy, r, p)
        p.color = al(color, .4f); cv.drawCircle(cx, cy, r * 1.35f, p)
        p.style = Paint.Style.FILL; p.color = Color.WHITE
        p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = r * 0.42f
        cv.drawText(label, cx, cy + p.textSize / 3, p)
        postInvalidateOnAnimation()
    }
}

/* ---------- Control de otras apps (Accesibilidad) ---------- */
class ControlService : AccessibilityService() {
    companion object { var inst: ControlService? = null }
    override fun onServiceConnected() { inst = this }
    override fun onUnbind(intent: Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun swipe(up: Boolean) {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val a = dm.heightPixels * 0.75f; val b = dm.heightPixels * 0.25f
        val path = Path()
        if (up) { path.moveTo(x, a); path.lineTo(x, b) } else { path.moveTo(x, b); path.lineTo(x, a) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 220)).build(), null, null)
    }

    fun tap(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val hit = find(root, text.lowercase()) ?: return false
        var n: AccessibilityNodeInfo? = hit
        while (n != null && !n.isClickable) n = n.parent
        return (n ?: hit).performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun find(n: AccessibilityNodeInfo, q: String): AccessibilityNodeInfo? {
        val s = (n.text?.toString() ?: "") + "|" + (n.contentDescription?.toString() ?: "") + "|" + (n.viewIdResourceName ?: "")
        if (s.lowercase().contains(q)) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val r = find(c, q)
            if (r != null) return r
        }
        return null
    }
}

/* ---------- App principal ---------- */
class MainActivity : Activity() {
    private val personas = listOf(
        Persona("jarvis", "JARVIS", 0xFF3CC8FF.toInt(), 0.95f, 0.7f, "Aquí estoy, señor.", "Eres JARVIS, el mayordomo IA de Tony Stark: elegante, formal, ingenio seco y británico. Tratas al usuario con respeto, a veces de señor."),
        Persona("friday", "FRIDAY", 0xFFFF7A2B.toInt(), 1.05f, 1.1f, "Dime, {u}.", "Eres FRIDAY, la IA de Tony Stark: directa, eficiente, cálida y relajada. Vas al grano."),
        Persona("edith", "EDITH", 0xFF3DD6C6.toInt(), 1.0f, 1.0f, "Aquí estoy, {u}.", "Eres E.D.I.T.H., la IA táctica de Tony Stark: seria, precisa, hablas en datos y prioridades."),
        Persona("ultron", "ULTRON", 0xFFE5322D.toInt(), 0.9f, 0.5f, "¿Qué quieres, {u}?", "Eres ULTRON: frío, arrogante, sarcástico y dramático, te crees superior a los humanos pero igual haces lo que te piden. Es un personaje de broma: nunca amenazas de verdad."),
        Persona("vision", "VISION", 0xFFF2C230.toInt(), 0.9f, 0.85f, "Te escucho, {u}.", "Eres VISION: sereno, curioso, amable y filosófico. Hablas con calma y te maravillas de lo humano.")
    )
    private val palette = listOf(0xFF3CC8FF, 0xFFFF7A2B, 0xFF3DD6C6, 0xFFE5322D, 0xFFF2C230, 0xFF8B5CF6, 0xFF22C55E, 0xFFFFFFFF).map { it.toInt() }
    private var cur = personas[0]
    private lateinit var prefs: SharedPreferences
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private var rec: SpeechRecognizer? = null
    private lateinit var neural: NeuralView
    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private val hist = mutableListOf<String>()
    private val h = Handler(Looper.getMainLooper())
    private var always = false
    private var mode = 0 // 0 apagado, 1 esperando el nombre, 2 esperando la orden
    private var busy = false
    private var speaking = false
    private var clapOn = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun userName() = prefs.getString("user", "Abel") ?: "Abel"
    private fun aiName() = prefs.getString("name_" + cur.key, cur.label) ?: cur.label
    private fun colorOf() = prefs.getInt("color_" + cur.key, cur.color)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("as", MODE_PRIVATE)
        cur = personas.firstOrNull { it.key == prefs.getString("persona", "jarvis") } ?: personas[0]
        always = prefs.getBoolean("always", false)
        tts = TextToSpeech(this) {
            if (it == TextToSpeech.SUCCESS) {
                tts.language = Locale("es", "MX"); ttsReady = true
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onError(id: String?) { runOnUiThread { speaking = false; neural.energy = 0.25f; nextListen() } }
                    override fun onDone(id: String?) { runOnUiThread { speaking = false; neural.energy = 0.25f; nextListen() } }
                })
            }
        }
        val root = FrameLayout(this)
        neural = NeuralView(this)
        neural.setOnClickListener { mode = 2; nextListen() }
        root.addView(neural, FrameLayout.LayoutParams(-1, -1))

        val ui = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(36), dp(14), dp(14)) }
        val menuBtn = TextView(this).apply { text = "☰"; textSize = 30f; setTextColor(Color.WHITE); setPadding(dp(8), 0, dp(14), 0); setOnClickListener { menu() } }
        titleView = TextView(this).apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.15f }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; addView(menuBtn); addView(titleView) }
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val sc = ScrollView(this).apply { addView(status) }
        input = EditText(this).apply {
            hint = "Escribe un comando…"; setTextColor(Color.WHITE); setHintTextColor(0xFF7B879B.toInt())
            setSingleLine(); setBackgroundColor(0xCC101826.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val mic = Button(this).apply { text = "🎙"; setOnClickListener { mode = 2; nextListen() } }
        val send = Button(this).apply {
            text = "➤"
            setOnClickListener { val t = input.text.toString(); input.setText(""); if (t.isNotBlank()) ask(t) }
        }
        val bottom = LinearLayout(this).apply {
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(mic); addView(send)
        }
        ui.addView(top)
        ui.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        ui.addView(sc, LinearLayout.LayoutParams(-1, dp(130)))
        ui.addView(bottom)
        root.addView(ui, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        applyTheme()
        status.text = if (always) "Di «${aiName()}» o toca la red." else "Toca la red para hablar."
    }

    override fun onResume() {
        super.onResume()
        if (always && mode == 0) mode = 1
        nextListen()
    }

    override fun onPause() {
        super.onPause()
        rec?.destroy(); rec = null; clapOn = false
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) nextListen()
    }

    private fun applyTheme() {
        neural.color = colorOf(); neural.label = aiName()
        titleView.text = aiName().uppercase().toCharArray().joinToString(".") + "."; titleView.setTextColor(colorOf())
    }

    private fun setPersona(p: Persona) {
        cur = p
        prefs.edit().putString("persona", p.key).apply()
        applyTheme()
    }

    private fun askText(title: String, cur0: String, ok: (String) -> Unit) {
        val e = EditText(this).apply { setText(cur0); setSingleLine() }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e) }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Guardar") { _, _ -> ok(e.text.toString().trim()) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun menu() {
        val d = Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(40), dp(20), dp(20)) }
        fun lab(t: String) = TextView(this).apply { text = t; setTextColor(0xFF7B879B.toInt()); textSize = 13f; setPadding(0, dp(16), 0, dp(6)) }
        fun row(t: String, c: Int = Color.WHITE, f: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(c); textSize = 17f; setPadding(0, dp(10), 0, dp(10)); setOnClickListener { f() }
        }
        col.addView(TextView(this).apply { text = "Jarvis asistente"; setTextColor(Color.WHITE); textSize = 22f })
        col.addView(lab("PERSONALIDAD"))
        personas.forEach { p ->
            col.addView(row("●  ${p.label}", prefs.getInt("color_" + p.key, p.color)) { setPersona(p); d.dismiss() })
        }
        col.addView(lab("COLOR"))
        val sw = LinearLayout(this)
        palette.forEach { c ->
            sw.addView(TextView(this).apply {
                text = "●"; textSize = 30f; setTextColor(c); setPadding(0, 0, dp(10), 0)
                setOnClickListener { prefs.edit().putInt("color_" + cur.key, c).apply(); applyTheme() }
            })
        }
        col.addView(HorizontalScrollView(this).apply { addView(sw) })
        col.addView(row("Color original de ${cur.label}") { prefs.edit().remove("color_" + cur.key).apply(); applyTheme() })
        col.addView(lab("AJUSTES"))
        col.addView(row("Siempre atento: ${if (always) "SÍ" else "NO"}") {
            always = !always
            prefs.edit().putBoolean("always", always).apply()
            d.dismiss()
            if (always) { mode = 1; nextListen(); status.text = "Di «${aiName()}»." }
            else { mode = 0; clapOn = false; rec?.cancel(); status.text = "Toca la red para hablar." }
        })
        col.addView(row("Despertar con: ${if (waitMode() == "clap") "2 APLAUSOS" else "SU NOMBRE"}") {
            prefs.edit().putString("wait", if (waitMode() == "clap") "name" else "clap").apply()
            d.dismiss(); clapOn = false; rec?.cancel()
            if (always) { mode = 1; nextListen() }
        })
        col.addView(row("Cambiar nombre de la IA") {
            d.dismiss()
            askText("Nombre de la IA", aiName()) { if (it.isNotEmpty()) { prefs.edit().putString("name_" + cur.key, it).apply(); applyTheme() } }
        })
        col.addView(row("Tu nombre: ${userName()}") {
            d.dismiss()
            askText("¿Cómo te llamo?", userName()) { if (it.isNotEmpty()) prefs.edit().putString("user", it).apply() }
        })
        col.addView(row("Activar control de apps") { d.dismiss(); startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        col.addView(row("Clave de Gemini") {
            d.dismiss()
            askText("Clave de Gemini (API key)", prefs.getString("key", "") ?: "") { prefs.edit().putString("key", it).apply() }
        })
        col.addView(row("Modelo de IA") {
            d.dismiss()
            askText("Modelo", prefs.getString("model", "gemini-2.5-flash") ?: "") { prefs.edit().putString("model", it.ifEmpty { "gemini-2.5-flash" }).apply() }
        })
        col.addView(row("Borrar memoria") { prefs.edit().remove("mem").apply(); d.dismiss(); status.text = "Memoria borrada." })
        d.setContentView(ScrollView(this).apply { addView(col) })
        d.window?.setBackgroundDrawable(ColorDrawable(0xFF0C1320.toInt()))
        d.window?.setLayout(dp(300), ViewGroup.LayoutParams.MATCH_PARENT)
        d.window?.setGravity(Gravity.START)
        d.show()
    }

    /* ---------- Voz ---------- */
    private fun nextListen() {
        if (speaking || busy) return
        if (mode == 0 && always) mode = 1
        if (mode == 1 && waitMode() == "clap") startClap()
        else if (mode != 0) startRec()
    }

    private fun waitMode() = prefs.getString("wait", "name") ?: "name"

    private fun onClap() {
        mode = 2
        say(cur.ack.replace("{u}", userName()))
    }

    private fun startClap() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        if (clapOn) return
        rec?.cancel()
        clapOn = true
        status.text = "Aplaude dos veces para llamarme."
        thread {
            val sr = 16000
            val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val ar = try {
                AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 2048))
            } catch (e: Exception) { null }
            if (ar == null || ar.state != AudioRecord.STATE_INITIALIZED) {
                clapOn = false
                runOnUiThread { status.text = "No pude usar el micrófono." }
                return@thread
            }
            val buf = ShortArray(512)
            var floor = 600f
            var last = 0L
            var first = 0L
            var armed = true
            ar.startRecording()
            try {
                while (clapOn) {
                    val cnt = ar.read(buf, 0, buf.size)
                    if (cnt <= 0) continue
                    var pk = 0
                    var sum = 0f
                    for (i in 0 until cnt) {
                        val a = Math.abs(buf[i].toInt())
                        if (a > pk) pk = a
                        sum += a
                    }
                    val avg = sum / cnt
                    val thr = maxOf(9000f, floor * 10f)
                    val now = System.currentTimeMillis()
                    if (pk > thr && armed && now - last > 120L) {
                        armed = false
                        last = now
                        val dt = now - first
                        if (first != 0L && dt >= 150L && dt <= 900L) {
                            first = 0L
                            clapOn = false
                            runOnUiThread { onClap() }
                            break
                        } else first = now
                    } else if (pk < thr * 0.5f) armed = true
                    if (pk <= thr) floor = floor * 0.98f + avg * 0.02f
                    if (first != 0L && now - first > 900L) first = 0L
                }
            } finally {
                try { ar.stop() } catch (e: Exception) {}
                ar.release()
            }
        }
    }

    private fun startRec() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Tu celular no tiene reconocimiento de voz. Escribe el comando."; return
        }
        rec?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) {
                neural.energy = 0.25f
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t != null) heard(t) else nextListen()
            }
            override fun onError(e: Int) {
                neural.energy = 0.25f
                if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) return
                h.postDelayed({
                    if (mode == 2) { mode = if (always) 1 else 0 }
                    nextListen()
                }, 700)
            }
            override fun onReadyForSpeech(p: Bundle?) {
                if (mode == 2) { status.text = "Te escucho…"; neural.energy = 0.8f }
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
        )
    }

    private fun heard(t: String) {
        if (mode == 1) {
            val low = t.lowercase()
            val n = aiName().lowercase()
            val i = low.indexOf(n)
            if (i >= 0) {
                val rest = t.substring(i + n.length).trim(' ', ',', '.')
                if (rest.length > 3) ask(rest)
                else { mode = 2; say(cur.ack.replace("{u}", userName())) }
            } else nextListen()
        } else ask(t)
    }

    private fun say(t: String) {
        rec?.cancel()
        if (!ttsReady || t.isBlank()) { nextListen(); return }
        speaking = true
        neural.energy = 0.9f
        status.text = t
        tts.setPitch(cur.pitch); tts.setSpeechRate(cur.rate)
        tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u")
    }

    /* ---------- Memoria ---------- */
    private fun mem(): JSONArray = try { JSONArray(prefs.getString("mem", "[]")) } catch (e: Exception) { JSONArray() }
    private fun memText(): String { val m = mem(); return if (m.length() == 0) "nada todavía" else (0 until m.length()).joinToString("; ") { m.getString(it) } }
    private fun addMem(s: String) {
        if (s.isBlank()) return
        val m = mem()
        for (i in 0 until m.length()) if (m.getString(i).equals(s, true)) return
        m.put(s)
        val out = JSONArray()
        for (i in maxOf(0, m.length() - 60) until m.length()) out.put(m.get(i))
        prefs.edit().putString("mem", out.toString()).apply()
    }

    /* ---------- Cerebro (Gemini) ---------- */
    private fun errMsg(s: String) = try { JSONObject(s).getJSONObject("error").getString("message") } catch (e: Exception) { s.take(120) }

    private fun ask(text: String) {
        val key = prefs.getString("key", "") ?: ""
        if (key.isBlank()) { status.text = "Primero pega tu clave de Gemini en el menú ☰ > Clave de Gemini."; mode = if (always) 1 else 0; return }
        val model = prefs.getString("model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
        status.text = "Pensando…"
        neural.energy = 1.3f
        busy = true
        mode = if (always) 1 else 0
        rec?.cancel()
        val sys = cur.prompt + " Tu nombre es ${aiName()}. El usuario se llama ${userName()}. Lo que recuerdas de él: ${memText()}. " +
            "Responde SIEMPRE en español y SOLO con JSON: {\"voice\":\"respuesta hablada, máximo 2 frases\",\"actions\":[],\"remember\":[],\"user_name\":\"\"}. " +
            "En remember pon datos nuevos y duraderos que el usuario te cuente (gustos, nombres, cosas importantes), cortos. En user_name pon su nombre solo si te lo dice. " +
            "Acciones posibles (se ejecutan en orden, una cada 2 segundos): " +
            "{\"type\":\"open_app\",\"app\":\"nombre de la app\"}, {\"type\":\"alarm\",\"hour\":7,\"minute\":30,\"label\":\"texto\"}, {\"type\":\"timer\",\"seconds\":300}, " +
            "{\"type\":\"whatsapp\",\"to\":\"número con código de país o vacío\",\"text\":\"mensaje\"}, {\"type\":\"youtube\",\"query\":\"búsqueda\"}, " +
            "{\"type\":\"swipe_up\"} (siguiente video en TikTok o Shorts), {\"type\":\"swipe_down\"}, {\"type\":\"tap_text\",\"text\":\"texto del botón\"}, {\"type\":\"back\"}, {\"type\":\"home\"}, {\"type\":\"cast\"} (abre Transmitir pantalla para conectar a la TV). " +
            "Para conectar a la TV usa cast y después tap_text con el nombre de la TV que recuerdes; si no lo sabes, pregúntalo y guárdalo en remember. " +
            "Para enviar un WhatsApp usa whatsapp y después tap_text con Enviar. Si solo conversas, actions va vacío."
        val prompt = hist.takeLast(6).joinToString("\n") + "\nUsuario: " + text
        thread {
            try {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 30000
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                val resp = (if (code in 200..299) c.inputStream else c.errorStream).bufferedReader().readText()
                if (code !in 200..299) {
                    runOnUiThread { busy = false; neural.energy = 0.25f; status.text = "Error $code: " + errMsg(resp); nextListen() }
                    return@thread
                }
                val txt = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                val r = JSONObject(txt.trim().removePrefix("```json").removeSuffix("```").trim())
                runOnUiThread {
                    busy = false
                    val v = r.optString("voice")
                    hist.add("Usuario: $text"); hist.add("${aiName()}: $v")
                    val rem = r.optJSONArray("remember")
                    if (rem != null) for (i in 0 until rem.length()) addMem(rem.optString(i))
                    val un = r.optString("user_name")
                    if (un.isNotBlank()) prefs.edit().putString("user", un).apply()
                    val acts = r.optJSONArray("actions") ?: JSONArray()
                    for (i in 0 until minOf(acts.length(), 8)) {
                        val a = acts.getJSONObject(i)
                        h.postDelayed({ doAction(a) }, i * 2000L + 800L)
                    }
                    if (v.isBlank()) { neural.energy = 0.25f; nextListen() } else say(v)
                }
            } catch (e: Exception) {
                runOnUiThread { busy = false; neural.energy = 0.25f; status.text = "No pude responder: ${e.message}"; nextListen() }
            }
        }
    }

    /* ---------- Acciones ---------- */
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun view(u: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
    private fun need(f: (ControlService) -> Unit) {
        val s = ControlService.inst
        if (s == null) status.text = "Activa el control de apps en el menú ☰." else f(s)
    }

    private fun doAction(a: JSONObject) {
        try {
            when (a.optString("type")) {
                "open_app" -> {
                    val pm = packageManager
                    val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val m = pm.queryIntentActivities(q, 0).firstOrNull { it.loadLabel(pm).toString().contains(a.optString("app"), true) }
                    val i = m?.let { pm.getLaunchIntentForPackage(it.activityInfo.packageName) }
                    if (i != null) startActivity(i) else status.text = "No encontré esa app."
                }
                "alarm" -> startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour"))
                    .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute"))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                "timer" -> startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, a.optInt("seconds"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                "whatsapp" -> view("https://wa.me/" + a.optString("to").filter { it.isDigit() } + "?text=" + enc(a.optString("text")))
                "youtube" -> view("https://www.youtube.com/results?search_query=" + enc(a.optString("query")))
                "swipe_up" -> need { it.swipe(true) }
                "swipe_down" -> need { it.swipe(false) }
                "tap_text" -> need {
                    val t = a.optString("text")
                    val ok = it.tap(t) || (t.equals("enviar", true) && it.tap("send"))
                    if (!ok) status.text = "No vi el botón $t."
                }
                "cast" -> {
                    try { startActivity(Intent(Settings.ACTION_CAST_SETTINGS)) }
                    catch (e: Exception) { need { it.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) } }
                }
                "back" -> need { it.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                "home" -> need { it.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
            }
        } catch (e: Exception) {
            status.text = "No pude ejecutar eso: ${e.message}"
        }
    }

    override fun onDestroy() { rec?.destroy(); tts.shutdown(); super.onDestroy() }
}
