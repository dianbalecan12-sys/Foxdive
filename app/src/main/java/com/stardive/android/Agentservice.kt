package com.stardive.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.sqrt

private val MODELS = listOf(
    "deepseek/deepseek-v4.1-flash-1214",
    "z-ai/glm-5.3-flash",
    "nvidia/nemotron-3.5-lightning:free",
    "google/gemma-4-26b-a4b-it:free",
    "liquid/lfm-3-1.7b:free"
)

private val PROMPT = """
You are Foxdive, a fast Android phone-control agent.
Read the Instruction, Steps taken, and numbered Elements list, then output ONLY command lines (no markdown, no explanations, no extra text).

Available commands (one per line):
tap <number>        Tap the element with that exact number
type <text>         Type text into the currently focused input field
enter               Press the keyboard Enter / Search key
open <App Name>     Open an installed app by name (e.g. open YouTube)
home                Go to the home screen
back                Press the Back button
swipe up|down|left|right   Swipe the screen
wait <seconds>      Wait 1 to 10 seconds for loading
confirm <label>     Warn before any risky action (send, post, pay, buy, delete)
say <message>       Speak an answer to the user and stop
done <message>      Report completion to the user and stop

Rules:
- Output valid commands only. Never write conversational prose.
- To answer a question or take a turn in a game (like chess), output: say <short answer or move>
- For tapping an input field and typing, output tap <number> first and let the next step type.
- Do not repeat a step that already succeeded.
- Always finish with done <short summary> or say <short answer>.
""".trimIndent()

// Same idea as the iOS RiskGate, plus Arabic labels.
private val RISKY = Regex("\\b(send|post|reply|publish|submit|pay|buy|purchase|subscribe|transfer|confirm|order|delete|remove|erase|envoyer|publier|payer|acheter|supprimer|enviar|publicar|pagar|comprar|eliminar|borrar|gönder|paylaş|öde|satın al|sil)\\b|إرسال|ارسال|نشر|دفع|شراء|حذف|مسح|تأكيد|تحويل", RegexOption.IGNORE_CASE)

