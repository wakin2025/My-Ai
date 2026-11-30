package com.wakin.myai

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.sqrt

object SpeakerStore {
    private const val PREFS = "myai_spk"
    private const val KEY = "vec"
    private const val ON = "on"

    fun has(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY)

    fun isEnabled(ctx: Context): Boolean =
        has(ctx) && ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ON, enabled).apply()
    }

    fun save(ctx: Context, vec: FloatArray) {
        val arr = JSONArray()
        for (v in vec) arr.put(v.toDouble())
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, arr.toString())
            .putBoolean(ON, true)
            .apply()
    }

    fun load(ctx: Context): FloatArray? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return null
        return try {
            val arr = JSONArray(s)
            FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        } catch (e: Exception) {
            null
        }
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).putBoolean(ON, false).apply()
    }

    fun extractSpk(jsonStr: String): FloatArray? {
        return try {
            val arr = JSONObject(jsonStr).optJSONArray("spk") ?: return null
            if (arr.length() == 0) return null
            FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        } catch (e: Exception) {
            null
        }
    }

    fun similarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom == 0.0) 0f else (dot / denom).toFloat()
    }
}

object VoskFiles {
    const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    const val MODEL_DIR = "vosk-model-small-en-us-0.15"

    const val SPK_URL = "https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip"
    const val SPK_DIR = "vosk-model-spk-0.4"

    fun ensureMainModel(ctx: Context, onStatus: (String) -> Unit): File {
        val root = File(ctx.filesDir, "vosk")
        val marker = File(root, "ready")
        if (!marker.exists()) {
            root.mkdirs()
            onStatus("Prothom bar: main model namachhi (~40MB)...")
            val zip = File(ctx.cacheDir, "model.zip")
            download(MODEL_URL, zip)
            onStatus("Main model khulchi...")
            unzip(zip, root)
            zip.delete()
            marker.writeText("ok")
        }
        return File(root, MODEL_DIR)
    }

    fun ensureSpkModel(ctx: Context, onStatus: (String) -> Unit): File {
        val root = File(ctx.filesDir, "vosk-spk")
        val marker = File(root, "ready")
        if (!marker.exists()) {
            root.mkdirs()
            onStatus("Voice model namachhi (~13MB)...")
            val zip = File(ctx.cacheDir, "spk.zip")
            download(SPK_URL, zip)
            onStatus("Voice model khulchi...")
            unzip(zip, root)
            zip.delete()
            marker.writeText("ok")
        }
        return File(root, SPK_DIR)
    }

    private fun download(urlStr: String, out: File) {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        conn.instanceFollowRedirects = true
        conn.inputStream.use { inp ->
            out.outputStream().use { o -> inp.copyTo(o) }
        }
    }

