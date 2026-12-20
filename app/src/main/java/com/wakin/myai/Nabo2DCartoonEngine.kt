package com.wakin.myai

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.FileInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

object Nabo2DCartoonEngine {

    enum class StyleMode {
        CARTOON_2D,
        STICK
    }

    data class Scene2D(
        val title: String,
        val durationSec: Float = 5.5f,
        val action: String = "WALK", // WALK, RUN, JUMP, WAVE, CHEER, PUSH_BOULDER, SCALE_BALANCE, BATTERY_CHARGE, VS_COMPARE, LIGHTBULB_IDEA, CLOCK_TIME, CROWN_WIN
        val expression: String = "HAPPY", // HAPPY, ANGRY, SHOCKED, LAUGH
        val theme: String = "FOREST", // FOREST, MOUNTAIN, CITY, ARENA
        val leftLabel: String = "LAZY",
        val rightLabel: String = "FOCUSED",
        val shirtColor: Int = Color.parseColor("#2563EB"),
        val pantsColor: Int = Color.parseColor("#1E293B"),
        val skinColor: Int = Color.parseColor("#FACC15"),
        val hatColor: Int = Color.parseColor("#EF4444")
    )

    fun defaultScenes(mode: StyleMode): List<Scene2D> = if (mode == StyleMode.STICK) {
        listOf(
            Scene2D("FOCUS VS DISTRACTION", 5.5f, "VS_COMPARE", "HAPPY", "FOREST", "DISTRACTED", "FOCUSED"),
            Scene2D("KEEP PUSHING", 5.5f, "PUSH_BOULDER", "ANGRY", "MOUNTAIN"),
            Scene2D("EVERY MINUTE COUNTS", 5.0f, "CLOCK_TIME", "SHOCKED", "CITY"),
            Scene2D("BUILD ENERGY", 5.0f, "BATTERY_CHARGE", "LAUGH", "ARENA"),
            Scene2D("WIN THE CROWN", 5.5f, "CROWN_WIN", "HAPPY", "ARENA")
        )
    } else {
        listOf(
            Scene2D("নতুন শুরু", 5.5f, "WALK", "HAPPY", "FOREST"),
            Scene2D("মজার চমক!", 5.5f, "JUMP", "SHOCKED", "MOUNTAIN"),
            Scene2D("দৌড়ে এগিয়ে চলা", 5.5f, "RUN", "LAUGH", "CITY"),
            Scene2D("সবার জয়!", 5.5f, "CHEER", "HAPPY", "ARENA")
        )
    }

