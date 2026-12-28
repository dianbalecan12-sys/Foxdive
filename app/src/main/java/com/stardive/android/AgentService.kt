package com.stardive.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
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
- To answer a question, output: say <short answer>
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
    @Volatile private var run = 0   // bumping this cancels the current task
    @Volatile private var continuous = false
    private var busy = false
        set(value) { field = value; fox.running = value }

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
        }
        tts = TextToSpeech(this) {}.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "fox") main.post {
                        if (continuous && !busy) listen()
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == "fox") main.post {
                        if (continuous && !busy) listen()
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

    private fun stop(label: String) {
        continuous = false
        run++
        busy = false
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
            if (result != TextToSpeech.SUCCESS && continuous && id == run) {
                main.postDelayed({ if (continuous && !busy && id == run) listen() }, 400)
            }
        }
    }

    private fun listen() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0 || !SpeechRecognizer.isRecognitionAvailable(this)) {
            continuous = false
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        tts?.stop()
        busy = true
        button.text = L.t(this, L.LISTEN)
        val token = run
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                private fun first(r: Bundle?) = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                override fun onResults(r: Bundle) {
                    val said = first(r)?.trim()
                    if (said.isNullOrBlank()) {
                        if (continuous && token == run) main.postDelayed({ if (continuous && token == run) listen() }, 300)
                        else stop("Foxdive")
                    } else {
                        start(said)
                    }
                }
                override fun onPartialResults(p: Bundle?) { first(p)?.takeIf { it.isNotBlank() }?.let { button.text = it } }
                override fun onError(e: Int) {
                    val retryable = e in listOf(
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                        SpeechRecognizer.ERROR_CLIENT
                    )
                    if (continuous && retryable && token == run) {
                        main.postDelayed({ if (continuous && token == run) listen() }, 450)
                    } else if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        stop("${L.t(this@AgentService, L.ERROR)} $e")
                    } else if (!continuous) {
                        stop("${L.t(this@AgentService, L.ERROR)} $e")
                    } else {
                        main.postDelayed({ if (continuous && token == run) listen() }, 700)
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

    // A clickable row often has its label on a child.
    private fun label(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return "password field"
        val own = (n.text ?: n.contentDescription)?.toString()
        return own ?: (0 until n.childCount).mapNotNull { n.getChild(it) }.joinToString(" ") { label(it) }
    }

    private fun ask(key: String, user: String): String {
        val body = JSONObject()
            .put("model", "deepseek/deepseek-v4.1-flash-1214")
            .put("max_tokens", 250)
            .put("temperature", 0)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", PROMPT + "\nWrite say, done and confirm text in " + L.names[L.lang(this)]))
                .put(JSONObject().put("role", "user").put("content", user)))
        val c = URL("https://openrouter.ai/api/v1/chat/completions").openConnection() as HttpURL