    private fun unzip(zipFile: File, destDir: File) {
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val f = File(destDir, entry.name)
                if (entry.isDirectory) {
                    f.mkdirs()
                } else {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { o -> zis.copyTo(o) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
}

object VoiceEnroller {
    fun enroll(
        ctx: Context,
        onStatus: (String) -> Unit,
        onDone: (Boolean, String) -> Unit
    ) {
        thread {
            var model: Model? = null
            var spkModel: SpeakerModel? = null
            var rec: Recognizer? = null
            var audio: AudioRecord? = null
            try {
                val mainDir = VoskFiles.ensureMainModel(ctx, onStatus)
                val spkDir = VoskFiles.ensureSpkModel(ctx, onStatus)

                onStatus("Model load hocche...")
                model = Model(mainDir.absolutePath)
                spkModel = SpeakerModel(spkDir.absolutePath)
                rec = Recognizer(model, 16000.0f)
                rec.setSpeakerModel(spkModel)

                val minBuf = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                audio = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, 4096)
                )
                if (audio.state != AudioRecord.STATE_INITIALIZED) {
                    onDone(false, "Mic chalu kora jayni.")
                    return@thread
                }

                onStatus("Ekhon bolo: 'Nabo, amar kotha shuno' (4 second)...")
                audio.startRecording()
                val buf = ShortArray(2048)
                var total = 0
                val targetSamples = 16000 * 4
                while (total < targetSamples) {
                    val n = audio.read(buf, 0, buf.size)
                    if (n > 0) {
                        rec.acceptWaveForm(buf, n)
                        total += n
                    }
                }
                audio.stop()

                val res = rec.finalResult
                val vec = SpeakerStore.extractSpk(res)
                if (vec == null) {
                    onDone(false, "Voice bujha jayni, ektu jore abar try koro.")
                } else {
                    SpeakerStore.save(ctx, vec)
                    onDone(true, "Tomar voice save hoye geche! Ekhon shudhu tomar voice-ei Nabo jagbe.")
                }
            } catch (e: Throwable) {
                onDone(false, "Shomossha hoyeche: " + (e.message ?: e.toString()).take(80))
            } finally {
                try { audio?.release() } catch (e: Exception) {}
                try { rec?.close() } catch (e: Exception) {}
                try { spkModel?.close() } catch (e: Exception) {}
                try { model?.close() } catch (e: Exception) {}
            }
        }
    }
}

class WakeService : Service() {

    companion object {
        @Volatile
        var instance: WakeService? = null

        const val CHANNEL = "myai_wake"
        const val NOTIF_ID = 7

        val WORDS = listOf("nabo", "nobo", "noble", "nova")
        val IGNORE_WORDS = listOf("no", "nah", "not", "now", "know", "name", "[unk]")
        const val VOICE_THRESHOLD = 0.28f
    }

    private val handler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var spkModel: SpeakerModel? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private var listenLock: PowerManager.WakeLock? = null

    private var bgRecognizer: SpeechRecognizer? = null
    private var bgTts: TextToSpeech? = null
    private var bgTtsReady = false

    @Volatile private var alive = true
    @Volatile private var ready = false
    @Volatile private var bgActiveMode = false
    @Volatile private var bgListening = false
    @Volatile private var singleCommandMode = false
    private var started = false
    private var paused = false
    private var lastTrigger = 0L

    private val resumeTask = Runnable {
        paused = false
        if (!bgActiveMode) startListening()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        WakeWatchdog.schedule(this)
        bgTts = TextToSpeech(this) { status ->
            bgTtsReady = (status == TextToSpeech.SUCCESS)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (getSharedPreferences("myai", Context.MODE_PRIVATE).getBoolean("wake_on", false)) {
            WakeWatchdog.scheduleSoon(this)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            getSharedPreferences("myai", Context.MODE_PRIVATE).edit().putBoolean("wake_on", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground("Nabo shuru hocche...")
        if (!started) {
            started = true
            thread { prepareModel() }
        }
        return START_STICKY
    }

    private fun logToChat(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        try {
            val chatId = LifetimeChatStore.getActiveId(this)
            val ui = ArrayList(LifetimeChatStore.loadUi(this, chatId))
            val api = LifetimeChatStore.loadApi(this, chatId)
            ui.add(ChatHistoryStore.UiMsg(role, clean))
            if (role == "user" || role == "ai") {
                val apiRole = if (role == "user") "user" else "model"
                api.put(JSONObject().put("role", apiRole).put("parts", JSONArray().put(JSONObject().put("text", clean))))
            }
            LifetimeChatStore.saveChat(this, chatId, ui, api)
        } catch (_: Exception) {}
    }

    private fun isMediaOrCallActive(): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val inCall = am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
            inCall || am.isMusicActive
        } catch (e: Exception) {
            false
        }
    }

    private fun muteSystemBeepBriefly() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
            handler.postDelayed({
                try {
                    am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                    am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                } catch (_: Exception) {}
            }, 500L)
        } catch (_: Exception) {}
    }