    fun renderMp4(
        ctx: Context,
        mode: StyleMode,
        scenes: List<Scene2D>,
        pcmAudio: ByteArray?,
        captionText: String,
        isShorts: Boolean,
        fileNameBase: String,
        sampleRate: Int = 24000,
        channelCount: Int = 1,
        onProgress: ((Int, String, Int) -> Unit)? = null
    ): String {
        val safeScenes = if (scenes.isNotEmpty()) scenes else defaultScenes(mode)

        val width = if (isShorts) 720 else 1280
        val height = if (isShorts) 1280 else 720
        val fps = 24
        val safeRate = if (sampleRate in 8000..48000) sampleRate else 24000
        val safeChannels = if (channelCount in 1..2) channelCount else 1
        val bytesPerSec = safeRate * safeChannels * 2.0

        val sceneSec = safeScenes.sumOf { it.durationSec.toDouble() }.coerceAtLeast(10.0)
        val audioSec = if (pcmAudio != null && pcmAudio.size > 1000) {
            maxOf(sceneSec, pcmAudio.size / bytesPerSec)
        } else {
            sceneSec
        }
        val totalFrames = (audioSec * fps).toInt().coerceIn(fps * 6, fps * 180)
        val captionChunks = splitCaptions(captionText)

        val tempFile = File(ctx.cacheDir, "${fileNameBase}_2d.mp4")
        if (tempFile.exists()) tempFile.delete()

        var videoCodec: MediaCodec? = null
        var audioCodec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_600_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val vCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            videoCodec = vCodec
            vCodec.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = vCodec.createInputSurface()
            vCodec.start()

            val hasAudio = pcmAudio != null && pcmAudio.size > 1000
            if (hasAudio) {
                val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, safeRate, safeChannels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                audioCodec = aCodec
                aCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aCodec.start()
            }

            val m = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            var vTrack = -1
            var aTrack = -1
            var vOutFrame = 0L

            val vInfo = MediaCodec.BufferInfo()
            val aInfo = MediaCodec.BufferInfo()
            val pendingVideo = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
            val pendingAudio = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()

            fun tryStartMuxer() {
                if (muxerStarted) return
                if (vTrack >= 0 && (!hasAudio || aTrack >= 0)) {
                    m.start()
                    muxerStarted = true
                    for ((b, bi) in pendingVideo) m.writeSampleData(vTrack, java.nio.ByteBuffer.wrap(b), bi)
                    pendingVideo.clear()
                    for ((b, bi) in pendingAudio) m.writeSampleData(aTrack, java.nio.ByteBuffer.wrap(b), bi)
                    pendingAudio.clear()
                }
            }

            fun drainVideo(eos: Boolean) {
                if (eos) vCodec.signalEndOfInputStream()
                while (true) {
                    val idx = vCodec.dequeueOutputBuffer(vInfo, if (eos) 10_000L else 0L)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!eos) break
                    } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (vTrack < 0) {
                            vTrack = m.addTrack(vCodec.outputFormat)
                            tryStartMuxer()
                        }
                    } else if (idx >= 0) {
                        val buf = vCodec.getOutputBuffer(idx)
                        if (buf != null && vInfo.size > 0 && (vInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            buf.position(vInfo.offset)
                            buf.limit(vInfo.offset + vInfo.size)
                            val bi = MediaCodec.BufferInfo().apply {
                                offset = 0
                                size = vInfo.size
                                flags = vInfo.flags
                                presentationTimeUs = vOutFrame * (1_000_000L / fps)
                            }
                            vOutFrame++
                            if (muxerStarted) m.writeSampleData(vTrack, buf, bi)
                            else {
                                val arr = ByteArray(vInfo.size)
                                buf.get(arr)
                                pendingVideo.add(arr to bi)
                            }
                        }
                        vCodec.releaseOutputBuffer(idx, false)
                        if ((vInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            fun drainAudio(eos: Boolean) {
                val ac = audioCodec ?: return
                while (true) {
                    val idx = ac.dequeueOutputBuffer(aInfo, if (eos) 10_000L else 0L)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!eos) break
                    } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (aTrack < 0) {
                            aTrack = m.addTrack(ac.outputFormat)
                            tryStartMuxer()
                        }
                    } else if (idx >= 0) {
                        val buf = ac.getOutputBuffer(idx)
                        if (buf != null && aInfo.size > 0 && (aInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            buf.position(aInfo.offset)
                            buf.limit(aInfo.offset + aInfo.size)
                            val bi = MediaCodec.BufferInfo().apply {
                                offset = 0
                                size = aInfo.size
                                flags = aInfo.flags
                                presentationTimeUs = aInfo.presentationTimeUs
                            }
                            if (muxerStarted) m.writeSampleData(aTrack, buf, bi)
                            else {
                                val arr = ByteArray(aInfo.size)
                                buf.get(arr)
                                pendingAudio.add(arr to bi)
                            }
                        }
                        ac.releaseOutputBuffer(idx, false)
                        if ((aInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            val ac = audioCodec
            if (hasAudio && pcmAudio != null && ac != null) {
                var offset = 0
                var samplesFed = 0L
                val frameBytes = safeChannels * 2
                val chunkBytes = 2048
                while (offset < pcmAudio.size) {
                    val inIdx = ac.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = ac.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val toWrite = minOf(chunkBytes, pcmAudio.size - offset, inBuf.capacity())
                            inBuf.put(pcmAudio, offset, toWrite)
                            val pts = (samplesFed * 1_000_000L) / safeRate
                            ac.queueInputBuffer(inIdx, 0, toWrite, pts, 0)
                            offset += toWrite
                            samplesFed += (toWrite / frameBytes)
                        }
                    }
                    drainAudio(false)
                }
                val eosIdx = ac.dequeueInputBuffer(10_000L)
                if (eosIdx >= 0) {
                    val pts = (samplesFed * 1_000_000L) / safeRate
                    ac.queueInputBuffer(eosIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                drainAudio(true)
            }

            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = if (isShorts) 44f else 50f
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(8f, 0f, 3f, Color.parseColor("#CC000000"))
            }
            val capPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE600")
                textSize = if (isShorts) 40f else 44f
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
            }
            val capBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC111827")
            }

            val framesPerScene = (totalFrames.toFloat() / safeScenes.size).coerceAtLeast(1f)
            for (f in 0 until totalFrames) {
                val sceneIdx = (f / framesPerScene).toInt().coerceIn(0, safeScenes.size - 1)
                val t = ((f - sceneIdx * framesPerScene) / framesPerScene).coerceIn(0f, 1f)
                val scene = safeScenes[sceneIdx]

                val cap = if (captionChunks.isNotEmpty()) {
                    val ci = ((f.toFloat() / totalFrames) * captionChunks.size).toInt().coerceIn(0, captionChunks.size - 1)
                    captionChunks[ci]
                } else ""

                val canvas = inputSurface.lockCanvas(null)
                try {
                    if (mode == StyleMode.STICK) {
                        drawStickFrame(canvas, width, height, scene, t, f.toFloat() / fps, titlePaint, capPaint, capBg, isShorts, cap)
                    } else {
                        drawCartoon2DFrame(canvas, width, height, scene, t, f.toFloat() / fps, titlePaint, capPaint, capBg, isShorts, cap)
                    }
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainVideo(false)

                if (f % (fps * 2) == 0) {
                    val pct = 45 + ((f * 53) / totalFrames)
                    onProgress?.invoke(pct.coerceAtMost(98), "2D Engine রেন্ডার করছে...", 5)
                }
            }
            drainVideo(true)

            if (muxerStarted) m.stop()
            m.release()
            muxer = null

            val suffix = if (mode == StyleMode.STICK) "Stick2D" else "Cartoon2D"
            return saveVideoToGallery(ctx, tempFile, "${fileNameBase}_${suffix}.mp4")
        } catch (_: Exception) {
            return ""
        } finally {
            try { videoCodec?.stop(); videoCodec?.release() } catch (_: Exception) {}
            try { audioCodec?.stop(); audioCodec?.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
            try { tempFile.delete() } catch (_: Exception) {}
        }
    }

    private fun drawCartoon2DFrame(
        c: Canvas,
        w: Int,
        h: Int,
        scene: Scene2D,
        t: Float,
        timeSec: Float,
        titlePaint: TextPaint,
        capPaint: TextPaint,
        capBg: Paint,
        isShorts: Boolean,
        caption: String
    ) {
        val (skyTop, skyBot, hillColor, groundColor) = when (scene.theme.uppercase()) {
            "MOUNTAIN" -> listOf(Color.parseColor("#38BDF8"), Color.parseColor("#FEF08A"), Color.parseColor("#475569"), Color.parseColor("#166534"))
            "CITY" -> listOf(Color.parseColor("#6366F1"), Color.parseColor("#F472B6"), Color.parseColor("#334155"), Color.parseColor("#1E293B"))
            "ARENA" -> listOf(Color.parseColor("#F59E0B"), Color.parseColor("#FDE68A"), Color.parseColor("#9A3412"), Color.parseColor("#7C2D12"))
            else -> listOf(Color.parseColor("#0EA5E9"), Color.parseColor("#BAE6FD"), Color.parseColor("#22C55E"), Color.parseColor("#15803D"))
        }

        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h * 0.68f, skyTop, skyBot, Shader.TileMode.CLAMP)
        })

        // সূর্য + মেঘ
        val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FDE047") }
        c.drawCircle(w * 0.82f, h * 0.16f, if (isShorts) 68f else 84f, sunPaint)

        val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E6FFFFFF") }
        val cShift = ((timeSec * 28f) % (w + 260f)) - 130f
        drawCloud(c, cShift, h * 0.21f, 1.0f, cloudPaint)
        drawCloud(c, (cShift + w * 0.55f) % (w + 260f) - 130f, h * 0.15f, 0.78f, cloudPaint)

        // 2D পাহাড়
        val horizonY = h * 0.62f
        val hillPath = Path().apply {
            moveTo(0f, h.toFloat())
            lineTo(0f, horizonY)
            quadTo(w * 0.28f, horizonY - 150f, w * 0.55f, horizonY - 30f)
            quadTo(w * 0.82f, horizonY - 180f, w.toFloat(), horizonY - 20f)
            lineTo(w.toFloat(), h.toFloat())
            close()
        }
        c.drawPath(hillPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hillColor })
        c.drawRect(0f, horizonY + 45f, w.toFloat(), h.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = groundColor })

