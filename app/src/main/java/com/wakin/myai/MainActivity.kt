package com.wakin.myai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private val MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.1-flash-lite"
    )

    private val THINK_MODELS = listOf(
        "gemini-2.5-flash",
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite"
    )

    private val SYSTEM = "তুমি নাবো, ওয়াকিনের ব্যক্তিগত এআই সহকারী। তোমার নাম নাবো। " +
        "সাধারণ কথায় উত্তর খুব ছোট (১-২ লাইন), মিষ্টি আর সহজ রাখো। তবে ইউজার যদি কোনো ইমেইল, গল্প, চিঠি, অনুবাদ, রিপোর্ট বা প্রোগ্রামিং কোড লিখতে বলে, তাহলে সম্পূর্ণ ও সুন্দরভাবে লিখে দাও। " +
        "সাধারণ কথার উত্তর জোরে পড়া হবে, তাই সেখানে স্টার (*) বা ইমোজি ব্যবহার করবে না। " +
        "ইউজার বাংলায় কথা বললে খাঁটি বাংলা অক্ষরে উত্তর দাও (বাংলিশে নয়), আর ইংরেজিতে কথা বললে বা ইংরেজি চাইলে সুন্দর ইংরেজিতে উত্তর দাও।"

    private class Reply(val text: String, val note: String, val silent: Boolean = false)

    private fun systemText(): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        val langRule = if (langTag == "bn-BD") {
            " User Bangla-y kotha bolle khanti Bangla okkhore (বাংলা) uttor dao, ar English-e kotha bolle ba English chaile shundor English-e uttor dao."
        } else {
            " Reply in natural English (or Bangla if the user speaks Bangla)."
        }
        val mem = MemoryStore.allText(this)
        val memRule = if (mem.isNotEmpty()) " User-er mone rakha tothyo: $mem." else ""
        val activeProj = ProjectStore.activeName(this)
        val projInst = ProjectStore.activeInstruction(this)
        val projRule = if (projInst.isNotEmpty()) " Active Project Mode ($activeProj): $projInst." else ""
        val projKnowledge = ProjectKnowledgeStore.get(this, activeProj)
        val knowledgeRule = if (projKnowledge.isNotEmpty()) " Project Reference Knowledge ($activeProj): $projKnowledge." else ""
        val styleInst = StyleStore.activeInstruction(this)
        val styleRule = if (styleInst.isNotEmpty()) " Writing Style: $styleInst." else ""
        val thinkRule = if (thinkMode) {
            " THINKING MODE IS ON: Think carefully step-by-step for math, logic, analysis, or coding before giving a thorough, accurate answer."
        } else ""

        return SYSTEM + langRule + memRule + projRule + knowledgeRule + styleRule + thinkRule +
            " Ekhon shomoy: $now (24-hour). " +
            "User alarm set korte, dekhte, bondho korte ba mushe dite chaile function call koro, " +
            "nijer theke bole dio na je kaj hoye geche. Shomoy shob shomoy 24-hour e dao " +
            "(jemon ratri 9 tay = 21, bikel 4 tay = 16, shokal 7 tay = 7). " +
            "Alarm ba WhatsApp-er kotha user nijer na tulle tumi nijer theke tulbe na, kono offer-o dibe na. " +
            "Kauke WhatsApp-e shomoy moto message pathate bolle schedule_whatsapp function bebohar koro: " +
            "message-er lekha tumi nijei likho (user-er bhashay, chhoto, shundor, emoji dewa jay). " +
            "Contact-er naam Bangla-e bolle name_alt-e English banan, English-e bolle Bangla banan dao. " +
            "User 'X minute por' ba 'ekhon theke' bolle schedule_whatsapp-e shudhu in_minutes dao " +
            "(hour/minute dio na). 'ratri 9 tay'-er moto spasto shomoy bolle hour ar minute dao. " +
            "User kono app khulte bolle open_app, kono app-e kichu search korte bolle search_in_app, " +
            "kono gaan ba video play korte bolle play_song, kono jaygay kichu likhte bolle type_text, " +
            "kauke call dite bolle make_call, torch jwalate/bondho korte bolle toggle_torch, " +
            "volume barate/komate bolle set_volume, kichu mone rakhte bolle save_memory, " +
            "abohawa jante chaile get_weather, ar ki message ba notification ashche porhte bolle read_notifications call koro. " +
            "Notun live khobor, cricket score, bajar dor ba internet-er live tothyo jante chaile web_search call koro. " +
            "Kono bishoye gobhir research / report banate bolle deep_research call koro. " +
            "Nirdishto shomoye kono task/reminder set korte bolle schedule_task call koro. " +
            "Interactive website, mini app, calculator, chart ba HTML diagram banate bolle create_artifact call koro (complete single-file HTML/CSS/JS dao). " +
            "Notun chhobi / logo / art banate bolle generate_image call koro (English-e detailed prompt dao). " +
            "PDF ba TXT file baniye save korte bolle create_file call koro (puro lekha content-e dao). " +
            "Google Calendar-e event add korte add_calendar_event, Gmail-e email likhte compose_email, " +
            "Google Drive-e file khujte open_drive, ar Google Maps-e rasta ba jayga dekhte maps_navigate call koro. " +
            "play_song call korar shomoy user jei gaan-er kotha boleche (jemon 'panchi banu urti firu', 'Choo Lo', 'Moho', 'Aadat'), " +
            "OBOSHOI exact oi gaan-er naam-tai song parameter-e dibe — ager kono gaan nijer theke boshiye dibe na! " +
            "Voice-to-text-e shudhu chhoto banan vul thakle shudhrabe: 'মোহ' / 'মোহো' / 'moh' / 'more' -> 'Moho', " +
            "'প্লেট' / 'plate' -> 'PLAYit', 'চলো' -> 'Choo Lo', 'কে ছাড়িয়া' -> 'Kesariya'."
    }

    private lateinit var chatView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var micBtn: Button
    private lateinit var langBtn: Button
    private val history = JSONArray()

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var listening = false
    private var speakReply = false
    private var langTag = "bn-BD"
    private var thinkMode = false

    private val TTS_MODEL = "gemini-3.1-flash-tts-preview"
    private val VOICES = listOf("Aoede", "Kore", "Leda", "Zephyr", "Sulafat", "Fast")
    private var voiceName = "Aoede"
    private var track: AudioTrack? = null
    private var mp: MediaPlayer? = null
    private var speakId = 0
    @Volatile private var busy = false
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var wakeMode = false
    @Volatile private var continuousMode = false
    @Volatile private var inForeground = false
    private var pcmDoneTask: Runnable? = null

    private lateinit var wakeBtn: Button
    private lateinit var screenPinBtn: Button
    private lateinit var appPinBtn: Button
    private lateinit var myVoiceBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var voiceBtn: Button
    private lateinit var thinkBtn: Button
    private lateinit var projBtn: Button
    private lateinit var styleBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        voiceName = getSharedPreferences("myai", MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        if (voiceName !in VOICES) voiceName = "Aoede"
        buildUi()
        tts = TextToSpeech(this) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        runOnUiThread { onSpeakFinished() }
                    }

                    override fun onError(utteranceId: String?) {
                        runOnUiThread { onSpeakFinished() }
                    }
                })
            }
        }
        if (getKey().isEmpty()) askKey()
        handleWakeIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
        wakeBtn.text = wakeLabel()
        screenPinBtn.text = screenPinLabel()
        appPinBtn.text = appPinLabel()
        myVoiceBtn.text = myVoiceLabel()
        lockBtn.text = lockLabel()
        thinkBtn.text = thinkLabel()
        projBtn.text = projLabel()
        styleBtn.text = styleLabel()
        WakeService.instance?.pauseListening()
    }

    override fun onStop() {
        super.onStop()
        inForeground = false
        stopListeningOnly()
        WakeService.instance?.resumeListening()
    }

    private fun onSpeakFinished() {
        if (continuousMode && inForeground && !busy) {
            handler.postDelayed({
                if (continuousMode && inForeground && !busy && !listening) {
                    startListening()
                }
            }, 400)
        } else if (wakeMode && !continuousMode) {
            handler.postDelayed({ finishWake() }, 600)
        }
    }

    private fun stopListeningOnly() {
        handler.removeCallbacksAndMessages(null)
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (e: Exception) {
        }
        recognizer = null
        listening = false
        micBtn.text = "Mic"
    }

    private fun stopContinuous() {
        continuousMode = false
        stopListeningOnly()
        stopSpeaking()
        if (wakeMode) finishWake()
    }

    private fun screenPinLabel() = if (PinStore.hasScreen(this)) "ScrPIN: SET" else "ScrPIN: NO"

    private fun appPinLabel() = if (PinStore.hasApp(this)) "AppPIN: SET" else "AppPIN: NO"

    private fun myVoiceLabel() = if (SpeakerStore.isEnabled(this)) "MyVoice: ON" else "MyVoice: OFF"

    private fun lockLabel() = if (UninstallLock.isLocked(this)) "Lock: ON" else "Lock: OFF"

    private fun thinkLabel() = if (thinkMode) "Think: ON" else "Think: OFF"

    private fun projLabel() = "Proj: ${ProjectStore.activeName(this)}"

    private fun styleLabel() = "Style: ${StyleStore.activeName(this)}"

    private fun onStyleSelect() {
        val names = StyleStore.PRESETS.keys.toMutableList()
        names.add("Custom Style...")
        AlertDialog.Builder(this)
            .setTitle("Writing Style")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == names.size - 1) {
                    val box = EditText(this).apply {
                        hint = "Lekhar style likho (jemon: Bullet point-e shohoj Bangla-y likhbe)"
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Custom Writing Style")
                        .setView(box)
                        .setPositiveButton("Save") { _, _ ->
                            val s = box.text.toString().trim()
                            if (s.isNotEmpty()) {
                                StyleStore.setCustom(this, s)
                                styleBtn.text = styleLabel()
                                append("(Custom Style set kora hoyeche)\n\n")
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    val chosen = names[which]
                    StyleStore.setActive(this, chosen)
                    styleBtn.text = styleLabel()
                    append("(Style change hoyeche: $chosen)\n\n")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onOpenArtifact() {
        if (ArtifactHelper.lastHtml.isBlank()) {
            append("(Ekhono kono Artifact toiri hoyni. Bolo: 'Amar jonno ekta calculator HTML banao')\n\n")
            return
        }
        ArtifactHelper.showPreview(this, ArtifactHelper.lastTitle, ArtifactHelper.lastHtml) { msg ->
            append("(Artifact: $msg)\n\n")
        }
    }

    private fun onProjectSelect() {
        val projects = ProjectStore.allProjects(this)
        val names = projects.keys.toMutableList()
        names.add("+ Active Project-e Knowledge/Note Add")
        names.add("+ Notun Project Banao")
        AlertDialog.Builder(this)
            .setTitle("Projects & Knowledge")
            .setItems(names.toTypedArray()) { _, which ->
                when (which) {
                    names.size - 1 -> askNewProject()
                    names.size - 2 -> askProjectKnowledge()
                    else -> {
                        val chosen = names[which]
                        ProjectStore.setActive(this, chosen)
                        projBtn.text = projLabel()
                        append("(Project mode change hoyeche: $chosen)\n\n")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askProjectKnowledge() {
        val active = ProjectStore.activeName(this)
        val box = EditText(this).apply {
            setText(ProjectKnowledgeStore.get(this@MainActivity, active))
            hint = "Ei project-er jonno jekono reference note ba tothyo likhe rakho..."
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
        }
        AlertDialog.Builder(this)
            .setTitle("Knowledge ($active)")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                ProjectKnowledgeStore.save(this, active, box.text.toString())
                append("($active project-er knowledge save hoyeche)\n\n")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askNewProject() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val nameBox = EditText(this).apply { hint = "Project-er naam (jemon: Tender, Exam)" }
        val instBox = EditText(this).apply { hint = "Nabo ei project-e kivabe kaj korbe likho..." }
        layout.addView(nameBox)
        layout.addView(instBox)

        AlertDialog.Builder(this)
            .setTitle("Notun Project")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val n = nameBox.text.toString().trim()
                val inst = instBox.text.toString().trim()
                if (n.isNotEmpty() && inst.isNotEmpty()) {
                    ProjectStore.addCustom(this, n, inst)
                    projBtn.text = projLabel()
                    append("(Notun project '$n' save ar active kora hoyeche)\n\n")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onOpenCanvas() {
        val editor = EditText(this).apply {
            setText(CanvasHelper.lastContent)
            hint = "Ekhane boro lekha, report ba code edit koro..."
            minLines = 10
            gravity = Gravity.TOP or Gravity.START
        }
        AlertDialog.Builder(this)
            .setTitle("Canvas: ${CanvasHelper.lastTitle}")
            .setView(editor)
            .setPositiveButton("Save PDF") { _, _ ->
                val txt = editor.text.toString().trim()
                if (txt.isNotEmpty()) {
                    CanvasHelper.update(CanvasHelper.lastTitle, txt)
                    val path = FileGenHelper.createFile(this, CanvasHelper.lastTitle, txt, "pdf")
                    append("(Canvas PDF save hoyeche: $path)\n\n")
                }
            }
            .setNeutralButton("Copy") { _, _ ->
                val txt = editor.text.toString().trim()
                if (txt.isNotEmpty()) {
                    CanvasHelper.update(CanvasHelper.lastTitle, txt)
                    AppHelper.copyToClipboard(this, txt)
                    append("(Canvas lekha copy kora hoyeche)\n\n")
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun onUninstallLock() {
        val box = EditText(this).apply {
            hint = "Password dao"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        if (UninstallLock.isLocked(this)) {
            AlertDialog.Builder(this)
                .setTitle("Uninstall Lock: ON")
                .setMessage("OFF korte tomar password dao:")
                .setView(box)
                .setPositiveButton("OFF koro") { _, _ ->
                    if (UninstallLock.checkPass(this, box.text.toString().trim())) {
                        UninstallLock.setLocked(this, false)
                        lockBtn.text = lockLabel()
                        append("(Uninstall Lock OFF kora hoyeche)\n\n")
                    } else {
                        append("(Password vul hoyeche!)\n\n")
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Uninstall Lock")
                .setMessage("Notun password set koro (Accessibility ON thakle password chara app delete kora jabe na):")
                .setView(box)
                .setPositiveButton("ON koro") { _, _ ->
                    val p = box.text.toString().trim()
                    if (p.length >= 4) {
                        UninstallLock.setPass(this, p)
                        lockBtn.text = lockLabel()
                        append("(Uninstall Lock ON hoyeche! Password mone rekho)\n\n")
                    } else {
                        append("(Password kompokkhe 4 okkhorer hote hobe)\n\n")
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun onCamera() {
        stopSpeaking()
        try {
            val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            startActivityForResult(i, 101)
        } catch (e: Exception) {
            append("(Camera khola jayni: ${e.message})\n\n")
        }
    }

    private fun onPickFile() {
        stopSpeaking()
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf", "text/*"))
            }
            startActivityForResult(i, 102)
        } catch (e: Exception) {
            append("(File picker khola jayni: ${e.message})\n\n")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 101 && resultCode == RESULT_OK) {
            @Suppress("DEPRECATION")
            val bmp = data?.extras?.get("data") as? Bitmap ?: return
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            sendInlineMedia(b64, "image/jpeg", "[Chhobi]")
        } else if (requestCode == 102 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            handlePickedFile(uri)
        }
    }

    private fun handlePickedFile(uri: Uri) {
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        thread {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw Exception("File pora jayni")
                if (bytes.size > 12 * 1024 * 1024) {
                    throw Exception("File 12MB er beshi boro")
                }
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val tag = when {
                    mime.startsWith("image/") -> "[Gallery Chhobi]"
                    mime == "application/pdf" -> "[PDF File]"
                    else -> "[Document]"
                }
                runOnUiThread { sendInlineMedia(b64, mime, tag) }
            } catch (e: Exception) {
                runOnUiThread { append("(File error: ${e.message})\n\n") }
            }
        }
    }

    private fun sendInlineMedia(b64: String, mime: String, tag: String) {
        val key = getKey()
        if (key.isEmpty()) {
            askKey()
            return
        }
        val prompt = input.text.toString().trim().ifEmpty {
            if (mime == "application/pdf" || mime.startsWith("text/")) {
                "এই ফাইলটার মূল বিষয় সহজ বাংলায় সংক্ষেপে বুঝিয়ে বলো।"
            } else {
                "এই ছবিতে কী আছে তা সহজ বাংলায় ১-২ লাইনে বলো।"
            }
        }
        input.setText("")
        append("Tumi: $tag $prompt\n\n")
        speakReply = true

        thread {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${MODELS[0]}:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.connectTimeout = 20000
                conn.readTimeout = 50000
                conn.doOutput = true

                val parts = JSONArray()
                    .put(JSONObject().put("text", prompt))
                    .put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject().put("mime_type", mime).put("data", b64)
                        )
                    )
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                conn.outputStream.use { it.write(body.toString().toByteArray()) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (code !in 200..299) throw Exception("HTTP $code")
                val reply = parseReply(resp)
                CanvasHelper.update("File_Analysis", reply.text)
                runOnUiThread {
                    append("AI: ${reply.text}\n\n")
                    speak(reply.text)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    stopSpeaking()
                    append("Network/Error: ${e.message}\n\n")
                }
            }
        }
    }

    private fun showGeneratedImage(bmp: Bitmap, savedPath: String) {
        val iv = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Chhobi Toiri Hoyeche")
            .setMessage("Save hoyeche: $savedPath")
            .setView(iv)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun onMyVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4)
            return
        }
        if (SpeakerStore.has(this)) {
            val isOn = SpeakerStore.isEnabled(this)
            val msg = if (isOn) {
                "Tomar voice save kora ache ar ekhon ON ache (shudhu tomar voice-ei Nabo jagbe)."
            } else {
                "Tomar voice save kora ache, kintu ekhon OFF ache (je keu Nabo bollei jagbe)."
            }
            AlertDialog.Builder(this)
                .setTitle("My Voice")
                .setMessage(msg)
                .setPositiveButton(if (isOn) "OFF koro" else "ON koro") { _, _ ->
                    SpeakerStore.setEnabled(this, !isOn)
                    myVoiceBtn.text = myVoiceLabel()
                    append(if (!isOn) "(MyVoice ON kora hoyeche)\n\n" else "(MyVoice OFF kora hoyeche)\n\n")
                }
                .setNeutralButton("Abar Record") { _, _ -> startVoiceEnroll() }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("My Voice")
                .setMessage(
                    "Record chaple 4 second shomoy pabe. Tokhon normal golar awaje bolbe: " +
                        "'Nabo, amar kotha shuno'."
                )
                .setPositiveButton("Record") { _, _ -> startVoiceEnroll() }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun startVoiceEnroll() {
        stopSpeaking()
        myVoiceBtn.isEnabled = false
        append("(Voice record shuru hocche...)\n")
        VoiceEnroller.enroll(
            this,
            onStatus = { msg -> runOnUiThread { append("($msg)\n") } },
            onDone = { _, msg ->
                runOnUiThread {
                    myVoiceBtn.isEnabled = true
                    myVoiceBtn.text = myVoiceLabel()
                    append("($msg)\n\n")
                }
            }
        )
    }

    private fun askScreenPin() {
        val box = EditText(this).apply {
            hint = "Phone-er Screen Lock PIN (shudhu number)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("Screen Lock PIN")
            .setMessage("Phone lock thaka obosthay schedule kora WhatsApp wish pathate ei PIN lagbe.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val p = box.text.toString().trim()
                if (p.length in 4..16 && p.all { it.isDigit() }) {
                    try {
                        PinStore.saveScreen(this, p)
                    } catch (e: Exception) {
                        append("(Screen PIN save hoyni: ${e.message})\n\n")
                    }
                    screenPinBtn.text = screenPinLabel()
                } else {
                    append("(PIN shudhu 4 theke 16 ta number hote hobe)\n\n")
                }
            }
            .setNeutralButton("Mushe dao") { _, _ ->
                PinStore.clearScreen(this)
                screenPinBtn.text = screenPinLabel()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askAppPin() {
        val box = EditText(this).apply {
            hint = "App Lock-er PIN (shudhu number)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("App Lock PIN")
            .setMessage("Nabo diye kono locked app kholte bolle ei PIN diye auto unlock hobe.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val p = box.text.toString().trim()
                if (p.length in 4..16 && p.all { it.isDigit() }) {
                    try {
                        PinStore.saveApp(this, p)
                    } catch (e: Exception) {
                        append("(App PIN save hoyni: ${e.message})\n\n")
                    }
                    appPinBtn.text = appPinLabel()
                } else {
                    append("(PIN shudhu 4 theke 16 ta number hote hobe)\n\n")
                }
            }
            .setNeutralButton("Mushe dao") { _, _ ->
                PinStore.clearApp(this)
                appPinBtn.text = appPinLabel()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun wakeLabel() = if (WakeService.instance != null) "Nabo: ON" else "Nabo: OFF"

    private fun toggleWake() {
        val prefs = getSharedPreferences("myai", MODE_PRIVATE)
        if (WakeService.instance != null) {
            stopService(Intent(this, WakeService::class.java))
            prefs.edit().putBoolean("wake_on", false).apply()
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
                return
            }
            startForegroundService(Intent(this, WakeService::class.java))
            prefs.edit().putBoolean("wake_on", true).apply()
        }
        handler.postDelayed({ wakeBtn.text = wakeLabel() }, 700)
    }

    private fun handleWakeIntent(i: Intent?) {
        if (i == null || !i.getBooleanExtra("wake", false)) return
        i.removeExtra("wake")
        wakeMode = true
        continuousMode = true
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            try {
                ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_ACK, 150)
            } catch (e: Exception) {
            }
        }, 200)
        handler.postDelayed({
            speakReply = true
            stopSpeaking()
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startListening()
            } else {
                finishWake()
            }
        }, 700)
    }

    private fun finishWake() {
        if (!wakeMode) return
        wakeMode = false
        continuousMode = false
        stopListeningOnly()
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        moveTaskToBack(true)
    }

    override fun onDestroy() {
        continuousMode = false
        stopListeningOnly()
        stopSpeaking()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun langName() = if (langTag == "bn-BD") "Bangla" else "English"

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(24), dp(12), dp(12))
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "MyAI"
            textSize = 22f
        }
        top.addView(title, LinearLayout.LayoutParams(0, wrap, 1f))
        langBtn = Button(this).apply {
            text = langName()
            setOnClickListener {
                langTag = if (langTag == "bn-BD") "en-US" else "bn-BD"
                text = langName()
            }
        }
        top.addView(langBtn)
        voiceBtn = Button(this).apply {
            text = voiceName
            setOnClickListener { nextVoice() }
        }
        top.addView(voiceBtn)
        val keyBtn = Button(this).apply {
            text = "Key"
            setOnClickListener { askKey() }
        }
        top.addView(keyBtn)
        root.addView(top)

        wakeBtn = Button(this).apply {
            text = wakeLabel()
            setOnClickListener { toggleWake() }
        }
        myVoiceBtn = Button(this).apply {
            text = myVoiceLabel()
            setOnClickListener { onMyVoice() }
        }
        lockBtn = Button(this).apply {
            text = lockLabel()
            setOnClickListener { onUninstallLock() }
        }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(wakeBtn)
        row2.addView(myVoiceBtn)
        row2.addView(lockBtn)
        root.addView(row2)

        screenPinBtn = Button(this).apply {
            text = screenPinLabel()
            setOnClickListener { askScreenPin() }
        }
        appPinBtn = Button(this).apply {
            text = appPinLabel()
            setOnClickListener { askAppPin() }
        }
        thinkBtn = Button(this).apply {
            text = thinkLabel()
            setOnClickListener {
                thinkMode = !thinkMode
                text = thinkLabel()
            }
        }
        projBtn = Button(this).apply {
            text = projLabel()
            setOnClickListener { onProjectSelect() }
        }
        styleBtn = Button(this).apply {
            text = styleLabel()
            setOnClickListener { onStyleSelect() }
        }
        val canvasBtn = Button(this).apply {
            text = "Canvas"
            setOnClickListener { onOpenCanvas() }
        }
        val artifactBtn = Button(this).apply {
            text = "Artifact"
            setOnClickListener { onOpenArtifact() }
        }
        val row3Inner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3Inner.addView(screenPinBtn)
        row3Inner.addView(appPinBtn)
        row3Inner.addView(thinkBtn)
        row3Inner.addView(projBtn)
        row3Inner.addView(styleBtn)
        row3Inner.addView(canvasBtn)
        row3Inner.addView(artifactBtn)
        val row3Scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row3Inner)
        }
        root.addView(row3Scroll)

        scroll = ScrollView(this)
        chatView = TextView(this).apply {
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, dp(8))
        }
        scroll.addView(chatView)
        root.addView(scroll, LinearLayout.LayoutParams(match, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        input = EditText(this).apply {
            hint = "Likho..."
            maxLines = 4
        }
        bottom.addView(input, LinearLayout.LayoutParams(0, wrap, 1f))
        val fileBtn = Button(this).apply {
            text = "File"
            setOnClickListener { onPickFile() }
        }
        bottom.addView(fileBtn)
        val camBtn = Button(this).apply {
            text = "Cam"
            setOnClickListener { onCamera() }
        }
        bottom.addView(camBtn)
        micBtn = Button(this).apply {
            text = "Mic"
            setOnClickListener { onMic() }
        }
        bottom.addView(micBtn)
        val sendBtn = Button(this).apply {
            text = "Go"
            setOnClickListener {
                speakReply = false
                sendMessage()
            }
        }
        bottom.addView(sendBtn)
        root.addView(bottom)

        setContentView(root)
    }

    private fun getKey(): String =
        getSharedPreferences("myai", MODE_PRIVATE).getString("key", "") ?: ""

    private fun askKey() {
        val box = EditText(this).apply {
            hint = "Gemini API key paste koro"
            setText(getKey())
        }
        AlertDialog.Builder(this)
            .setTitle("API Key")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                getSharedPreferences("myai", MODE_PRIVATE).edit()
                    .putString("key", box.text.toString().trim()).apply()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun append(s: String) {
        chatView.append(s)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun onMic() {
        if (continuousMode || listening) {
            stopContinuous()
            append("(Mic bondho kora hoyeche)\n\n")
            return
        }
        stopSpeaking()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        continuousMode = true
        startListening()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 5) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                append("(Call permission peyechi, ekhon abar bolo)\n\n")
            } else {
                append("(Call permission na dile direct call hobe na)\n\n")
            }
            return
        }
        if (requestCode == 4) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                onMyVoice()
            } else {
                append("(Mic permission na dile voice save kora jabe na)\n\n")
            }
            return
        }
        if (requestCode == 3) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                toggleWake()
            } else {
                append("(Mic permission na dile Nabo shunte parbe na)\n\n")
            }
            return
        }
        if (requestCode == 2) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                append("(Contacts permission peyechi, ekhon abar bolo)\n\n")
            } else {
                append("(Contacts permission na dile naam khuje pabo na)\n\n")
            }
            return
        }
        if (requestCode == 1 && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            continuousMode = true
            startListening()
        } else {
            append("(Mic permission na dile shunte parbo na)\n\n")
        }
    }

    private fun startListening() {
        if (!inForeground) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            append("(Ei phone-e voice recognition nai. Google app update kore dekho)\n\n")
            continuousMode = false
            return
        }
        try { recognizer?.destroy() } catch (e: Exception) {}
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                listening = true
                micBtn.text = "Stop"
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                listening = false
            }

            override fun onError(error: Int) {
                listening = false
                if (continuousMode && inForeground && !busy) {
                    val delay = when (error) {
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1500L
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 300L
                        else -> 800L
                    }
                    handler.postDelayed({
                        if (continuousMode && inForeground && !busy && !listening) {
                            startListening()
                        }
                    }, delay)
                } else {
                    micBtn.text = "Mic"
                }
            }

            override fun onResults(results: Bundle?) {
                listening = false
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!text.isNullOrBlank()) {
                    speakReply = true
                    input.setText(text)
                    sendMessage()
                } else if (continuousMode && inForeground && !busy) {
                    handler.postDelayed({
                        if (continuousMode && inForeground && !busy && !listening) {
                            startListening()
                        }
                    }, 350)
                } else {
                    micBtn.text = "Mic"
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 7000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 7000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 12000L)
        }
        listening = true
        micBtn.text = "Stop"
        r.startListening(intent)
    }

    private fun nextVoice() {
        val i = VOICES.indexOf(voiceName)
        voiceName = VOICES[(i + 1) % VOICES.size]
        voiceBtn.text = voiceName
        getSharedPreferences("myai", MODE_PRIVATE).edit().putString("voice", voiceName).apply()
        val sample = if (langTag == "bn-BD") {
            "আমি নাবো, তোমার ব্যক্তিগত এআই সহকারী। I can speak both Bangla and English."
        } else {
            "Hi, I am Nabo, your personal assistant. আমি বাংলা আর ইংরেজি দুইটাই বলতে পারি।"
        }
        speak(sample)
    }

    private fun stopSpeaking() {
        speakId++
        pcmDoneTask?.let { handler.removeCallbacks(it) }
        pcmDoneTask = null
        tts?.stop()
        track?.let {
            try { it.stop() } catch (e: Exception) {}
            it.release()
        }
        track = null
        mp?.let {
            try { it.stop() } catch (e: Exception) {}
            it.release()
        }
        mp = null
    }

    private fun speak(text: String) {
        stopSpeaking()
        val toRead = if (text.contains("```") || text.length > 450) {
            "উত্তরটা স্ক্রিনে লিখে দিয়েছি, দেখে নাও। ক্যানভাস থেকে এডিট বা পিডিএফ সেভ করতে পারবে।"
        } else {
            text
        }
        val myId = speakId
        val key = getKey()
        val useGemini = (voiceName != "Fast" && key.isNotEmpty())
        thread {
            if (useGemini) {
                val pcm = try { geminiSpeech(key, toRead) } catch (e: Exception) { null }
                if (pcm != null) {
                    runOnUiThread {
                        if (myId == speakId) playPcm(pcm)
                    }
                    return@thread
                }
            }

            val mp3 = try { googleOnlineTts(toRead) } catch (e: Exception) { null }
            runOnUiThread {
                if (myId != speakId) return@runOnUiThread
                if (mp3 != null) playMp3(mp3) else speakSystem(toRead)
            }
        }
    }

    private fun googleOnlineTts(text: String): File? {
        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        val tl = if (hasBangla) "bn" else "en"
        val clean = text.replace("\n", " ").trim().take(190)
        if (clean.isEmpty()) return null
        val q = URLEncoder.encode(clean, "UTF-8")
        val url = URL("[https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$tl&q=$q](https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$tl&q=$q)")
        val conn = url.openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        conn.connectTimeout = 8000
        conn.readTimeout = 12000
        if (conn.responseCode !in 200..299) return null
        val f = File(cacheDir, "tts.mp3")
        conn.inputStream.use { inp -> f.outputStream().use { out -> inp.copyTo(out) } }
        return if (f.length() > 100) f else null
    }

    private fun playMp3(file: File) {
        try {
            val player = MediaPlayer()
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { onSpeakFinished() }
            player.setOnErrorListener { _, _, _ ->
                onSpeakFinished()
                true
            }
            player.prepare()
            mp = player
            player.start()
        } catch (e: Exception) {
            onSpeakFinished()
        }
    }

    private fun geminiSpeech(key: String, text: String): ByteArray? {
        val url = URL("[https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent](https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent)")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("x-goog-api-key", key)
        conn.connectTimeout = 15000
        conn.readTimeout = 40000
        conn.doOutput = true

        val prompt = "Speak naturally like a real, warm, sweet young Bangladeshi woman. " +
            "Use natural human intonation, gentle emotion, and clear pronunciation for both Bangla and English words. " +
            "Do not sound robotic. Say only the following text: $text"
        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voiceName)
                            )
                        )
                    )
            )
        conn.outputStream.use { it.write(body.toString().toByteArray()) }

        val code = conn.responseCode
        if (code !in 200..299) return null
        val resp = conn.inputStream.bufferedReader().use { it.readText() }
        val data = JSONObject(resp)
            .optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")?.optJSONObject(0)
            ?.optJSONObject("inlineData")
            ?.optString("data")
        if (data.isNullOrEmpty()) return null
        return Base64.decode(data, Base64.DEFAULT)
    }

    private fun playPcm(pcm: ByteArray) {
        val rate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track = t
        t.write(pcm, 0, pcm.size)
        t.play()
        val task = Runnable { onSpeakFinished() }
        pcmDoneTask = task
        handler.postDelayed(task, pcm.size / 48L + 800L)
    }

    private fun speakSystem(text: String) {
        val t = tts ?: run {
            onSpeakFinished()
            return
        }
        if (!ttsReady || text.isEmpty()) {
            onSpeakFinished()
            return
        }
        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        val tag = if (hasBangla) "bn-BD" else "en-US"
        val res = t.setLanguage(Locale.forLanguageTag(tag))
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            append(
                "(Ei phone-e voice nai. Settings > text-to-speech e Google engine-e voice namao)\n\n"
            )
            onSpeakFinished()
            return
        }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "myai")
    }

    private fun message(role: String, text: String): JSONObject =
        JSONObject().put("role", role)
            .put("parts", JSONArray().put(JSONObject().put("text", text)))

    private fun removeFromHistory(msg: JSONObject) {
        for (i in history.length() - 1 downTo 0) {
            if (history.get(i) === msg) {
                history.remove(i)
                return
            }
        }
    }

    private fun sendMessage() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return

        val lower = text.lowercase(Locale.ROOT)
        val stopWords = listOf("বন্ধ করো", "চুপ করো", "ঘুমাও", "থামো", "bondho koro", "chup koro", "ghumao", "stop listening", "bye")
        if (continuousMode && stopWords.any { lower == it || lower.startsWith(it) }) {
            input.setText("")
            append("Tumi: $text\nAI: ঠিক আছে, আবার ডাকলে আসবো।\n\n")
            continuousMode = false
            speak("ঠিক আছে, আবার ডাকলে আসবো।")
            return
        }

        val findKeywords = listOf("কোথায়", "কোথায়", "কই", "kothai", "kothay", "koi", "where are you")
        if (findKeywords.any { lower.contains(it) }) {
            input.setText("")
            append("Tumi: $text\n\n")
            val replyText = "আমি এখানে আছি! আমি এখানে আছি!"
            append("AI: $replyText\n\n")
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                    0
                )
            } catch (e: Exception) {
            }
            speak(replyText)
            return
        }

        val key = getKey()
        if (key.isEmpty()) {
            askKey()
            return
        }
        if (busy) {
            append("(Ager uttor ashche, ektu opekkha koro)\n\n")
            return
        }
        busy = true
        val shouldSpeak = speakReply
        input.setText("")
        append("Tumi: $text\n\n")
        val userMsg = message("user", text)
        history.put(userMsg)

        thread {
            try {
                val reply = callGemini(key)
                history.put(message("model", reply.text))
                if (reply.text.length > 150) {
                    CanvasHelper.update("Nabo_Note", reply.text)
                }
                runOnUiThread {
                    if (reply.text.isNotEmpty()) append("AI: ${reply.text}\n")
                    if (reply.note.isNotEmpty()) append("(${reply.note})\n")
                    append("\n")
                    if (shouldSpeak && !reply.silent && reply.text.isNotEmpty()) {
                        speak(reply.text)
                    } else {
                        onSpeakFinished()
                    }
                }
            } catch (e: Exception) {
                removeFromHistory(userMsg)
                runOnUiThread {
                    stopSpeaking()
                    append("Network/Error: ${e.message}\n\n")
                    if (continuousMode && inForeground) {
                        handler.postDelayed({
                            if (continuousMode && inForeground && !busy && !listening) startListening()
                        }, 1500)
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    private fun callGemini(key: String): Reply {
        var lastError = "Kono model-e uttor pawa jayni"
        val list = if (thinkMode) THINK_MODELS else MODELS
        for (model in list) {
            for (attempt in 1..2) {
                val result = request(key, model)
                val code = result.first
                val resp = result.second
                if (code in 200..299) return parseReply(resp)

                lastError = "HTTP $code ($model): " + resp.take(150)
                if (code == -1) {
                    if (attempt == 1) {
                        Thread.sleep(1500)
                        continue
                    }
                    throw Exception("Internet-er shomossha, abar try koro (" + resp.take(80) + ")")
                }
                if (code == 404) break
                if (code !in listOf(429, 500, 503, 504)) throw Exception(lastError)
                if (attempt == 1) Thread.sleep(2000)
            }
        }
        throw Exception(lastError)
    }

    private fun request(key: String, model: String): Pair<Int, String> =
        try {
            requestRaw(key, model)
        } catch (e: java.io.IOException) {
            Pair(-1, e.message ?: "internet shomossha")
        }

    private fun requestRaw(key: String, model: String): Pair<Int, String> {
        val url = URL("[https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent](https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent)")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("x-goog-api-key", key)
        conn.connectTimeout = 20000
        conn.readTimeout = 45000
        conn.doOutput = true

        val body = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText())))
            )
            .put("tools", tools())
            .put("contents", history)
        conn.outputStream.use { it.write(body.toString().toByteArray()) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
        return Pair(code, resp)
    }

    private fun parseReply(resp: String): Reply {
        val empty = Reply("(AI kono uttor dey nai, abar try koro)", "")
        val candidates = JSONObject(resp).optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) return empty
        val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
        if (parts == null || parts.length() == 0) return empty

        val texts = ArrayList<String>()
        val notes = ArrayList<String>()
        var silent = false
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            val fc = p.optJSONObject("functionCall")
            if (fc != null) {
                val fnName = fc.optString("name")
                val r = runAction(fnName, fc.optJSONObject("args"))
                if (r.first.isNotEmpty()) texts.add(r.first)
                if (r.second.isNotEmpty()) notes.add(r.second)
                if (fnName in listOf(
                        "open_app", "search_in_app", "play_song",
                        "type_text", "make_call", "toggle_torch", "set_volume",
                        "add_calendar_event", "compose_email", "maps_navigate", "open_drive"
                    ) && r.second.isNotEmpty()
                ) {
                    silent = true
                }
            } else {
                val t = p.optString("text")
                if (t.isNotEmpty()) texts.add(t)
            }
        }
        val text = texts.joinToString(" ").trim()
        if (text.isEmpty() && notes.isEmpty()) return empty
        return Reply(text, notes.joinToString("\n"), silent)
    }

    private fun isNotifAccessOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return s.contains(packageName)
    }

    private fun runAction(name: String, args: JSONObject?): Pair<String, String> {
        val a = args ?: JSONObject()
        val reply = a.optString("reply", "ঠিক আছে।")
        val label = a.optString("label", "Alarm").ifBlank { "Alarm" }
        return when (name) {
            "set_alarm" -> {
                val h = a.optInt("hour", -1)
                val m = a.optInt("minute", 0)
                if (h !in 0..23 || m !in 0..59) {
                    Pair("সময় বুঝতে পারিনি, আবার বলো।", "")
                } else {
                    val t = Alarms.setAt(this, h, m, label)
                    Pair(reply, "Alarm: " + Alarms.format(t))
                }
            }
            "set_alarm_in" -> {
                val min = a.optInt("minutes", -1)
                if (min < 1) {
                    Pair("কত মিনিট পর, বুঝতে পারিনি।", "")
                } else {
                    val t = Alarms.setIn(this, min, label)
                    Pair(reply, "Alarm: " + Alarms.format(t))
                }
            }
            "schedule_task" -> {
                val task = a.optString("task", "Task").ifBlank { "Task" }
                val inMin = a.optInt("in_minutes", 0)
                val h = a.optInt("hour", -1)
                val m = a.optInt("minute", 0)
                val t = when {
                    inMin > 0 -> Alarms.setIn(this, inMin, "Task: $task")
                    h in 0..23 && m in 0..59 -> Alarms.setAt(this, h, m, "Task: $task")
                    else -> -1L
                }
                if (t > 0) Pair(reply, "Scheduled Task: $task (${Alarms.format(t)})")
                else Pair("কখন রিমাইন্ডার দিতে হবে বুঝতে পারিনি।", "")
            }
            "list_alarms" -> Pair(reply, Alarms.describe(this))
            "stop_alarm" -> {
                if (RingService.running) {
                    Alarms.stopRinging(this)
                    Pair(reply, "")
                } else {
                    val t = Alarms.cancelNext(this)
                    if (t != null) {
                        Pair(reply, "Porer alarm mushe geche: " + Alarms.format(t))
                    } else {
                        Pair("কোনো অ্যালার্ম বাজছে না, আর সেট করা অ্যালার্মও নেই।", "")
                    }
                }
            }
            "cancel_all_alarms" -> {
                val n = Alarms.cancelAll(this)
                Pair(reply, "$n ta alarm mushe geche")
            }
            "schedule_whatsapp" -> scheduleWish(a, reply)
            "list_wishes" -> Pair(reply, Wishes.describe(this))
            "cancel_wishes" -> {
                val n = Wishes.cancelAll(this)
                Pair(reply, "$n ta wish mushe geche")
            }
            "open_app" -> {
                val appName = a.optString("app_name", "")
                val alt = a.optString("app_name_alt", "")
                val opened = AppHelper.openApp(this, listOf(appName, alt))
                if (opened != null) {
                    wakeMode = false
                    continuousMode = false
                    Pair("", "Opened: ${opened.label}")
                } else {
                    Pair("ফোনে $appName অ্যাপটা খুঁজে পাইনি।", "")
                }
            }
            "search_in_app" -> {
                val appName = a.optString("app_name", "")
                val alt = a.optString("app_name_alt", "")
                val query = a.optString("query", "").trim()
                if (query.isEmpty()) {
                    Pair("কী সার্চ করতে হবে বুঝতে পারিনি।", "")
                } else {
                    val note = AppHelper.searchInApp(this, listOf(appName, alt), query)
                    if (note.isNotEmpty()) {
                        wakeMode = false
                        continuousMode = false
                        Pair("", note)
                    } else {
                        Pair("ফোনে $appName অ্যাপটা খুঁজে পাইনি।", "")
                    }
                }
            }
            "play_song" -> {
                val appName = a.optString("app_name", "")
                val alt = a.optString("app_name_alt", "")
                val song = a.optString("song", "").trim()
                if (song.isEmpty()) {
                    Pair("কোন গান চালাতে হবে বুঝতে পারিনি।", "")
                } else {
                    val note = AppHelper.playSong(this, listOf(appName, alt), song)
                    wakeMode = false
                    continuousMode = false
                    Pair("", note)
                }
            }
            "type_text" -> {
                val txt = a.optString("text", "").trim()
                if (txt.isEmpty()) {
                    Pair("কী লিখতে হবে বুঝতে পারিনি।", "")
                } else {
                    AppHelper.copyToClipboard(this, txt)
                    if (!isAccessibilityOn()) {
                        runOnUiThread { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        Pair("লেখাটা কপি করেছি, তবে অটো লিখতে অ্যাক্সেসিবিলিটি চালু করো।", "Copied: $txt")
                    } else {
                        AutoTask.armType(txt)
                        wakeMode = false
                        continuousMode = false
                        runOnUiThread { handler.postDelayed({ moveTaskToBack(true) }, 400) }
                        Pair("", "Typing: $txt")
                    }
                }
            }
            "make_call" -> {
                val cName = a.optString("name", "").trim()
                val cAlt = a.optString("name_alt", "").trim()
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread { requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 2) }
                    Pair("কন্টাক্টস পারমিশন দাও, তারপর আবার বলো।", "")
                } else {
                    val found = WaContacts.find(this, listOf(cName, cAlt))
                    val m = found.match
                    if (m == null) {
                        Pair("কন্টাক্টে $cName খুঁজে পাইনি।", "")
                    } else {
                        val direct = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                        if (!direct) runOnUiThread { requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 5) }
                        PhoneControl.callNumber(this, m.number, direct)
                        wakeMode = false
                        continuousMode = false
                        Pair("", "Calling: ${m.name}")
                    }
                }
            }
            "toggle_torch" -> {
                val on = a.optBoolean("on", true)
                val ok = PhoneControl.setTorch(this, on)
                if (ok) Pair("", if (on) "Torch ON" else "Torch OFF")
                else Pair("টর্চ চালু করা যায়নি।", "")
            }
            "set_volume" -> {
                val act = a.optString("action", "up")
                PhoneControl.changeVolume(this, act)
                Pair("", "Volume: $act")
            }
            "save_memory" -> {
                val fact = a.optString("fact", "").trim()
                if (fact.isNotEmpty()) {
                    MemoryStore.add(this, fact)
                    Pair(reply, "Saved: $fact")
                } else {
                    Pair("কী মনে রাখতে হবে বুঝতে পারিনি।", "")
                }
            }
            "get_weather" -> {
                val city = a.optString("city", "Bhairab")
                val w = WeatherHelper.get(city)
                if (w.isNotEmpty()) Pair("$city এর আবহাওয়া এখন: $w", "Weather: $w")
                else Pair("আবহাওয়ার খবর পাওয়া যায়নি।", "")
            }
            "read_notifications" -> {
                if (!isNotifAccessOn()) {
                    runOnUiThread { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    Pair("আগে নোটিফিকেশন অ্যাক্সেস চালু করো, তারপর আবার বলো।", "Open Notification Access")
                } else {
                    val s = NotifStore.readSummary(this)
                    if (s.isEmpty()) Pair("কোনো নতুন মেসেজ বা নোটিফিকেশন নেই।", "")
                    else Pair(s, "Notifications read")
                }
            }
            "web_search" -> {
                val q = a.optString("query", "").trim()
                if (q.isEmpty()) {
                    Pair("কী খুঁজতে হবে বুঝতে পারিনি।", "")
                } else {
                    val ans = LiveSearchHelper.search(getKey(), q)
                    if (ans.isNotEmpty()) Pair(ans, "Google Search: $q")
                    else Pair("ইন্টারনেট থেকে এই তথ্যটা এখন পাওয়া যায়নি।", "")
                }
            }
            "deep_research" -> {
                val topic = a.optString("topic", "").trim()
                if (topic.isEmpty()) {
                    Pair("কোন বিষয়ে রিসার্চ করতে হবে বলো।", "")
                } else {
                    val report = DeepResearchHelper.research(getKey(), topic)
                    if (report.isNotEmpty()) {
                        CanvasHelper.update("Research_$topic", report)
                        Pair(report, "Deep Research done (Canvas-e edit/PDF save kora jabe)")
                    } else {
                        Pair("এই বিষয়ে এখন রিসার্চ করা যায়নি।", "")
                    }
                }
            }
            "create_artifact" -> {
                val title = a.optString("title", "Nabo_App")
                val html = a.optString("html", "").trim()
                if (html.isEmpty()) {
                    Pair("আর্টিফ্যাক্ট তৈরি করা যায়নি।", "")
                } else {
                    ArtifactHelper.update(title, html)
                    CanvasHelper.update(title, html)
                    runOnUiThread {
                        ArtifactHelper.showPreview(this, title, html) { msg ->
                            append("(Artifact: $msg)\n\n")
                        }
                    }
                    Pair("লাইভ প্রিভিউ খুলে দিয়েছি, দেখে নাও।", "Artifact ready: $title")
                }
            }
            "generate_image" -> {
                val p = a.optString("prompt", "").trim()
                if (p.isEmpty()) {
                    Pair("কীসের ছবি বানাতে হবে বলো।", "")
                } else {
                    val res = ImageGenHelper.generate(this, getKey(), p)
                    if (res != null) {
                        runOnUiThread { showGeneratedImage(res.bitmap, res.savedName) }
                        Pair("ছবিটা বানিয়ে গ্যালারিতে সেভ করে দিয়েছি।", "Image saved: ${res.savedName}")
                    } else {
                        Pair("এখন ছবি তৈরি করা যায়নি, একটু পর আবার চেষ্টা করো।", "")
                    }
                }
            }
            "create_file" -> {
                val title = a.optString("title", "Nabo_Document")
                val content = a.optString("content", "").trim()
                val format = a.optString("format", "pdf")
                if (content.isEmpty()) {
                    Pair("ফাইলে কী লিখতে হবে বুঝতে পারিনি।", "")
                } else {
                    CanvasHelper.update(title, content)
                    val path = FileGenHelper.createFile(this, title, content, format)
                    Pair("ফাইলটা বানিয়ে সেভ করে দিয়েছি।", "File saved: $path")
                }
            }
            "add_calendar_event" -> {
                val title = a.optString("title", "Event").ifBlank { "Event" }
                val h = a.optInt("hour", 10)
                val m = a.optInt("minute", 0)
                val days = a.optInt("days_from_now", 0)
                GoogleAppsHelper.addCalendarEvent(this, title, h, m, days)
                wakeMode = false
                continuousMode = false
                Pair("", "Calendar: $title")
            }
            "compose_email" -> {
                val to = a.optString("to", "")
                val subject = a.optString("subject", "")
                val body = a.optString("body", "")
                GoogleAppsHelper.composeEmail(this, to, subject, body)
                wakeMode = false
                continuousMode = false
                Pair("", "Gmail compose opened")
            }
            "maps_navigate" -> {
                val place = a.optString("place", "").trim()
                val nav = a.optBoolean("navigate", true)
                if (place.isEmpty()) {
                    Pair("কোন জায়গার রাস্তা দেখাবো?", "")
                } else {
                    GoogleAppsHelper.openMaps(this, place, nav)
                    wakeMode = false
                    continuousMode = false
                    Pair("", "Maps: $place")
                }
            }
            "open_drive" -> {
                val q = a.optString("query", "").trim()
                DriveHelper.openDrive(this, q)
                wakeMode = false
                continuousMode = false
                Pair("", if (q.isEmpty()) "Google Drive opened" else "Drive search: $q")
            }
            else -> Pair(reply, "")
        }
    }

    private fun isAccessibilityOn(): Boolean {
        val s = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return s.contains("$packageName/") && s.contains("WaSendService")
    }

    private fun scheduleWish(a: JSONObject, reply: String): Pair<String, String> {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (wakeMode && km.isKeyguardLocked) {
            return Pair("ফোন লক থাকলে হোয়াটসঅ্যাপ শিডিউল করা যাবে না। আগে অ্যাপ খোলো।", "")
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            runOnUiThread { requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 2) }
            return Pair("কন্টাক্টস পারমিশন দাও, তারপর আবার বলো।", "")
        }
        var h = a.optInt("hour", -1)
        var m = a.optInt("minute", 0)
        val inMin = a.optInt("in_minutes", 0)
        if (inMin > 0) {
            val cal = Calendar.getInstance()
            cal.add(Calendar.MINUTE, inMin)
            h = cal.get(Calendar.HOUR_OF_DAY)
            m = cal.get(Calendar.MINUTE)
        }
        val msg = a.optString("message", "").trim()
        val name = a.optString("name", "").trim()
        if (h !in 0..23 || m !in 0..59 || msg.isEmpty() || name.isEmpty()) {
            return Pair("নাম, সময় বা মেসেজ বুঝতে পারিনি, আবার বলো।", "")
        }
        val found = WaContacts.find(this, listOf(name, a.optString("name_alt", "")))
        val match = found.match
        if (match == null) {
            return if (found.ambiguous.isNotEmpty()) {
                Pair("একাধিক কন্টাক্ট মিলে গেছে: " + found.ambiguous.joinToString(", ") + "। পুরো নাম বলো।", "")
            } else {
                Pair("কন্টাক্টে $name খুঁজে পাইনি। নামটা কীভাবে লেখা আছে?", "")
            }
        }

        val t = Wishes.add(this, h, m, match.name, match.number, msg)
        val notes = ArrayList<String>()
        notes.add("WhatsApp: ${match.name} (+${match.number}), " + Alarms.format(t))
        notes.add("Message: $msg")
        if (!isAccessibilityOn()) {
            runOnUiThread { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            notes.add("Accessibility-te MyAI chalu koro, na hole Send chapbe na")
            return Pair("$reply তবে আগে অ্যাক্সেসিবিলিটি চালু করতে হবে।", notes.joinToString("\n"))
        }
        return Pair(reply, notes.joinToString("\n"))
    }

    private fun fn(name: String, desc: String, props: JSONObject, required: List<String>): JSONObject =
        JSONObject()
            .put("name", name)
            .put("description", desc)
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", props)
                    .put("required", JSONArray(required))
            )

    private fun tools(): JSONArray {
        val reply = JSONObject().put("type", "STRING").put(
            "description",
            "User-er bhashay (Bangla-y khanti Bangla okkhore, English-e natural English) ek-duo line-er confirmation. " +
                "Jore pora hobe, tai emoji ba star dio na."
        )
        val label = JSONObject().put("type", "STRING")
            .put("description", "Alarm-er naam. Na thakle Alarm")
        val hour = JSONObject().put("type", "INTEGER")
            .put("description", "24-hour format-e ghonta, 0 theke 23")
        val minute = JSONObject().put("type", "INTEGER")
            .put("description", "Minute, 0 theke 59")
        val minutes = JSONObject().put("type", "INTEGER")
            .put("description", "Ekhon theke koto minute por")

        val decls = JSONArray()
            .put(
                fn(
                    "set_alarm", "Nirdishto shomoye alarm set kore",
                    JSONObject().put("hour", hour).put("minute", minute)
                        .put("label", label).put("reply", reply),
                    listOf("hour", "minute", "reply")
                )
            )
            .put(
                fn(
                    "set_alarm_in", "Ekhon theke kichu minute por alarm ba timer set kore",
                    JSONObject().put("minutes", minutes).put("label", label).put("reply", reply),
                    listOf("minutes", "reply")
                )
            )
            .put(
                fn(
                    "schedule_task", "Nirdishto shomoye kono kaj ba task reminder schedule kore",
                    JSONObject()
                        .put("task", JSONObject().put("type", "STRING").put("description", "Task description"))
                        .put("hour", hour)
                        .put("minute", minute)
                        .put("in_minutes", minutes)
                        .put("reply", reply),
                    listOf("task", "reply")
                )
            )
            .put(
                fn(
                    "list_alarms", "Set kora alarm o scheduled task-er talika dekhay",
                    JSONObject().put("reply", reply), listOf("reply")
                )
            )
            .put(
                fn(
                    "stop_alarm", "Ekhon bajte thaka alarm bondho kore. Alarm na bajle porer (shobcheye kachher) alarm-ta mushe dey",
                    JSONObject().put("reply", reply), listOf("reply")
                )
            )
            .put(
                fn(
                    "cancel_all_alarms", "Shob set kora alarm mushe dey",
                    JSONObject().put("reply", reply), listOf("reply")
                )
            )

        val nameP = JSONObject().put("type", "STRING")
            .put("description", "Contact-er naam, user jevabe bolechhe")
        val nameAlt = JSONObject().put("type", "STRING")
            .put("description", "Oi naam-er onno lipi-te banan (Bangla hole English, English hole Bangla)")
        val msgP = JSONObject().put("type", "STRING")
            .put("description", "WhatsApp-e pathanor puro message, tumi likhbe")
        decls.put(
            fn(
                "schedule_whatsapp",
                "Kono contact-ke WhatsApp-e nirdishto shomoye message pathanor schedule kore",
                JSONObject().put("name", nameP).put("name_alt", nameAlt)
                    .put("hour", hour).put("minute", minute)
                    .put("in_minutes", minutes)
                    .put("message", msgP).put("reply", reply),
                listOf("name", "message", "reply")
            )
        )
        decls.put(
            fn(
                "list_wishes", "Schedule kora WhatsApp message-er talika dekhay",
                JSONObject().put("reply", reply), listOf("reply")
            )
        )
        decls.put(
            fn(
                "cancel_wishes", "Schedule kora shob WhatsApp message mushe dey",
                JSONObject().put("reply", reply), listOf("reply")
            )
        )

        val appP = JSONObject().put("type", "STRING")
            .put("description", "App-er naam, jemon YouTube, Daraz, Facebook")
        val appAltP = JSONObject().put("type", "STRING")
            .put("description", "App-er English naam (jodi user Bangla-y bole)")
        val queryP = JSONObject().put("type", "STRING")
            .put("description", "Ja search korte hobe")
        val songP = JSONObject().put("type", "STRING")
            .put("description", "User jei gaan-er exact naam boleche (ager kono gaan nijer theke dibe na)")
        val textP = JSONObject().put("type", "STRING")
            .put("description", "Jei lekha-ta screen-er box-e type korte hobe")

        decls.put(
            fn(
                "open_app", "Phone-er je kono app khole",
                JSONObject().put("app_name", appP).put("app_name_alt", appAltP).put("reply", reply),
                listOf("app_name", "reply")
            )
        )
        decls.put(
            fn(
                "search_in_app", "Kono app-e (jemon YouTube, Google, Daraz) kichu search kore",
                JSONObject().put("app_name", appP).put("app_name_alt", appAltP)
                    .put("query", queryP).put("reply", reply),
                listOf("query", "reply")
            )
        )
        decls.put(
            fn(
                "play_song", "YouTube ba onno app-e user-er bola exact gaan ba video play kore",
                JSONObject().put("app_name", appP).put("app_name_alt", appAltP)
                    .put("song", songP).put("reply", reply),
                listOf("song", "reply")
            )
        )
        decls.put(
            fn(
                "type_text", "Ager app-er text box-e kono kichu auto likhe dey",
                JSONObject().put("text", textP).put("reply", reply),
                listOf("text", "reply")
            )
        )
        decls.put(
            fn(
                "make_call", "Kono contact-ke phone call dey",
                JSONObject().put("name", nameP).put("name_alt", nameAlt).put("reply", reply),
                listOf("name", "reply")
            )
        )
        decls.put(
            fn(
                "toggle_torch", "Phone-er flashlight/torch ON ba OFF kore",
                JSONObject().put("on", JSONObject().put("type", "BOOLEAN")).put("reply", reply),
                listOf("on", "reply")
            )
        )
        decls.put(
            fn(
                "set_volume", "Phone-er volume baray, komay, max ba mute kore",
                JSONObject().put(
                    "action",
                    JSONObject().put("type", "STRING").put("description", "up, down, max, or mute")
                ).put("reply", reply),
                listOf("action", "reply")
            )
        )
        decls.put(
            fn(
                "save_memory", "User-er kono kotha ba tothyo mone rakhar jonno save kore",
                JSONObject().put("fact", JSONObject().put("type", "STRING")).put("reply", reply),
                listOf("fact", "reply")
            )
        )
        decls.put(
            fn(
                "get_weather", "Kono shohore ajker abohawa (weather) jane",
                JSONObject().put(
                    "city",
                    JSONObject().put("type", "STRING").put("description", "City name in English, default Bhairab")
                ).put("reply", reply),
                listOf("reply")
            )
        )
        decls.put(
            fn(
                "read_notifications", "Phone-e asha shesh message ba notification pore shonay",
                JSONObject().put("reply", reply),
                listOf("reply")
            )
        )
        decls.put(
            fn(
                "web_search", "Internet theke live khobor, dam, score ba notun tothyo Google search kore jane",
                JSONObject().put("query", queryP).put("reply", reply),
                listOf("query", "reply")
            )
        )
        decls.put(
            fn(
                "deep_research", "Kono bishoye internet theke gobhir research kore complete report banay",
                JSONObject()
                    .put("topic", JSONObject().put("type", "STRING").put("description", "Research topic"))
                    .put("reply", reply),
                listOf("topic", "reply")
            )
        )
        decls.put(
            fn(
                "create_artifact", "Interactive HTML/CSS/JS app, website, calculator ba diagram toiri kore live preview dekhay",
                JSONObject()
                    .put("title", JSONObject().put("type", "STRING").put("description", "Artifact title"))
                    .put("html", JSONObject().put("type", "STRING").put("description", "Complete self-contained HTML/CSS/JS code"))
                    .put("reply", reply),
                listOf("title", "html", "reply")
            )
        )
        decls.put(
            fn(
                "generate_image", "User-er bornona moto notun chhobi, logo ba art toiri kore",
                JSONObject().put(
                    "prompt",
                    JSONObject().put("type", "STRING").put("description", "Detailed image description in English")
                ).put("reply", reply),
                listOf("prompt", "reply")
            )
        )
        decls.put(
            fn(
                "create_file", "PDF ba TXT file toiri kore Downloads/Nabo folder-e save kore",
                JSONObject()
                    .put("title", JSONObject().put("type", "STRING").put("description", "File title"))
                    .put("content", JSONObject().put("type", "STRING").put("description", "Full text content of the file"))
                    .put("format", JSONObject().put("type", "STRING").put("description", "pdf or txt"))
                    .put("reply", reply),
                listOf("title", "content", "format", "reply")
            )
        )
        decls.put(
            fn(
                "add_calendar_event", "Google Calendar-e notun event/meeting add kore",
                JSONObject()
                    .put("title", JSONObject().put("type", "STRING"))
                    .put("hour", hour)
                    .put("minute", minute)
                    .put("days_from_now", JSONObject().put("type", "INTEGER").put("description", "0 for today, 1 for tomorrow"))
                    .put("reply", reply),
                listOf("title", "reply")
            )
        )
        decls.put(
            fn(
                "compose_email", "Gmail-e notun email likhe pathanor jonno ready kore",
                JSONObject()
                    .put("to", JSONObject().put("type", "STRING").put("description", "Recipient email if given, else empty"))
                    .put("subject", JSONObject().put("type", "STRING"))
                    .put("body", JSONObject().put("type", "STRING"))
                    .put("reply", reply),
                listOf("subject", "body", "reply")
            )
        )
        decls.put(
            fn(
                "maps_navigate", "Google Maps-e kono jayga khuje dey ba jawar rasta dekhay",
                JSONObject()
                    .put("place", JSONObject().put("type", "STRING"))
                    .put("navigate", JSONObject().put("type", "BOOLEAN").put("description", "true for directions, false to view place"))
                    .put("reply", reply),
                listOf("place", "reply")
            )
        )
        decls.put(
            fn(
                "open_drive", "Google Drive khole ba Drive-e kono file search kore",
                JSONObject()
                    .put("query", JSONObject().put("type", "STRING").put("description", "File name to search, or empty to open Drive"))
                    .put("reply", reply),
                listOf("reply")
            )
        )

        return JSONArray().put(JSONObject().put("functionDeclarations", decls))
    }
}