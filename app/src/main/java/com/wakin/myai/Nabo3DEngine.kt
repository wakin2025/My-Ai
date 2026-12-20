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
import kotlin.math.max
import kotlin.math.sin

object Nabo3DEngine {

    data class Vec3(val x: Float, val y: Float, val z: Float)

    data class CharacterRig(
        val name: String,
        val pos: Vec3,
        val yawDeg: Float = 0f,
        val action: String = "WALK", // IDLE, WALK, RUN, JUMP, WAVE, CHEER, TALK
        val expression: String = "HAPPY", // HAPPY, ANGRY, SHOCKED, LAUGH
        val isSpeaking: Boolean = false,
        val shirtColor: Int = Color.parseColor("#2563EB"),
        val pantsColor: Int = Color.parseColor("#1E293B"),
        val skinColor: Int = Color.parseColor("#FACC15"),
        val hatColor: Int = Color.parseColor("#EF4444"),
        val accentColor: Int = Color.parseColor("#FFE600")
    )

    data class Prop3D(
        val kind: String, // TREE, MOUNTAIN, BLOCK, TOWER
        val pos: Vec3,
        val scale: Float = 1f,
        val color: Int = Color.parseColor("#16A34A")
    )

    data class Camera3D(
        val target: Vec3 = Vec3(0f, 1.2f, 0f),
        val distance: Float = 9.5f,
        val yawDeg: Float = 28f,
        val pitchDeg: Float = 16f,
        val fov: Float = 620f
    )

    data class Scene3D(
        val title: String,
        val durationSec: Float = 5.5f,
        val skyTop: Int = Color.parseColor("#0EA5E9"),
        val skyBottom: Int = Color.parseColor("#E0F2FE"),
        val groundTop: Int = Color.parseColor("#166534"),
        val groundBottom: Int = Color.parseColor("#14532D"),
        val cameraStart: Camera3D = Camera3D(yawDeg = -25f, pitchDeg = 16f, distance = 10.5f),
        val cameraEnd: Camera3D = Camera3D(yawDeg = 25f, pitchDeg = 18f, distance = 8.2f),
        val characters: List<CharacterRig>,
        val props: List<Prop3D> = propsForTheme("FOREST")
    )

    fun propsForTheme(theme: String): List<Prop3D> = when (theme.uppercase()) {
        "CITY" -> listOf(
            Prop3D("TOWER", Vec3(-6.5f, 0f, -8f), 1.6f, Color.parseColor("#475569")),
            Prop3D("TOWER", Vec3(0f, 0f, -11f), 2.1f, Color.parseColor("#334155")),
            Prop3D("TOWER", Vec3(6.8f, 0f, -7.5f), 1.4f, Color.parseColor("#64748B")),
            Prop3D("BLOCK", Vec3(-3.2f, 0.35f, 2.5f), 0.9f, Color.parseColor("#F59E0B"))
        )
        "MOUNTAIN" -> listOf(
            Prop3D("MOUNTAIN", Vec3(-9.5f, 0f, -12f), 3.8f, Color.parseColor("#475569")),
            Prop3D("MOUNTAIN", Vec3(0f, 0f, -15f), 4.6f, Color.parseColor("#1E293B")),
            Prop3D("MOUNTAIN", Vec3(8.5f, 0f, -11f), 3.5f, Color.parseColor("#64748B")),
            Prop3D("TREE", Vec3(-4.2f, 0f, -2.5f), 0.95f, Color.parseColor("#15803D"))
        )
        "ARENA" -> listOf(
            Prop3D("BLOCK", Vec3(-5.5f, 0.4f, -4f), 1.4f, Color.parseColor("#DC2626")),
            Prop3D("BLOCK", Vec3(5.5f, 0.4f, -4f), 1.4f, Color.parseColor("#2563EB")),
            Prop3D("BLOCK", Vec3(0f, 0.5f, -7.5f), 2.0f, Color.parseColor("#F59E0B"))
        )
        else -> listOf(
            Prop3D("TREE", Vec3(-4.5f, 0f, -3.5f), 1.15f, Color.parseColor("#15803D")),
            Prop3D("TREE", Vec3(4.8f, 0f, -2.5f), 1.3f, Color.parseColor("#16A34A")),
            Prop3D("TREE", Vec3(-2.5f, 0f, 4.2f), 0.9f, Color.parseColor("#22C55E")),
            Prop3D("MOUNTAIN", Vec3(-8.5f, 0f, -13f), 3.4f, Color.parseColor("#475569")),
            Prop3D("BLOCK", Vec3(0f, 0.35f, -5.5f), 1.2f, Color.parseColor("#F59E0B"))
        )
    }