        // ২টা 2D ক্যারেক্টার (ব্লিংক, Lip-Sync, হাত-পা নাড়া)
        val jumpOffset = if (scene.action.uppercase() == "JUMP") abs(sin(t * PI * 2.0)).toFloat() * 90f else 0f
        val walkX = when (scene.action.uppercase()) {
            "WALK" -> (t - 0.5f) * 180f
            "RUN" -> (t - 0.5f) * 280f
            else -> 0f
        }
        val baseY = h * 0.66f

        drawCartoonCharacter2D(
            c = c,
            x = w * 0.42f + walkX,
            y = baseY - jumpOffset,
            groundY = baseY,
            scale = if (isShorts) 1.15f else 1.05f,
            timeSec = timeSec,
            action = scene.action,
            expression = scene.expression,
            isSpeaking = true,
            shirtColor = scene.shirtColor,
            pantsColor = scene.pantsColor,
            skinColor = scene.skinColor,
            hatColor = scene.hatColor
        )

        drawCartoonCharacter2D(
            c = c,
            x = w * 0.72f,
            y = baseY,
            groundY = baseY,
            scale = if (isShorts) 1.0f else 0.92f,
            timeSec = timeSec + 1.1f,
            action = if (scene.action.uppercase() == "RUN") "JUMP" else "WAVE",
            expression = "HAPPY",
            isSpeaking = false,
            shirtColor = Color.parseColor("#10B981"),
            pantsColor = Color.parseColor("#0F172A"),
            skinColor = Color.parseColor("#FDE68A"),
            hatColor = Color.parseColor("#F59E0B")
        )

