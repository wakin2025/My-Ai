package com.wakin.myai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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
import kotlin.math.cos
import kotlin.math.sin

object VideoMakerHelper {

    data class StickScene(
        val type: String,
        val topTitle: String,
        val leftLabel: String = "",
        val rightLabel: String = ""
    )

    fun createStickFigureMp4(
        ctx: Context,
        scenes: List<StickScene>,
        pcmAudio: ByteArray?,
        captionText: String,
        isShorts: Boolean,
        fileNameBase: String,
        sampleRate: Int = 24000,
        channelCount: Int = 1,
        onProgress: ((Int, String, Int) -> Unit)? = null
    ): String {
        val safeScenes = if (scenes.isNotEmpty()) scenes else listOf(
            StickScene("WALK_CLIMB", "START SMALL"),
            StickScene("PUSH_BOULDER", "KEEP PUSHING"),
            StickScene("VS_COMPARE", "FOCUS VS DISTRACTION", "DISTRACTED", "FOCUSED"),
            StickScene("CROWN_WIN", "NEVER GIVE UP")
        )

        val width = if (isShorts) 720 else 1280
        val height = if (isShorts) 1280 else 720
        val fps = 20
        val safeRate = if (sampleRate in 8000..48000) sampleRate else 24000
        val safeChannels = if (channelCount in 1..2) channelCount else 1
        val bytesPerSec = safeRate * safeChannels * 2.0

        val audioDurationSec = if (pcmAudio != null && pcmAudio.size > 1000) {
            (pcmAudio.size / bytesPerSec).coerceAtLeast(6.0)
        } else {
            (safeScenes.size * 4.5).coerceAtLeast(16.0)
        }
        val totalFrames = (audioDurationSec * fps).toInt().coerceIn(fps * 6, fps * 180)
        val captionChunks = splitCaptions(captionText)

        val tempFile = File(ctx.cacheDir, "${fileNameBase}.mp4")
        if (tempFile.exists()) tempFile.delete()

        var videoCodec: MediaCodec? = null
        var audioCodec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_200_000)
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
                val ready = vTrack >= 0 && (!hasAudio || aTrack >= 0)
                if (ready) {
                    m.start()
                    muxerStarted = true
                    for ((bytes, bi) in pendingVideo) {
                        m.writeSampleData(vTrack, java.nio.ByteBuffer.wrap(bytes), bi)
                    }
                    pendingVideo.clear()
                    for ((bytes, bi) in pendingAudio) {
                        m.writeSampleData(aTrack, java.nio.ByteBuffer.wrap(bytes), bi)
                    }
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
                            val copyInfo = MediaCodec.BufferInfo().apply {
                                offset = 0
                                size = vInfo.size
                                flags = vInfo.flags
                                presentationTimeUs = vOutFrame * (1_000_000L / fps)
                            }
                            vOutFrame++
                            if (muxerStarted) {
                                m.writeSampleData(vTrack, buf, copyInfo)
                            } else {
                                val arr = ByteArray(vInfo.size)
                                buf.get(arr)
                                pendingVideo.add(arr to copyInfo)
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
                            val copyInfo = MediaCodec.BufferInfo().apply {
                                offset = 0
                                size = aInfo.size
                                flags = aInfo.flags
                                presentationTimeUs = aInfo.presentationTimeUs
                            }
                            if (muxerStarted) {
                                m.writeSampleData(aTrack, buf, copyInfo)
                            } else {
                                val arr = ByteArray(aInfo.size)
                                buf.get(arr)
                                pendingAudio.add(arr to copyInfo)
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

            val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 9f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val accentStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE600")
                style = Paint.Style.STROKE
                strokeWidth = 8f
                strokeCap = Paint.Cap.ROUND
            }
            val accentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE600")
                style = Paint.Style.FILL
            }
            val dimStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#66FFFFFF")
                style = Paint.Style.STROKE
                strokeWidth = 5f
                strokeCap = Paint.Cap.ROUND
            }
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = if (isShorts) 48f else 52f
                typeface = Typeface.DEFAULT_BOLD
            }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = if (isShorts) 32f else 36f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val capPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE600")
                textSize = if (isShorts) 40f else 44f
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
            }
            val capBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC141414")
            }

            val framesPerScene = (totalFrames.toFloat() / safeScenes.size).coerceAtLeast(1f)
            for (f in 0 until totalFrames) {
                val sceneIdx = (f / framesPerScene).toInt().coerceIn(0, safeScenes.size - 1)
                val t = ((f - sceneIdx * framesPerScene) / framesPerScene).coerceIn(0f, 1f)
                val scene = safeScenes[sceneIdx]

                val capIdx = if (captionChunks.isNotEmpty()) {
                    ((f.toFloat() / totalFrames) * captionChunks.size).toInt().coerceIn(0, captionChunks.size - 1)
                } else -1
                val activeCap = if (capIdx >= 0) captionChunks[capIdx] else ""

                val canvas = inputSurface.lockCanvas(null)
                try {
                    drawStickSceneFrame(
                        canvas, width, height, scene, t, activeCap,
                        whiteStroke, whiteFill, accentStroke, accentFill, dimStroke,
                        titlePaint, labelPaint, capPaint, capBg, isShorts
                    )
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainVideo(false)

                if (f % (fps * 2) == 0) {
                    val p = 45 + ((f * 52) / totalFrames)
                    onProgress?.invoke(p.coerceAtMost(97), "স্টিক-ফিগার অ্যানিমেশন রেন্ডার হচ্ছে...", 6)
                }
            }
            drainVideo(true)

            if (muxerStarted) m.stop()
            m.release()
            muxer = null

            return saveVideoToGallery(ctx, tempFile, "${fileNameBase}.mp4")
        } catch (_: Exception) {
            return ""
        } finally {
            try { videoCodec?.stop(); videoCodec?.release() } catch (_: Exception) {}
            try { audioCodec?.stop(); audioCodec?.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
            try { tempFile.delete() } catch (_: Exception) {}
        }
    }

    private fun drawStickSceneFrame(
        c: Canvas,
        w: Int,
        h: Int,
        scene: StickScene,
        t: Float,
        caption: String,
        whiteStroke: Paint,
        whiteFill: Paint,
        accentStroke: Paint,
        accentFill: Paint,
        dimStroke: Paint,
        titlePaint: TextPaint,
        labelPaint: Paint,
        capPaint: TextPaint,
        capBg: Paint,
        isShorts: Boolean
    ) {
        c.drawColor(Color.BLACK)

        // ওপরের মিনিমালিস্ট টাইটেল
        if (scene.topTitle.isNotBlank()) {
            val maxW = (w * 0.88f).toInt()
            val layout = StaticLayout.Builder.obtain(scene.topTitle, 0, scene.topTitle.length, titlePaint, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            c.save()
            c.translate((w - maxW) / 2f, if (isShorts) h * 0.11f else h * 0.08f)
            layout.draw(c)
            c.restore()
        }

        val cx = w * 0.5f
        val cy = if (isShorts) h * 0.46f else h * 0.48f
        val phase = (t * 4.0 * PI).toFloat()

        when (scene.type.uppercase()) {
            "PUSH_BOULDER" -> {
                // ঢালু পাহাড়ে পাথর ঠেলছে
                c.drawLine(w * 0.12f, cy + 160f, w * 0.88f, cy - 80f, whiteStroke)
                val bx = w * 0.36f + t * (w * 0.30f)
                val by = cy + 84f - t * 96f - 52f
                c.drawCircle(bx, by, 54f, whiteStroke)
                val ang = t * 8f
                c.drawLine(bx, by, bx + cos(ang) * 42f, by + sin(ang) * 42f, dimStroke)
                drawStickPerson(c, bx - 78f, by + 18f, 1.0f, phase, lean = 26f, armsForward = true, stroke = whiteStroke, fill = whiteFill)
            }
            "SCALE_BALANCE" -> {
                // দাঁড়িপাল্লা ওঠানামা
                val tilt = sin(t * PI).toFloat() * 0.32f
                c.drawLine(cx, cy - 80f, cx, cy + 130f, whiteStroke)
                c.drawLine(cx - 90f, cy + 130f, cx + 90f, cy + 130f, whiteStroke)
                val lx = cx - cos(tilt) * 180f
                val ly = cy - 60f - sin(tilt) * 180f
                val rx = cx + cos(tilt) * 180f
                val ry = cy - 60f + sin(tilt) * 180f
                c.drawLine(lx, ly, rx, ry, whiteStroke)
                c.drawArc(RectF(lx - 55f, ly + 25f, lx + 55f, ly + 85f), 0f, 180f, false, whiteStroke)
                c.drawArc(RectF(rx - 55f, ry + 25f, rx + 55f, ry + 85f), 0f, 180f, false, accentStroke)
                if (scene.leftLabel.isNotBlank()) c.drawText(scene.leftLabel.take(16), lx, ly - 24f, labelPaint)
                if (scene.rightLabel.isNotBlank()) c.drawText(scene.rightLabel.take(16), rx, ry - 24f, labelPaint)
            }
            "BATTERY_CHARGE" -> {
                // ব্যাটারি চার্জ হচ্ছে + স্টিক-ফিগার উল্লাস করছে
                val bw = 180f
                val bh = 270f
                val rect = RectF(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
                c.drawRoundRect(rect, 22f, 22f, whiteStroke)
                c.drawRect(cx - 42f, rect.top - 24f, cx + 42f, rect.top, whiteFill)
                val fillH = (bh - 28f) * (0.15f + 0.85f * t)
                c.drawRoundRect(RectF(rect.left + 14f, rect.bottom - 14f - fillH, rect.right - 14f, rect.bottom - 14f), 12f, 12f, accentFill)
                drawStickPerson(c, cx + 170f, cy + 40f, 0.85f, phase, armsUp = t > 0.6f, stroke = whiteStroke, fill = whiteFill)
            }
            "VS_COMPARE" -> {
                // স্প্লিট-স্ক্রিন তুলনা (বামে অলস, ডানে পরিশ্রমী)
                c.drawLine(cx, cy - 170f, cx, cy + 170f, dimStroke)
                val lx = w * 0.27f
                val rx = w * 0.73f
                // বামে: ঝুঁকে ফোন দেখছে
                drawStickPerson(c, lx, cy + 20f, 0.95f, 0f, lean = 18f, stroke = dimStroke, fill = whiteFill)
                c.drawRect(lx + 38f, cy + 8f, lx + 56f, cy + 36f, whiteStroke)
                // ডানে: অ্যাক্টিভ হাঁটা/কাজ
                drawStickPerson(c, rx, cy + 20f, 0.95f, phase * 1.3f, armsUp = sin(phase) > 0.3f, stroke = accentStroke, fill = accentFill)
                c.drawText(scene.leftLabel.ifBlank { "LAZY" }.take(14), lx, cy + 185f, labelPaint)
                c.drawText(scene.rightLabel.ifBlank { "FOCUSED" }.take(14), rx, cy + 185f, labelPaint)
            }
            "LIGHTBULB_IDEA" -> {
                // মাথায় লাইটবাল্ব জ্বলে ওঠা
                drawStickPerson(c, cx, cy + 60f, 1.1f, phase * 0.5f, armsUp = t > 0.45f, stroke = whiteStroke, fill = whiteFill)
                val bx = cx
                val by = cy - 125f
                c.drawCircle(bx, by, 38f, if (t > 0.4f) accentStroke else whiteStroke)
                c.drawRect(bx - 16f, by + 36f, bx + 16f, by + 54f, whiteFill)
                if (t > 0.4f) {
                    val rayLen = 22f + sin(phase * 2f) * 10f
                    for (k in 0 until 8) {
                        val a = (k * PI / 4.0).toFloat()
                        c.drawLine(bx + cos(a) * 52f, by + sin(a) * 52f, bx + cos(a) * (52f + rayLen), by + sin(a) * (52f + rayLen), accentStroke)
                    }
                }
            }
            "CLOCK_TIME" -> {
                // ঘড়ির কাঁটা ঘুরছে + স্টিক-ফিগার দৌড়াচ্ছে
                val clockX = cx - 95f
                val clockY = cy - 30f
                c.drawCircle(clockX, clockY, 88f, whiteStroke)
                val minA = (t * 6.0 * PI - PI / 2.0).toFloat()
                val hrA = (t * 1.2 * PI - PI / 2.0).toFloat()
                c.drawLine(clockX, clockY, clockX + cos(minA) * 66f, clockY + sin(minA) * 66f, accentStroke)
                c.drawLine(clockX, clockY, clockX + cos(hrA) * 42f, clockY + sin(hrA) * 42f, whiteStroke)
                val runX = cx + 40f + t * 130f
                drawStickPerson(c, runX, cy + 35f, 0.95f, phase * 1.8f, lean = 16f, stroke = whiteStroke, fill = whiteFill)
            }
            "CROWN_WIN" -> {
                // পডিয়ামে দাঁড়িয়ে জয় + মুকুট নেমে আসা
                c.drawRect(cx - 95f, cy + 125f, cx + 95f, cy + 195f, whiteStroke)
                drawStickPerson(c, cx, cy + 10f, 1.05f, phase * 0.6f, armsUp = true, stroke = whiteStroke, fill = whiteFill)
                val crownY = cy - 190f + (t.coerceAtMost(0.6f) / 0.6f) * 72f
                c.drawLine(cx - 34f, crownY, cx - 22f, crownY - 34f, accentStroke)
                c.drawLine(cx - 22f, crownY - 34f, cx, crownY - 12f, accentStroke)
                c.drawLine(cx, crownY - 12f, cx + 22f, crownY - 34f, accentStroke)
                c.drawLine(cx + 22f, crownY - 34f, cx + 34f, crownY, accentStroke)
                c.drawLine(cx - 34f, crownY, cx + 34f, crownY, accentStroke)
            }
            else -> {
                // WALK_CLIMB: সিঁড়ি বেয়ে ওপরে উঠছে
                val steps = 5
                val startX = w * 0.16f
                val startY = cy + 150f
                val stepW = (w * 0.68f) / steps
                val stepH = 48f
                for (i in 0 until steps) {
                    val sx = startX + i * stepW
                    val sy = startY - i * stepH
                    c.drawLine(sx, sy, sx + stepW, sy, whiteStroke)
                    c.drawLine(sx + stepW, sy, sx + stepW, sy - stepH, whiteStroke)
                }
                val px = startX + 35f + t * (w * 0.56f)
                val py = startY - 95f - t * (steps * stepH * 0.82f)
                drawStickPerson(c, px, py, 0.92f, phase * 1.5f, lean = 10f, stroke = accentStroke, fill = accentFill)
            }
        }

        // নিচের হলুদ বোল্ড ক্যাপশন
        if (caption.isNotBlank()) {
            val maxW = (w * 0.86f).toInt()
            val layout = StaticLayout.Builder.obtain(caption, 0, caption.length, capPaint, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(6f, 1.0f)
                .build()
            val padX = 28f
            val padY = 18f
            val boxTop = if (isShorts) h * 0.72f else h * 0.77f
            val boxLeft = (w - maxW) / 2f - padX
            val boxRight = (w + maxW) / 2f + padX
            val boxBottom = boxTop + layout.height + padY * 2

            c.drawRoundRect(RectF(boxLeft, boxTop, boxRight, boxBottom), 22f, 22f, capBg)
            c.save()
            c.translate((w - maxW) / 2f, boxTop + padY)
            layout.draw(c)
            c.restore()
        }
    }

    private fun drawStickPerson(
        c: Canvas,
        x: Float,
        y: Float,
        scale: Float,
        phase: Float,
        lean: Float = 0f,
        armsUp: Boolean = false,
        armsForward: Boolean = false,
        stroke: Paint,
        fill: Paint
    ) {
        val headR = 26f * scale
        val bodyH = 74f * scale
        val limb = 56f * scale
        val headX = x + lean * scale
        val headY = y - bodyH - headR
        val neckX = x + lean * 0.7f * scale
        val neckY = y - bodyH

        // মাথা ও শরীর
        c.drawCircle(headX, headY, headR, stroke)
        c.drawLine(neckX, neckY, x, y, stroke)

        val swing = sin(phase) * 32f * scale
        // হাত
        when {
            armsUp -> {
                c.drawLine(neckX, neckY + 12f * scale, neckX - 42f * scale, neckY - 38f * scale, stroke)
                c.drawLine(neckX, neckY + 12f * scale, neckX + 42f * scale, neckY - 38f * scale, stroke)
            }
            armsForward -> {
                c.drawLine(neckX, neckY + 14f * scale, neckX + 54f * scale, neckY + 4f * scale, stroke)
                c.drawLine(neckX, neckY + 14f * scale, neckX + 48f * scale, neckY + 26f * scale, stroke)
            }
            else -> {
                c.drawLine(neckX, neckY + 14f * scale, neckX - 24f * scale + swing, neckY + limb, stroke)
                c.drawLine(neckX, neckY + 14f * scale, neckX + 24f * scale - swing, neckY + limb, stroke)
            }
        }
        // পা (হাঁটার অ্যানিমেশন)
        c.drawLine(x, y, x - 18f * scale - swing, y + limb + 14f * scale, stroke)
        c.drawLine(x, y, x + 18f * scale + swing, y + limb + 14f * scale, stroke)
    }

    private fun splitCaptions(text: String): List<String> {
        val words = text.replace("\n", " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val chunks = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val end = minOf(i + 6, words.size)
            chunks.add(words.subList(i, end).joinToString(" "))
            i = end
        }
        return chunks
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