    fun renderMp4(
        ctx: Context,
        scenes: List<Scene3D>,
        pcmAudio: ByteArray?,
        captionText: String,
        isShorts: Boolean,
        fileNameBase: String,
        sampleRate: Int = 24000,
        channelCount: Int = 1,
        onProgress: ((Int, String, Int) -> Unit)? = null
    ): String {
        val safeScenes = if (scenes.isNotEmpty()) scenes else defaultStoryScenes()

        val width = if (isShorts) 720 else 1280
        val height = if (isShorts) 1280 else 720
        val fps = 24
        val safeRate = if (sampleRate in 8000..48000) sampleRate else 24000
        val safeChannels = if (channelCount in 1..2) channelCount else 1
        val bytesPerSec = safeRate * safeChannels * 2.0

        val totalSceneSec = safeScenes.sumOf { it.durationSec.toDouble() }.coerceAtLeast(10.0)
        val audioSec = if (pcmAudio != null && pcmAudio.size > 1000) {
            max(totalSceneSec, pcmAudio.size / bytesPerSec)
        } else {
            totalSceneSec
        }
        val totalFrames = (audioSec * fps).toInt().coerceIn(fps * 6, fps * 180)
        val captionChunks = splitCaptions(captionText)

        val tempFile = File(ctx.cacheDir, "${fileNameBase}_3d_v2.mp4")
        if (tempFile.exists()) tempFile.delete()

        var videoCodec: MediaCodec? = null
        var audioCodec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_800_000)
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