        drawTitleAndCaption(c, w, h, scene.title, caption, titlePaint, capPaint, capBg, isShorts)
    }

    private fun drawCloud(c: Canvas, x: Float, y: Float, s: Float, p: Paint) {
        c.drawCircle(x, y, 36f * s, p)
        c.drawCircle(x + 34f * s, y - 10f * s, 44f * s, p)
        c.drawCircle(x + 74f * s, y, 34f * s, p)
        c.drawRoundRect(RectF(x - 10f * s, y + 6f * s, x + 84f * s, y + 36f * s), 18f * s, 18f * s, p)
    }

    private fun drawCartoonCharacter2D(
        c: Canvas,
        x: Float,
        y: Float,
        groundY: Float,
        scale: Float,
        timeSec: Float,
        action: String,
        expression: String,
        isSpeaking: Boolean,
        shirtColor: Int,
        pantsColor: Int,
        skinColor: Int,
        hatColor: Int
    ) {
        // মাটিতে শ্যাডো
        c.drawOval(RectF(x - 52f * scale, groundY + 12f, x + 52f * scale, groundY + 34f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#55000000")
        })

        val speed = if (action.uppercase() == "RUN") 14f else 8f
        val swing = sin(timeSec * speed) * 28f * scale
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            style = Paint.Style.STROKE
            strokeWidth = 6f * scale
            strokeCap = Paint.Cap.ROUND
        }

        // পা
        val legPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pantsColor; strokeWidth = 22f * scale; strokeCap = Paint.Cap.ROUND }
        c.drawLine(x - 18f * scale, y - 35f * scale, x - 24f * scale + swing, y + 22f * scale, legPaint)
        c.drawLine(x + 18f * scale, y - 35f * scale, x + 24f * scale - swing, y + 22f * scale, legPaint)

        // শরীর
        val bodyRect = RectF(x - 46f * scale, y - 135f * scale, x + 46f * scale, y - 28f * scale)
        c.drawRoundRect(bodyRect, 26f * scale, 26f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = shirtColor })
        c.drawRoundRect(bodyRect, 26f * scale, 26f * scale, outline)

        // হাত
        val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = skinColor; strokeWidth = 18f * scale; strokeCap = Paint.Cap.ROUND }
        val armTop = y - 115f * scale
        val armEndY = if (action.uppercase() == "CHEER" || action.uppercase() == "WAVE") y - 185f * scale else y - 55f * scale
        c.drawLine(x - 48f * scale, armTop, x - 78f * scale, armEndY - swing * 0.4f, armPaint)
        c.drawLine(x + 48f * scale, armTop, x + 78f * scale, armEndY + swing * 0.4f, armPaint)

        // মাথা
        val headCenterY = y - 185f * scale
        val headRect = RectF(x - 52f * scale, headCenterY - 52f * scale, x + 52f * scale, headCenterY + 52f * scale)
        c.drawRoundRect(headRect, 36f * scale, 36f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = skinColor })
        c.drawRoundRect(headRect, 36f * scale, 36f * scale, outline)

        // হ্যাট
        c.drawRoundRect(RectF(x - 56f * scale, headCenterY - 72f * scale, x + 56f * scale, headCenterY - 38f * scale), 16f * scale, 16f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hatColor })

        // চোখ ও ব্লিংক
        val blink = (timeSec % 3.5f) > 3.35f
        val eyeY = headCenterY - 8f * scale
        if (blink) {
            c.drawLine(x - 28f * scale, eyeY, x - 10f * scale, eyeY, outline)
            c.drawLine(x + 10f * scale, eyeY, x + 28f * scale, eyeY, outline)
        } else {
            val r = if (expression.uppercase() == "SHOCKED") 12f * scale else 9f * scale
            val eyeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#111827") }
            c.drawCircle(x - 20f * scale, eyeY, r, eyeFill)
            c.drawCircle(x + 20f * scale, eyeY, r, eyeFill)
        }

        // Lip-Sync মুখ
        val mouthY = headCenterY + 24f * scale
        val open = if (isSpeaking) (0.3f + 0.7f * abs(sin(timeSec * 16f))) else 0.1f
        val mw = if (expression.uppercase() == "LAUGH") 24f * scale else 16f * scale
        val mh = (6f + open * 16f) * scale
        c.drawOval(RectF(x - mw, mouthY - mh, x + mw, mouthY + mh), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#7F1D1D") })
    }

    private fun drawStickFrame(
        c: Canvas,
        w: Int,
        h: Int,
        scene: Scene2D,
        t: Float,
        timeSec: Float,
        titlePaint: TextPaint,
        capPaint: TextPaint,
        capBg: Paint,
        isShorts: Boolean,
        caption: String
    ) {
        c.drawColor(Color.BLACK)

        val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 9f
            strokeCap = Paint.Cap.ROUND
        }
        val accentStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFE600")
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeCap = Paint.Cap.ROUND
        }
        val accentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFE600") }
        val dimStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        val cx = w * 0.5f
        val cy = h * 0.48f
        val phase = (t * 4.0 * PI).toFloat()

        when (scene.action.uppercase()) {
            "PUSH_BOULDER" -> {
                c.drawLine(w * 0.14f, cy + 160f, w * 0.86f, cy - 80f, whiteStroke)
                val bx = w * 0.36f + t * (w * 0.28f)
                val by = cy + 84f - t * 96f - 52f
                c.drawCircle(bx, by, 52f, whiteStroke)
                drawStickPerson(c, bx - 76f, by + 18f, phase, lean = 24f, armsUp = false, stroke = whiteStroke)
            }
            "SCALE_BALANCE" -> {
                val tilt = sin(t * PI).toFloat() * 0.3f
                c.drawLine(cx, cy - 80f, cx, cy + 130f, whiteStroke)
                val lx = cx - cos(tilt) * 175f
                val ly = cy - 60f - sin(tilt) * 175f
                val rx = cx + cos(tilt) * 175f
                val ry = cy - 60f + sin(tilt) * 175f
                c.drawLine(lx, ly, rx, ry, whiteStroke)
                c.drawArc(RectF(lx - 52f, ly + 22f, lx + 52f, ly + 80f), 0f, 180f, false, whiteStroke)
                c.drawArc(RectF(rx - 52f, ry + 22f, rx + 52f, ry + 80f), 0f, 180f, false, accentStroke)
                c.drawText(scene.leftLabel.take(14), lx, ly - 24f, labelPaint)
                c.drawText(scene.rightLabel.take(14), rx, ry - 24f, labelPaint)
            }
            "BATTERY_CHARGE" -> {
                val rect = RectF(cx - 88f, cy - 135f, cx + 88f, cy + 135f)
                c.drawRoundRect(rect, 22f, 22f, whiteStroke)
                val fillH = (242f) * (0.15f + 0.85f * t)
                c.drawRoundRect(RectF(rect.left + 14f, rect.bottom - 14f - fillH, rect.right - 14f, rect.bottom - 14f), 12f, 12f, accentFill)
                drawStickPerson(c, cx + 168f, cy + 40f, phase, lean = 0f, armsUp = t > 0.6f, stroke = whiteStroke)
            }
            "VS_COMPARE" -> {
                c.drawLine(cx, cy - 165f, cx, cy + 165f, dimStroke)
                drawStickPerson(c, w * 0.27f, cy + 20f, 0f, lean = 16f, armsUp = false, stroke = dimStroke)
                drawStickPerson(c, w * 0.73f, cy + 20f, phase * 1.3f, lean = 0f, armsUp = sin(phase) > 0.3f, stroke = accentStroke)
                c.drawText(scene.leftLabel.take(12), w * 0.27f, cy + 185f, labelPaint)
                c.drawText(scene.rightLabel.take(12), w * 0.73f, cy + 185f, labelPaint)
            }
            "LIGHTBULB_IDEA" -> {
                drawStickPerson(c, cx, cy + 65f, phase * 0.5f, lean = 0f, armsUp = t > 0.45f, stroke = whiteStroke)
                c.drawCircle(cx, cy - 125f, 38f, if (t > 0.4f) accentStroke else whiteStroke)
            }
            "CLOCK_TIME" -> {
                c.drawCircle(cx - 95f, cy - 30f, 86f, whiteStroke)
                val a = (t * 6.0 * PI - PI / 2.0).toFloat()
                c.drawLine(cx - 95f, cy - 30f, cx - 95f + cos(a) * 64f, cy - 30f + sin(a) * 64f, accentStroke)
                drawStickPerson(c, cx + 45f + t * 120f, cy + 35f, phase * 1.8f, lean = 14f, armsUp = false, stroke = whiteStroke)
            }
            "CROWN_WIN" -> {
                drawStickPerson(c, cx, cy + 15f, phase * 0.6f, lean = 0f, armsUp = true, stroke = whiteStroke)
                val crownY = cy - 185f + (t.coerceAtMost(0.6f) / 0.6f) * 70f
                c.drawLine(cx - 34f, crownY, cx + 34f, crownY, accentStroke)
                c.drawLine(cx - 34f, crownY, cx - 18f, crownY - 32f, accentStroke)
                c.drawLine(cx - 18f, crownY - 32f, cx, crownY - 12f, accentStroke)
                c.drawLine(cx, crownY - 12f, cx + 18f, crownY - 32f, accentStroke)
                c.drawLine(cx + 18f, crownY - 32f, cx + 34f, crownY, accentStroke)
            }
            else -> {
                drawStickPerson(c, cx - 120f + t * 240f, cy + 20f, phase * 1.4f, lean = 10f, armsUp = false, stroke = accentStroke)
            }
        }

        drawTitleAndCaption(c, w, h, scene.title, caption, titlePaint, capPaint, capBg, isShorts)
    }

    private fun drawStickPerson(c: Canvas, x: Float, y: Float, phase: Float, lean: Float, armsUp: Boolean, stroke: Paint) {
        val headX = x + lean
        val headY = y - 100f
        c.drawCircle(headX, headY, 26f, stroke)
        c.drawLine(headX, headY + 26f, x, y, stroke)
        val swing = sin(phase) * 30f
        if (armsUp) {
            c.drawLine(x, y - 62f, x - 42f, y - 115f, stroke)
            c.drawLine(x, y - 62f, x + 42f, y - 115f, stroke)
        } else {
            c.drawLine(x, y - 62f, x - 26f + swing, y - 10f, stroke)
            c.drawLine(x, y - 62f, x + 26f - swing, y - 10f, stroke)
        }
        c.drawLine(x, y, x - 20f - swing, y + 68f, stroke)
        c.drawLine(x, y, x + 20f + swing, y + 68f, stroke)
    }

    private fun drawTitleAndCaption(
        c: Canvas,
        w: Int,
        h: Int,
        title: String,
        caption: String,
        titlePaint: TextPaint,
        capPaint: TextPaint,
        capBg: Paint,
        isShorts: Boolean
    ) {
        if (title.isNotBlank()) {
            val maxW = (w * 0.88f).toInt()
            val layout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            c.save()
            c.translate((w - maxW) / 2f, if (isShorts) h * 0.07f else h * 0.05f)
            layout.draw(c)
            c.restore()
        }
        if (caption.isNotBlank()) {
            val maxW = (w * 0.86f).toInt()
            val layout = StaticLayout.Builder.obtain(caption, 0, caption.length, capPaint, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            val padX = 24f
            val padY = 16f
            val boxTop = if (isShorts) h * 0.76f else h * 0.80f
            c.drawRoundRect(
                (w - maxW) / 2f - padX,
                boxTop,
                (w + maxW) / 2f + padX,
                boxTop + layout.height + padY * 2f,
                22f, 22f, capBg
            )
            c.save()
            c.translate((w - maxW) / 2f, boxTop + padY)
            layout.draw(c)
            c.restore()
        }
    }

    private fun splitCaptions(text: String): List<String> {
        val words = text.replace("\n", " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val end = minOf(i + 6, words.size)
            out.add(words.subList(i, end).joinToString(" "))
            i = end
        }
        return out
    }

    private fun saveVideoToGallery(ctx: Context, src: File, fileName: String): String {
        if (!src.exists() || src.length() < 1000L) return ""
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Nabo")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(src).use { inp -> inp.copyTo(out) }
                    }
                    return "Movies/Nabo/$fileName"
                }
            }
            try {
                @Suppress("DEPRECATION")
                val pubDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Nabo")
                if (pubDir.exists() || pubDir.mkdirs()) {
                    val dest = File(pubDir, fileName)
                    src.copyTo(dest, overwrite = true)
                    MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), arrayOf("video/mp4"), null)
                    return "Movies/Nabo/$fileName"
                }
            } catch (_: Exception) {}
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
            val dest = File(dir, fileName)
            src.copyTo(dest, overwrite = true)
            dest.absolutePath
        } catch (_: Exception) {
            ""
        }
    }
}