class AgentService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var button: TextView
    private lateinit var fox: FoxView
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var partialSubmit: Runnable? = null
    @Volatile private var run = 0   // bumping this cancels the current task
    @Volatile private var continuous = false
    @Volatile private var bargeActive = false
    private var bargeThread: Thread? = null
    private var busy = false
        set(value) { field = value; fox.running = value }

    private fun currentModel(): String {
        val idx = getSharedPreferences("stardive", MODE_PRIVATE).getInt("model_idx", 0)
            .coerceIn(0, MODELS.lastIndex)
        return MODELS[idx]
    }

    private fun cycleModel() {
        val prefs = getSharedPreferences("stardive", MODE_PRIVATE)
        val next = (prefs.getInt("model_idx", 0) + 1) % MODELS.size
        prefs.edit().putInt("model_idx", next).apply()
        val shortName = MODELS[next].substringAfter('/')
        button.text = "Model: $shortName".take(60)
        main.postDelayed({ if (!busy && !continuous) button.text = "Foxdive" }, 1800)
    }

    override fun onServiceConnected() {
        val dp = resources.displayMetrics.density
        fox = FoxView(this)
        button = TextView(this).apply {
            text = "Foxdive"; textSize = 15f; setTextColor(Color.WHITE); maxLines = 2
            maxWidth = (200 * dp).toInt(); setPadding((10 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            background = glassShape(100f, Color.argb(235, 34, 22, 50)).apply { setStroke(4, Color.rgb(255, 122, 26)) }
            addView(fox, (52 * dp).toInt(), (34 * dp).toInt())
            addView(button)
            setOnClickListener {
                if (busy || continuous) stop("Foxdive")
                else {
                    continuous = true
                    listen()
                }
            }
            setOnLongClickListener {
                cycleModel()
                true
            }
        }
        tts = TextToSpeech(this) {}.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "fox") {
                        stopBargeIn()
                        main.post {
                            if (continuous && !busy) listen()
                        }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == "fox") {
                        stopBargeIn()
                        main.post {
                            if (continuous && !busy) listen()
                        }
                    }
                }
            })
        }
        val params = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        val windows = getSystemService(WindowManager::class.java)
        var downX = 0f; var downY = 0f; var fromX = 0; var fromY = 0; var moved = false
        pill.setOnTouchListener { v, e ->
            val dx = e.rawX - downX; val dy = e.rawY - downY
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; fromX = params.x; fromY = params.y; moved = false }
                MotionEvent.ACTION_MOVE -> if (moved || dx * dx + dy * dy > 400) {
                    moved = true; params.x = fromX + dx.toInt(); params.y = fromY + dy.toInt()
                    windows.updateViewLayout(v, params)
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
        windows.addView(pill, params)
    }

    private fun startBargeInWatcher(token: Int) {
        stopBargeIn()
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) return
        bargeActive = true
        bargeThread = thread {
            var recorder: AudioRecord? = null
            try {
                val sampleRate = 16000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) return@thread
                val bufSize = minBuf.coerceAtLeast(3200)
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) return@thread
                recorder.startRecording()
                val buf = ShortArray(bufSize / 2)
                var loudHits = 0
                // Small grace period so the speaker start pop doesn't self-interrupt.
                Thread.sleep(350)
                while (bargeActive && continuous && token == run) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        var sum = 0.0
                        for (i in 0 until read) {
                            val s = buf[i].toDouble()
                            sum += s * s
                        }
                        val rms = sqrt(sum / read)
                        if (rms > 4800.0) {
                            loudHits++
                            if (loudHits >= 2) {
                                bargeActive = false
                                main.post {
                                    if (continuous && token == run) {
                                        tts?.stop()
                                        main.postDelayed({
                                            if (continuous && token == run) listen()
                                        }, 120)
                                    }
                                }
                                break
                            }
                        } else {
                            loudHits = 0
                        }
                    }
                }
            } catch (_: Exception) {
                // Ignore if device blocks parallel mic capture during TTS.
            } finally {
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
            }
        }
    }

    private fun stopBargeIn() {
        bargeActive = false
        bargeThread = null
    }

    private fun clearPartialTimer() {
        partialSubmit?.let { main.removeCallbacks(it) }
        partialSubmit = null
    }

    private fun stop(label: String) {
        continuous = false
        run++
        busy = false
        stopBargeIn()
        clearPartialTimer()
        tts?.stop()
        recognizer?.cancel()
        button.text = label
    }

    private fun status(id: Int, s: String) = main.post { if (id == run) button.text = s.take(60) }

    private fun speakAndContinue(id: Int, text: String) {
        main.post {
            if (id != run) return@post
            busy = false
            button.text = text.take(60)
            val result = if (text.isNotBlank() && tts != null) {
                tts?.setLanguage(java.util.Locale.forLanguageTag(L.speech(this)))
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "fox")
            } else TextToSpeech.ERROR
            if (result == TextToSpeech.SUCCESS) {
                if (continuous && id == run) startBargeInWatcher(id)
            } else if (continuous && id == run) {
                main.postDelayed({ if (continuous && !busy && id == run) listen() }, 350)
            }
        }
    }

    private fun listen() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0 || !SpeechRecognizer.isRecognitionAvailable(this)) {
            continuous = false
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        stopBargeIn()
        clearPartialTimer()
        tts?.stop()
        busy = true
        button.text = L.t(this, L.LISTEN)
        val token = run
        var submitted = false
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                private fun first(r: Bundle?) = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                private fun submit(text: String) {
                    if (submitted || token != run) return
                    submitted = true
                    clearPartialTimer()
                    recognizer?.cancel()
                    start(text)
                }
                override fun onResults(r: Bundle) {
                    if (submitted || token != run) return
                    val said = first(r)?.trim()
                    if (said.isNullOrBlank()) {
                        clearPartialTimer()
                        if (continuous && token == run) main.postDelayed({ if (continuous && token == run) listen() }, 250)
                        else stop("Foxdive")
                    } else {
                        submit(said)
                    }
                }
                override fun onPartialResults(p: Bundle?) {
                    if (submitted || token != run) return
                    val text = first(p)?.trim().orEmpty()
                    if (text.isBlank()) return
                    button.text = text.take(60)
                    clearPartialTimer()
                    val task = Runnable { submit(text) }
                    partialSubmit = task
                    main.postDelayed(task, 950L)
                }
                override fun onError(e: Int) {
                    if (submitted || token != run) return
                    clearPartialTimer()
                    val retryable = e in listOf(
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                        SpeechRecognizer.ERROR_CLIENT
                    )
                    if (continuous && retryable && token == run) {
                        main.postDelayed({ if (continuous && token == run) listen() }, 400)
                    } else if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        stop("${L.t(this@AgentService, L.ERROR)} $e")
                    } else if (!continuous) {
                        stop("${L.t(this@AgentService, L.ERROR)} $e")
                    } else {
                        main.postDelayed({ if (continuous && token == run) listen() }, 650)
                    }
                }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, L.speech(this@AgentService)))
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val task = java.util.concurrent.FutureTask(block); main.post(task); return task.get()
    }

    private fun screen(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo) {
            if (n.isVisibleToUser && (n.isClickable || n.isEditable || !n.text.isNullOrEmpty())) found += n
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        rootInActiveWindow?.let(::walk)
        return found.take(80)
    }

    private fun label(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return "password field"
        val own = (n.text ?: n.contentDescription)?.toString()
        return own ?: (0 until n.childCount).mapNotNull { n.getChild(it) }.joinToString(" ") { label(it) }
    }

    private fun ask(key: String, user: String): String {
        val body = JSONObject()
            .put("model", currentModel())
            .put("max_tokens", 250)
            .put("temperature", 0)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", PROMPT + "\nWrite say, done and confirm text in " + L.names[L.lang(this)]))
                .put(JSONObject().put("role", "user").put("content", user)))
        var lastError: Exception? = null
        for (attempt in 1..2) {
            try {
                val c = URL("https://openrouter.ai/api/v1/chat/completions").openConnection() as HttpURLConnection
                c.connectTimeout = 7000; c.readTimeout = 15000; c.doOutput = true
                c.setRequestProperty("Authorization", "Bearer $key")
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                if (code == 401) error("HTTP 401")
                if (code != 200) {
                    if (attempt == 1 && (code == 429 || code in 500..599)) {
                        Thread.sleep(500)
                        continue
                    }
                    error("HTTP $code")
                }
                return JSONObject(c.inputStream.bufferedReader().readText())
                    .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            } catch (e: Exception) {
                lastError = e
                if (e.message == "HTTP 401" || attempt == 2) throw e
                Thread.sleep(500)
            }
        }
        throw lastError ?: IllegalStateException("Network error")
    }

    private fun tryInstantCommand(goal: String): String? {
        val q = goal.lowercase().trim()
        if (q.startsWith("open ") && q.length > 5) {
            val appName = goal.trim().substring(5).trim().trimEnd('.', '!', '?')
            if (onMain { act("open", appName, null) }) return "Opened $appName."
        }
        return when (q.trimEnd('.', '!', '?')) {
            "stop listening", "stop foxdive", "never mind", "cancel" -> {
                main.post { stop("Foxdive") }
                "__STOP__"
            }
            "home", "go home" -> {
                onMain { act("home", "", null) }
                "Done."
            }
            "back", "go back" -> {
                onMain { act("back", "", null) }
                "Done."
            }
            "scroll down", "swipe down" -> {
                onMain { act("swipe", "down", null) }
                "Done."
            }
            "scroll up", "swipe up" -> {
                onMain { act("swipe", "up", null) }
                "Done."
            }
            else -> null
        }
    }

    private fun start(goal: String) {
        val id = ++run
        val key = getSharedPreferences("stardive", MODE_PRIVATE).getString("key", "")!!
        thread {
            val instant = tryInstantCommand(goal)
            if (instant == "__STOP__") return@thread
            if (instant != null) {
                speakAndContinue(id, instant)
                return@thread
            }

            var end = L.t(this, L.STOPPED)
            try {
                val history = mutableListOf<String>()
                steps@ for (step in 1..60) {
                    if (id != run) return@thread
                    status(id, goal)
                    val nodes = onMain { screen() }
                    val list = onMain {
                        nodes.mapIndexed { i, n ->
                            "${i + 1} ${n.className?.toString()?.substringAfterLast('.')} \"${label(n).take(50)}\""
                        }.joinToString("\n")
                    }
                    val recent = history.takeLast(12)
                    val reply = ask(key, "Instruction: $goal\nSteps taken: $recent\nElements:\n$list")
                    var approved = false
                    for (line in reply.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                        if (id != run) return@thread
                        val verb = line.substringBefore(' ')
                        val arg = line.substringAfter(' ', "").trim().removeSurrounding("\"")
                        if (verb == "done" || verb == "say") { end = arg; break@steps }
                        val node = if (verb == "tap") arg.toIntOrNull()?.let { nodes.getOrNull(it - 1) } else null
                        val risk = when {
                            verb == "confirm" -> arg
                            node != null -> onMain { label(node) }.takeIf { RISKY.containsMatchIn(it) }
                            verb == "enter" -> "Enter"
                            else -> null
                        }
                        if (risk != null && !approved) {
                            for (s in 3 downTo 1) {
                                status(id, "$risk ($s) " + L.t(this, L.CANCEL)); Thread.sleep(1000)
                                if (id != run) return@thread
                            }
                            approved = true
                        }
                        if (verb == "confirm") continue
                        val ok = onMain { id == run && act(verb, arg, node) }
                        history += "$line -> ${if (ok) "ok" else "failed"}"
                        if (verb != "tap" && verb != "type") approved = false
                        Thread.sleep(
                            when (verb) {
                                "wait" -> (arg.toLongOrNull() ?: 1).coerceIn(1, 10) * 1000
                                "open" -> 650
                                else -> 250
                            }
                        )
                        if (!ok || verb in listOf("open", "home", "back", "swipe", "enter", "tap")) break
                    }
                }
            } catch (e: Exception) {
                end = if (e.message == "HTTP 401") L.t(this, L.BADKEY) else e.message ?: e.javaClass.simpleName
            }
            speakAndContinue(id, end)
        }
    }

    private fun act(verb: String, arg: String, node: AccessibilityNodeInfo?): Boolean {
        val field = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return when (verb) {
            "tap" -> if (node == null) false else {
                val r = Rect().also(node::getBoundsInScreen)
                val refreshed = node.refresh()
                (refreshed && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) ||
                    (r.width() > 0 && r.height() > 0 && gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), 60))
            }
            "type" -> field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, arg) }) == true
            "enter" -> field?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "swipe" -> {
                val m = resources.displayMetrics
                val x = m.widthPixels / 2f; val y = m.heightPixels / 2f
                val dx = when (arg) { "left" -> -x * .7f; "right" -> x * .7f; else -> 0f }
                val dy = when (arg) { "up" -> -y * .5f; "down" -> y * .5f; else -> 0f }
                gesture(x - dx / 2, y - dy / 2, x + dx / 2, y + dy / 2, 300)
            }
            "open" -> {
                val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                val app = apps.firstOrNull { it.loadLabel(packageManager).toString().equals(arg, true) }
                    ?: apps.firstOrNull { it.loadLabel(packageManager).toString().contains(arg, true) }
                val intent = app?.let { packageManager.getLaunchIntentForPackage(it.activityInfo.packageName) }
                if (intent != null) startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                intent != null
            }
            "wait" -> true
            else -> false
        }
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onDestroy() { continuous = false; run++; stopBargeIn(); clearPartialTimer(); recognizer?.destroy(); tts?.shutdown(); super.onDestroy() }
    override fun onInterrupt() = stop("Foxdive")
}