            val framesPerScene = (totalFrames.toFloat() / safeScenes.size).coerceAtLeast(1f)
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = if (isShorts) 42f else 48f
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(8f, 0f, 3f, Color.parseColor("#CC000000"))
            }
            val capPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE600")
                textSize = if (isShorts) 38f else 42f
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
            }
            val capBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC0F172A")
            }

            for (f in 0 until totalFrames) {
                val sceneIdx = (f / framesPerScene).toInt().coerceIn(0, safeScenes.size - 1)
                val localT = ((f - sceneIdx * framesPerScene) / framesPerScene).coerceIn(0f, 1f)
                val scene = safeScenes[sceneIdx]

                val cap = if (captionChunks.isNotEmpty()) {
                    val ci = ((f.toFloat() / totalFrames) * captionChunks.size).toInt().coerceIn(0, captionChunks.size - 1)
                    captionChunks[ci]
                } else ""

                val canvas = inputSurface.lockCanvas(null)
                try {
                    draw3DScene(canvas, width, height, scene, localT, f.toFloat() / fps, titlePaint, capPaint, capBg, isShorts, cap)
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainVideo(false)

                if (f % (fps * 2) == 0) {
                    val pct = 45 + ((f * 53) / totalFrames)
                    onProgress?.invoke(pct.coerceAtMost(98), "Nabo 3D v2 রেন্ডার করছে...", 6)
                }
            }
            drainVideo(true)

            if (muxerStarted) m.stop()
            m.release()
            muxer = null

            return saveVideoToGallery(ctx, tempFile, "${fileNameBase}_3D.mp4")
        } catch (_: Exception) {
            return ""
        } finally {
            try { videoCodec?.stop(); videoCodec?.release() } catch (_: Exception) {}
            try { audioCodec?.stop(); audioCodec?.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
            try { tempFile.delete() } catch (_: Exception) {}
        }
    }

    private fun draw3DScene(
        c: Canvas,
        w: Int,
        h: Int,
        scene: Scene3D,
        t: Float,
        timeSec: Float,
        titlePaint: TextPaint,
        capPaint: TextPaint,
        capBg: Paint,
        isShorts: Boolean,
        caption: String
    ) {
        val skyPaint = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h * 0.65f, scene.skyTop, scene.skyBottom, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), skyPaint)

        // সূর্য / গ্লো
        val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#66FEF08A") }
        c.drawCircle(w * 0.82f, h * 0.16f, if (isShorts) 72f else 92f, sun)

        val cam = lerpCamera(scene.cameraStart, scene.cameraEnd, t)
        val horizonY = h * (if (isShorts) 0.44f else 0.48f)

        val groundPaint = Paint().apply {
            shader = LinearGradient(0f, horizonY, 0f, h.toFloat(), scene.groundTop, scene.groundBottom, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, horizonY, w.toFloat(), h.toFloat(), groundPaint)

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38FFFFFF")
            strokeWidth = 2f
        }
        for (g in -12..12 step 2) {
            val p1 = project(Vec3(g.toFloat(), 0f, -18f), cam, w, h)
            val p2 = project(Vec3(g.toFloat(), 0f, 12f), cam, w, h)
            if (p1 != null && p2 != null) c.drawLine(p1.first, p1.second, p2.first, p2.second, gridPaint)
        }

        data class DrawItem(val depth: Float, val draw: () -> Unit)
        val items = ArrayList<DrawItem>()

        for (prop in scene.props) {
            val d = cameraDepth(prop.pos, cam)
            items.add(DrawItem(d) { drawProp3D(c, prop, cam, w, h) })
        }

        for ((idx, rig) in scene.characters.withIndex()) {
            val moved = rig.copy(
                pos = when (rig.action.uppercase()) {
                    "WALK" -> Vec3(rig.pos.x + (t - 0.5f) * 2.8f, rig.pos.y, rig.pos.z)
                    "RUN" -> Vec3(rig.pos.x + (t - 0.5f) * 5.6f, rig.pos.y, rig.pos.z)
                    "JUMP" -> Vec3(rig.pos.x, rig.pos.y + abs(sin(t * PI * 2.0)).toFloat() * 1.4f, rig.pos.z)
                    else -> rig.pos
                }
            )
            val d = cameraDepth(moved.pos, cam)
            items.add(DrawItem(d) { drawRobloxCharacter3D(c, moved, cam, w, h, timeSec + idx * 1.3f) })
        }

        items.sortByDescending { it.depth }
        for (item in items) item.draw()

        if (scene.title.isNotBlank()) {
            val maxW = (w * 0.88f).toInt()
            val layout = StaticLayout.Builder.obtain(scene.title, 0, scene.title.length, titlePaint, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            c.save()
            c.translate((w - maxW) / 2f, if (isShorts) h * 0.08f else h * 0.05f)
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

    private fun drawProp3D(c: Canvas, prop: Prop3D, cam: Camera3D, w: Int, h: Int) {
        when (prop.kind.uppercase()) {
            "TOWER" -> {
                drawBox3D(c, Vec3(prop.pos.x, prop.pos.y + 2.2f * prop.scale, prop.pos.z), Vec3(2.2f * prop.scale, 4.4f * prop.scale, 2.2f * prop.scale), cam, w, h, prop.color)
            }
            "MOUNTAIN" -> {
                val baseL = project(Vec3(prop.pos.x - 2.6f * prop.scale, 0f, prop.pos.z), cam, w, h) ?: return
                val baseR = project(Vec3(prop.pos.x + 2.6f * prop.scale, 0f, prop.pos.z), cam, w, h) ?: return
                val peak = project(Vec3(prop.pos.x, 2.5f * prop.scale, prop.pos.z), cam, w, h) ?: return
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = prop.color }
                val path = Path().apply {
                    moveTo(baseL.first, baseL.second)
                    lineTo(peak.first, peak.second)
                    lineTo(baseR.first, baseR.second)
                    close()
                }
                c.drawPath(path, p)
            }
            "TREE" -> {
                val b = project(prop.pos, cam, w, h) ?: return
                val t = project(Vec3(prop.pos.x, prop.pos.y + 1.5f * prop.scale, prop.pos.z), cam, w, h) ?: return
                val crown = project(Vec3(prop.pos.x, prop.pos.y + 2.4f * prop.scale, prop.pos.z), cam, w, h) ?: return
                val trunk = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#78350F")
                    strokeWidth = max(6f, 18f * prop.scale)
                    strokeCap = Paint.Cap.ROUND
                }
                c.drawLine(b.first, b.second, t.first, t.second, trunk)
                val leaf = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = prop.color }
                c.drawCircle(crown.first, crown.second, max(16f, 44f * prop.scale), leaf)
            }
            else -> {
                drawBox3D(c, prop.pos, Vec3(0.8f * prop.scale, 0.8f * prop.scale, 0.8f * prop.scale), cam, w, h, prop.color)
            }
        }
    }

    private fun drawRobloxCharacter3D(
        c: Canvas,
        rig: CharacterRig,
        cam: Camera3D,
        w: Int,
        h: Int,
        t: Float
    ) {
        val yawRad = (rig.yawDeg * PI / 180.0).toFloat()
        val swing = when (rig.action.uppercase()) {
            "RUN" -> sin(t * 14f) * 0.9f
            "WALK" -> sin(t * 8f) * 0.6f
            "CHEER" -> sin(t * 10f) * 0.35f
            else -> sin(t * 2.5f) * 0.08f
        }

        val sh = project(Vec3(rig.pos.x, 0.02f, rig.pos.z), cam, w, h)
        if (sh != null) {
            val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55000000") }
            c.drawOval(sh.first - 36f, sh.second - 10f, sh.first + 36f, sh.second + 10f, sp)
        }

        fun worldOffset(lx: Float, ly: Float, lz: Float): Vec3 {
            val rx = lx * cos(yawRad) - lz * sin(yawRad)
            val rz = lx * sin(yawRad) + lz * cos(yawRad)
            return Vec3(rig.pos.x + rx, rig.pos.y + ly, rig.pos.z + rz)
        }

        val legSwingL = swing
        val legSwingR = -swing
        val armSwingL = if (rig.action.uppercase() == "CHEER") 2.6f else -swing * 0.9f
        val armSwingR = if (rig.action.uppercase() == "WAVE" || rig.isSpeaking) 2.2f + sin(t * 11f) * 0.45f else swing * 0.9f

        // পা
        drawBox3D(c, worldOffset(-0.26f, 0.45f, sin(legSwingL) * 0.35f), Vec3(0.42f, 0.9f, 0.42f), cam, w, h, rig.pantsColor)
        drawBox3D(c, worldOffset(0.26f, 0.45f, sin(legSwingR) * 0.35f), Vec3(0.42f, 0.9f, 0.42f), cam, w, h, rig.pantsColor)

        // শরীর
        drawBox3D(c, worldOffset(0f, 1.45f, 0f), Vec3(1.05f, 1.1f, 0.58f), cam, w, h, rig.shirtColor)

        // হাত
        val armLY = if (rig.action.uppercase() == "CHEER") 2.15f else 1.45f
        val armRY = if (rig.action.uppercase() == "WAVE") 2.15f else 1.45f
        drawBox3D(c, worldOffset(-0.78f, armLY, sin(armSwingL) * 0.35f), Vec3(0.38f, 0.95f, 0.38f), cam, w, h, rig.skinColor)
        drawBox3D(c, worldOffset(0.78f, armRY, sin(armSwingR) * 0.35f), Vec3(0.38f, 0.95f, 0.38f), cam, w, h, rig.skinColor)

        // মাথা + হ্যাট
        drawBox3D(c, worldOffset(0f, 2.45f, 0f), Vec3(0.85f, 0.85f, 0.85f), cam, w, h, rig.skinColor)
        drawBox3D(c, worldOffset(0f, 2.98f, 0f), Vec3(0.92f, 0.24f, 0.92f), cam, w, h, rig.hatColor)

        // চোখ ও ভ্রু (Expression)
        val eyeL = project(worldOffset(-0.20f, 2.54f, 0.44f), cam, w, h)
        val eyeR = project(worldOffset(0.20f, 2.54f, 0.44f), cam, w, h)
        val mouth = project(worldOffset(0f, 2.24f, 0.44f), cam, w, h)
        if (eyeL != null && eyeR != null) {
            val isBlink = (t % 3.4f) > 3.28f
            val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#111827")
                strokeWidth = 4f
            }
            if (isBlink) {
                c.drawLine(eyeL.first - 6f, eyeL.second, eyeL.first + 6f, eyeL.second, eyePaint)
                c.drawLine(eyeR.first - 6f, eyeR.second, eyeR.first + 6f, eyeR.second, eyePaint)
            } else {
                val r = if (rig.expression.uppercase() == "SHOCKED") 8.5f else 5.8f
                c.drawCircle(eyeL.first, eyeL.second, r, eyePaint)
                c.drawCircle(eyeR.first, eyeR.second, r, eyePaint)
            }

            if (rig.expression.uppercase() == "ANGRY") {
                val brow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#111827")
                    strokeWidth = 5f
                    strokeCap = Paint.Cap.ROUND
                }
                c.drawLine(eyeL.first - 9f, eyeL.second - 13f, eyeL.first + 8f, eyeL.second - 7f, brow)
                c.drawLine(eyeR.first + 9f, eyeR.second - 13f, eyeR.first - 8f, eyeR.second - 7f, brow)
            }
        }

        // Lip-Sync মুখ
        if (mouth != null) {
            val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#450A0A") }
            val openAmt = if (rig.isSpeaking) (0.35f + 0.65f * abs(sin(t * 16f))) else 0.15f
            val mw = if (rig.expression.uppercase() == "LAUGH") 22f else 15f
            val mh = 5f + openAmt * 14f
            c.drawOval(RectF(mouth.first - mw, mouth.second - mh, mouth.first + mw, mouth.second + mh), mouthPaint)
        }
    }

    private fun drawBox3D(
        c: Canvas,
        center: Vec3,
        size: Vec3,
        cam: Camera3D,
        w: Int,
        h: Int,
        baseColor: Int
    ) {
        val hx = size.x * 0.5f
        val hy = size.y * 0.5f
        val hz = size.z * 0.5f
        val pts = listOf(
            Vec3(center.x - hx, center.y - hy, center.z + hz),
            Vec3(center.x + hx, center.y - hy, center.z + hz),
            Vec3(center.x + hx, center.y + hy, center.z + hz),
            Vec3(center.x - hx, center.y + hy, center.z + hz),
            Vec3(center.x - hx, center.y - hy, center.z - hz),
            Vec3(center.x + hx, center.y - hy, center.z - hz),
            Vec3(center.x + hx, center.y + hy, center.z - hz),
            Vec3(center.x - hx, center.y + hy, center.z - hz)
        ).map { project(it, cam, w, h) ?: return }

        fun quad(a: Int, b: Int, d: Int, e: Int, shade: Float) {
            val r = (Color.red(baseColor) * shade).toInt().coerceIn(0, 255)
            val g = (Color.green(baseColor) * shade).toInt().coerceIn(0, 255)
            val bl = (Color.blue(baseColor) * shade).toInt().coerceIn(0, 255)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(r, g, bl) }
            val path = Path().apply {
                moveTo(pts[a].first, pts[a].second)
                lineTo(pts[b].first, pts[b].second)
                lineTo(pts[d].first, pts[d].second)
                lineTo(pts[e].first, pts[e].second)
                close()
            }
            c.drawPath(path, p)
        }

        quad(4, 5, 6, 7, 1.15f)
        quad(0, 1, 2, 3, 1.0f)
        quad(1, 5, 6, 2, 0.78f)
    }

    private fun cameraDepth(p: Vec3, cam: Camera3D): Float {
        val yaw = (cam.yawDeg * PI / 180.0).toFloat()
        val dx = p.x - cam.target.x
        val dz = p.z - cam.target.z
        val rz = dx * sin(yaw) + dz * cos(yaw)
        return cam.distance + rz
    }

    private fun project(p: Vec3, cam: Camera3D, w: Int, h: Int): Pair<Float, Float>? {
        val yaw = (cam.yawDeg * PI / 180.0).toFloat()
        val pitch = (cam.pitchDeg * PI / 180.0).toFloat()

        val dx = p.x - cam.target.x
        val dy = p.y - cam.target.y
        val dz = p.z - cam.target.z

        val rx = dx * cos(yaw) - dz * sin(yaw)
        val rz1 = dx * sin(yaw) + dz * cos(yaw)

        val ry = dy * cos(pitch) - rz1 * sin(pitch)
        val rz2 = dy * sin(pitch) + rz1 * cos(pitch) + cam.distance

        if (rz2 <= 0.6f) return null
        val scale = cam.fov / rz2
        val sx = w * 0.5f + rx * scale
        val sy = h * 0.52f - ry * scale
        return sx to sy
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun lerpCamera(a: Camera3D, b: Camera3D, t: Float) = Camera3D(
        target = Vec3(lerp(a.target.x, b.target.x, t), lerp(a.target.y, b.target.y, t), lerp(a.target.z, b.target.z, t)),
        distance = lerp(a.distance, b.distance, t),
        yawDeg = lerp(a.yawDeg, b.yawDeg, t),
        pitchDeg = lerp(a.pitchDeg, b.pitchDeg, t),
        fov = lerp(a.fov, b.fov, t)
    )

    fun defaultStoryScenes(): List<Scene3D> = listOf(
        Scene3D(
            title = "Chapter 1: The Journey Begins",
            durationSec = 5f,
            characters = listOf(CharacterRig("Hero", Vec3(0f, 0f, 0f), action = "WALK", isSpeaking = true))
        ),
        Scene3D(
            title = "Chapter 2: Speed Up!",
            durationSec = 5f,
            characters = listOf(
                CharacterRig("Hero", Vec3(-1.2f, 0f, 0f), action = "RUN", expression = "SHOCKED", shirtColor = Color.parseColor("#EF4444")),
                CharacterRig("Buddy", Vec3(1.5f, 0f, -0.5f), action = "JUMP", expression = "LAUGH", isSpeaking = true, shirtColor = Color.parseColor("#10B981"))
            )
        ),
        Scene3D(
            title = "Chapter 3: Victory!",
            durationSec = 5f,
            characters = listOf(
                CharacterRig("Hero", Vec3(0f, 0f, 0f), action = "CHEER", expression = "HAPPY", isSpeaking = true, shirtColor = Color.parseColor("#F59E0B"))
            )
        )
    )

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