    private fun acquireListenLock() {
        if (listenLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            listenLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myai:listen").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {}
    }

    private fun releaseListenLock() {
        try {
            if (listenLock?.isHeld == true) listenLock?.release()
        } catch (e: Exception) {}
        listenLock = null
    }

    private fun buildNotification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), flags)
        val stopIntent = Intent(this, WakeService::class.java)
        stopIntent.action = "STOP"
        val stop = PendingIntent.getService(this, 4, stopIntent, flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Nabo")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Bondho",
                    stop
                ).build()
            )
            .build()
    }

    private fun goForeground(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Nabo", NotificationManager.IMPORTANCE_LOW)
        )
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification(text: String) {
        if (!alive) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun prepareModel() {
        try {
            val mainDir = VoskFiles.ensureMainModel(this) { updateNotification(it) }
            val spkDir = VoskFiles.ensureSpkModel(this) { updateNotification(it) }
            if (!alive) return

            updateNotification("Model load hocche...")
            val m = Model(mainDir.absolutePath)
            val sm = SpeakerModel(spkDir.absolutePath)
            val grammar = JSONArray(WORDS + IGNORE_WORDS).toString()
            val r = Recognizer(m, 16000.0f, grammar)
            r.setSpeakerModel(sm)

            model = m
            spkModel = sm
            recognizer = r
            ready = true
            handler.post { if (alive && !paused && !bgActiveMode) startListening() }
        } catch (e: Throwable) {
            updateNotification("Nabo shuru hoyni: " + (e.message ?: e.toString()).take(80))
        }
    }

    private fun restartListening() {
        if (!alive || !ready || paused || bgActiveMode) return
        try { speech?.stop() } catch (e: Exception) {}
        try { speech?.shutdown() } catch (e: Exception) {}
        speech = null
        startListening()
    }

    private fun startListening() {
        if (!alive || !ready || paused || bgActiveMode) return
        if (speech != null) return
        val r = recognizer ?: return
        try {
            acquireListenLock()
            val s = SpeechService(r, 16000.0f)
            speech = s
            val status = if (SpeakerStore.isEnabled(this)) {
                "Shudhu tomar voice-er jonno shunchi..."
            } else {
                "'Nabo' bolle jagbo..."
            }
            updateNotification(status)
            s.startListening(object : VoskListener {
                override fun onPartialResult(hypothesis: String?) {
                    if (SpeakerStore.isEnabled(this@WakeService)) return
                    if (hasWakeWord(hypothesis, "partial")) triggerWake()
                }

                override fun onResult(hypothesis: String?) {
                    if (!hasWakeWord(hypothesis, "text")) return
                    if (!SpeakerStore.isEnabled(this@WakeService)) {
                        triggerWake()
                        return
                    }
                    val saved = SpeakerStore.load(this@WakeService)
                    if (saved == null) {
                        triggerWake()
                        return
                    }
                    val spk = SpeakerStore.extractSpk(hypothesis ?: "")
                    if (spk == null) {
                        updateNotification("Shobdo khub chhoto, ektu lombo kore 'Nabo' bolo")
                        return
                    }
                    val score = SpeakerStore.similarity(saved, spk)
                    val pct = (score * 100).toInt()
                    if (score >= VOICE_THRESHOLD) {
                        updateNotification("Tomar voice ($pct%) - Background-e shunchi")
                        triggerWake()
                    } else {
                        updateNotification("Onno voice ($pct%) - jagini")
                    }
                }

                override fun onFinalResult(hypothesis: String?) {}

                override fun onError(exception: Exception?) {
                    handler.postDelayed({ restartListening() }, 2000)
                }

                override fun onTimeout() {
                    handler.postDelayed({ restartListening() }, 1000)
                }
            })
        } catch (e: Exception) {
            updateNotification("Mic shomossha: " + (e.message ?: "").take(60))
            handler.postDelayed({ restartListening() }, 3000)
        }
    }

    private fun hasWakeWord(jsonStr: String?, key: String): Boolean {
        if (jsonStr.isNullOrEmpty()) return false
        val t = try {
            JSONObject(jsonStr).optString(key, "").lowercase(Locale.ROOT)
        } catch (e: Exception) {
            return false
        }
        val tokens = t.split(" ").filter { it.isNotEmpty() }
        return tokens.any { it in WORDS }
    }

    private fun triggerWake() {
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 2500L) return
        lastTrigger = now
        handler.post {
            if (bgActiveMode) return@post
            stopVoskOnly()
            bgActiveMode = true
            singleCommandMode = isMediaOrCallActive()
            acquireListenLock()
            try { ToneGenerator(AudioManager.STREAM_MUSIC, 75).startTone(ToneGenerator.TONE_PROP_ACK, 130) } catch (_: Exception) {}
            updateNotification(
                if (singleCommandMode) "Nabo Shunchi (1 command)..."
                else "Nabo Active — 'Ghumao' na bola porjonto shunchi"
            )
            handler.postDelayed({ startBgMic() }, 250L)
        }
    }

    private fun stopVoskOnly() {
        try { speech?.stop() } catch (_: Exception) {}
        try { speech?.shutdown() } catch (_: Exception) {}
        speech = null
    }

    private fun stopBgMic() {
        bgListening = false
        try { bgRecognizer?.cancel(); bgRecognizer?.destroy() } catch (_: Exception) {}
        bgRecognizer = null
    }

    private fun exitBgActiveMode(silent: Boolean = false) {
        bgActiveMode = false
        singleCommandMode = false
        stopBgMic()
        if (!silent) {
            try { ToneGenerator(AudioManager.STREAM_MUSIC, 75).startTone(ToneGenerator.TONE_PROP_NACK, 150) } catch (_: Exception) {}
        }
        updateNotification("'Nabo' bolle abar jagbo...")
        handler.postDelayed({
            if (alive && !paused && !bgActiveMode) startListening()
        }, 700L)
    }

    private fun speakBg(text: String) {
        val t = bgTts ?: return
        if (!bgTtsReady || text.isBlank()) return
        val tag = if (text.any { it in '\u0980'..'\u09FF' }) "bn-BD" else "en-US"
        t.setLanguage(Locale.forLanguageTag(tag))
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nabo_bg")
    }

    private fun startBgMic() {
        if (!alive || !bgActiveMode || paused) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        if (!singleCommandMode && isMediaOrCallActive()) {
            exitBgActiveMode(silent = true)
            return
        }

        stopBgMic()
        muteSystemBeepBriefly()

        val r = SpeechRecognizer.createSpeechRecognizer(this)
        bgRecognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { bgListening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { bgListening = false }

            override fun onError(error: Int) {
                bgListening = false
                if (!alive || !bgActiveMode || paused) return
                if (singleCommandMode || isMediaOrCallActive()) {
                    exitBgActiveMode(silent = true)
                    return
                }
                val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 900L else 250L
                handler.postDelayed({ startBgMic() }, delay)
            }

            override fun onResults(results: Bundle?) {
                bgListening = false
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                var enteredMedia = false
                if (spoken.isNotEmpty()) {
                    enteredMedia = handleBgCommand(spoken)
                }
                if (!alive || !bgActiveMode || paused) return

                if (singleCommandMode || enteredMedia || isMediaOrCallActive()) {
                    exitBgActiveMode(silent = true)
                } else {
                    handler.postDelayed({ startBgMic() }, 250L)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 18000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 18000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 18000L)
        }
        bgListening = true
        r.startListening(intent)
    }

    private fun extractOrdinal(low: String): Int {
        return when {
            low.contains("1st") || low.contains("first") || low.contains("প্রথম") || low.contains("১ম") || low.contains("১ নাম্বার") -> 1
            low.contains("2nd") || low.contains("second") || low.contains("দ্বিতীয়") || low.contains("দ্বিতীয়") || low.contains("২য়") || low.contains("২ নাম্বার") -> 2
            low.contains("3rd") || low.contains("third") || low.contains("তৃতীয়") || low.contains("তৃতীয়") || low.contains("৩য়") || low.contains("৩ নাম্বার") -> 3
            low.contains("4th") || low.contains("fourth") || low.contains("চতুর্থ") || low.contains("৪র্থ") || low.contains("৪ নাম্বার") -> 4
            low.contains("5th") || low.contains("fifth") || low.contains("পঞ্চম") || low.contains("৫ম") || low.contains("৫ নাম্বার") -> 5
            else -> 0
        }
    }

    private fun extractSongName(raw: String): String {
        var s = raw
        val strip = listOf(
            "ইউটিউবে", "ইউটিউব", "youtube e", "youtube", "ভ্যান্সড", "vanced", "প্লেইট", "playit",
            "গানটা", "গানটি", "গান", "ভিডিওটা", "ভিডিও", "প্লে করো", "প্লে কর", "প্লে", "চালাও", "play koro", "play"
        )
        for (w in strip) {
            s = s.replace(Regex("(?i)$w"), " ")
        }
        s = s.replace(Regex("\\s+"), " ").trim()
        // কমন ভয়েস-টু-টেক্সট কারেকশন
        val low = s.lowercase(Locale.ROOT)
        return when {
            low == "চলো" || low == "cholo" -> "Choo Lo"
            low.contains("আগে তুমি কভি") || low.contains("আগে তুম কভি") || low.contains("agoge tum") -> "Aaoge Tum Kabhi"
            else -> s
        }
    }

    private fun handleBgCommand(raw: String): Boolean {
        val low = raw.lowercase(Locale.ROOT)
        updateNotification("Shunechi: $raw")
        logToChat("user", raw)

        // ১) ঘুম / বন্ধ / থামো
        val stopWords = listOf("ঘুমাও", "বন্ধ হও", "বন্ধ করো", "থামো", "চুপ করো", "ghumao", "gumaow", "bondho", "thamo", "stop")
        if (stopWords.any { low.contains(it) }) {
            logToChat("note", "Background mic stopped")
            exitBgActiveMode(silent = false)
            return false
        }

        // ২) ডিরেক্ট গান বা ভিডিও প্লে (আগে ইউটিউব শুধু ওপেন হয়ে আটকে যেত—এখন সরাসরি প্লে হবে!)
        val wantsPlay = low.contains("প্লে") || low.contains("play") || low.contains("চালাও")
        if (wantsPlay && (low.contains("গান") || low.contains("song") || low.contains("ইউটিউব") || low.contains("youtube") || low.contains("ভ্যান্সড") || low.contains("vanced") || low.contains("playit"))) {
            val song = extractSongName(raw)
            if (song.isNotEmpty()) {
                val appList = when {
                    low.contains("vanced") || low.contains("ভ্যান্সড") -> listOf("vanced")
                    low.contains("playit") || low.contains("প্লেইট") -> listOf("playit")
                    else -> listOf("youtube")
                }
                val note = AppHelper.playSong(this, appList, song)
                logToChat("note", note.ifEmpty { "Play: $song" })
                return true
            }
        }

        // ৩) N-তম ভিডিও / মেসেজ / আইটেম ক্লিক (যেমন: "২য় ভিডিওটা প্লে করো", "২য় মেসেজটা খোলো")
        val ord = extractOrdinal(low)
        if (ord > 0 && (low.contains("ভিডিও") || low.contains("video") || low.contains("মেসেজ") || low.contains("message") || low.contains("টা") || low.contains("খোলো") || low.contains("প্লে") || low.contains("play"))) {
            ScreenActionHelper.arm("click_nth", "", ord)
            logToChat("note", "Clicked item #$ord")
            return low.contains("ভিডিও") || low.contains("video") || low.contains("প্লে") || low.contains("play")
        }

        // ৪) ধাপে ধাপে সার্চ: "সার্চ-এ লেখো ..." / "সার্চ-এ যাও" / "সার্চ করো"
        if (low.contains("সার্চ-এ লেখো") || low.contains("সার্চে লেখো") || low.contains("search e lekho") || low.contains("লেখো")) {
            val toType = raw.replace(Regex("(?i)(সার্চ-এ লেখো|সার্চে লেখো|search e lekho|লেখো|lekho)"), "").trim()
            if (toType.isNotEmpty()) {
                ScreenActionHelper.arm("type_text", toType)
                logToChat("note", "Typed: $toType")
                return false
            }
        }
        if (low.contains("সার্চ-এ যাও") || low.contains("সার্চে যাও") || low.contains("search e jaw") || low.contains("search e jao")) {
            ScreenActionHelper.arm("open_search")
            logToChat("note", "Opened Search")
            return false
        }
        if (low == "সার্চ করো" || low == "সার্চ কর" || low == "search koro" || low == "search") {
            ScreenActionHelper.arm("submit_search")
            logToChat("note", "Submitted Search")
            return false
        }

        // ৫) কপি / পেস্ট
        if (low.contains("কপি") || low.contains("copy")) {
            ScreenActionHelper.arm("copy_screen")
            logToChat("note", "Screen text copied")
            return false
        }
        if (low.contains("পেস্ট") || low.contains("paste")) {
            ScreenActionHelper.arm("paste_text")
            logToChat("note", "Pasted from clipboard")
            return false
        }

        // ৬) অ্যাপ খোলা
        if (low.contains("ফেসবুক") || low.contains("facebook")) {
            AppHelper.openApp(this, listOf("facebook"))
            logToChat("note", "Opened Facebook")
            if (low.contains("রিল") || low.contains("reel")) {
                handler.postDelayed({ ScreenActionHelper.arm("open_reels") }, 1500L)
                return true
            }
            return false
        }
        if (low.contains("ইনস্টাগ্রাম") || low.contains("instagram") || low.contains("insta")) {
            AppHelper.openApp(this, listOf("instagram"))
            logToChat("note", "Opened Instagram")
            if (low.contains("রিল") || low.contains("reel")) {
                handler.postDelayed({ ScreenActionHelper.arm("open_reels") }, 1500L)
                return true
            }
            return false
        }
        if (low.contains("ইউটিউব") || low.contains("youtube")) {
            AppHelper.openApp(this, listOf("youtube"))
            logToChat("note", "Opened YouTube")
            return false
        }
        if (low.contains("হোয়াটসঅ্যাপ") || low.contains("হোয়াটসঅ্যাপ") || low.contains("whatsapp")) {
            AppHelper.openApp(this, listOf("whatsapp"))
            logToChat("note", "Opened WhatsApp")
            return false
        }
        if (low.contains("মেসেঞ্জার") || low.contains("messenger")) {
            AppHelper.openApp(this, listOf("messenger"))
            logToChat("note", "Opened Messenger")
            return false
        }

        // ৭) রিল, স্ক্রল, লাইক, কমেন্ট, ব্যাক, হোম
        if (low.contains("পরের রিল") || low.contains("নেক্সট রিল") || low.contains("porer reel") || low.contains("next reel") ||
            low.contains("নিচে স্ক্রল") || low.contains("niche scroll") || low.contains("scroll down")
        ) {
            ScreenActionHelper.arm("next_reel")
            logToChat("note", "Next Reel / Scroll Down")
            return true
        }
        if (low.contains("আগের রিল") || low.contains("উপরে স্ক্রল") || low.contains("ager reel") || low.contains("scroll up")) {
            ScreenActionHelper.arm("prev_reel")
            logToChat("note", "Previous Reel / Scroll Up")
            return true
        }
        if (low.contains("রিল") || low.contains("reel")) {
            ScreenActionHelper.arm("open_reels")
            logToChat("note", "Opened Reels")
            return true
        }
        if (low.contains("লাইক") || low.contains("like")) {
            ScreenActionHelper.arm("like")
            logToChat("note", "Liked")
            return isMediaOrCallActive()
        }
        if (low.contains("কমেন্ট") || low.contains("comment")) {
            val txt = raw.replace(Regex("(?i)(কমেন্ট করো|কমেন্ট|comment koro|comment)"), "").trim().ifEmpty { "অসাধারণ!" }
            ScreenActionHelper.arm("comment", txt)
            logToChat("note", "Comment: $txt")
            return isMediaOrCallActive()
        }
        if (low.contains("ব্যাক") || low.contains("পিছনে") || low.contains("back")) {
            ScreenActionHelper.arm("back")
            return false
        }
        if (low.contains("হোম") || low.contains("home")) {
            ScreenActionHelper.arm("home")
            return false
        }

        // ৮) কল কন্ট্রোল (চ্যাটের ভেতর থেকে কল করা বা ইনকামিং কল ধরা/কাটা)
        if (low.contains("কল কাট") || low.contains("কল কেটে") || low.contains("রিজেক্ট") || low.contains("reject")) {
            CallControlHelper.arm("reject")
            logToChat("note", "Call Rejected")
            return false
        }
        if (low.contains("কল ধর") || low.contains("রিসিভ") || low.contains("answer")) {
            CallControlHelper.arm("answer")
            logToChat("note", "Call Answered")
            return true
        }
        if (low.contains("কল করো") || low.contains("কল দাও") || low.contains("call koro") || low.contains("call dao")) {
            ScreenActionHelper.arm("click_call")
            logToChat("note", "Calling on current screen")
            return true
        }

        // ৯) স্ক্রিনে কী লেখা আছে পড়া
        if (low.contains("স্ক্রিন") || low.contains("সামনে কি") || low.contains("সামনে কী") || low.contains("screen")) {
            val s = ScreenReaderHelper.getScreenSummary()
            val reply = if (s.isNotEmpty()) s.take(220) else "স্ক্রিনে কোনো লেখা পাইনি।"
            logToChat("ai", reply)
            speakBg(reply)
            return false
        }

        return false
    }

    fun pauseListening() {
        handler.removeCallbacks(resumeTask)
        paused = true
        stopVoskOnly()
        stopBgMic()
        releaseListenLock()
    }

    fun resumeListening() {
        if (!alive) return
        handler.removeCallbacks(resumeTask)
        handler.postDelayed({
            paused = false
            if (bgActiveMode && !isMediaOrCallActive()) startBgMic() else {
                bgActiveMode = false
                startListening()
            }
        }, 900L)
    }

    override fun onDestroy() {
        alive = false
        bgActiveMode = false
        instance = null
        handler.removeCallbacksAndMessages(null)
        pauseListening()
        try { bgTts?.shutdown() } catch (_: Exception) {}
        try { recognizer?.close() } catch (_: Exception) {}
        try { spkModel?.close() } catch (_: Exception) {}
        try { model?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}

class WakeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val on = context.getSharedPreferences("myai", Context.MODE_PRIVATE)
            .getBoolean("wake_on", false)
        if (!on) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        context.startForegroundService(Intent(context, WakeService::class.java))
    }
}

object WakeWatchdog {
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val i = Intent(ctx, WakeWatchdogReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 99, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 180_000L,
            180_000L,
            pi
        )
    }

    fun scheduleSoon(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val i = Intent(ctx, WakeWatchdogReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 98, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.set(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 3000L,
            pi
        )
    }
}

class WakeWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val on = context.getSharedPreferences("myai", Context.MODE_PRIVATE)
            .getBoolean("wake_on", false)
        if (!on || WakeService.instance != null) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        context.startForegroundService(Intent(context, WakeService::class.java))
    }
}