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

object VideoMakerHelper {

    fun createMp4(
        ctx: Context,
        bitmaps: List<Bitmap>,
        pcmAudio: ByteArray?,
        captionText: String,
        isShorts: Boolean,
        fileNameBase: String,
        sampleRate: Int = 24000,
        channelCount: Int = 1,
        onProgress: ((Int, String, Int) -> Unit)? = null
    ): String {
        if (bitmaps.isEmpty()) return ""

        val width = if (isShorts) 720 else 1280
        val height = if (isShorts) 1280 else 720
        val fps = 15
        val safeRate = if (sampleRate in 8000..48000) sampleRate else 24000
        val safeChannels = if (channelCount in 1..2) channelCount else 1
        val bytesPerSec = safeRate * safeChannels * 2.0

        val audioDurationSec = if (pcmAudio != null && pcmAudio.size > 1000) {
            (pcmAudio.size / bytesPerSec).coerceAtLeast(4.0)
        } else {
            (bitmaps.size * 4.5).coerceAtLeast(12.0)
        }
        val totalFrames = (audioDurationSec * fps).toInt().coerceIn(fps * 4, fps * 180)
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
                setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000)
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

            // ১) অডিও এনকোড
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

            // ২) ভিডিও ফ্রেম (ডাইনামিক কার্টুন মোশন + স্মুথ ফেড + হলুদ ক্যাপশন)
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FFE600")
                textSize = if (isShorts) 42f else 46f
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
            }
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC000000")
            }
            val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG)

            val framesPerScene = (totalFrames.toFloat() / bitmaps.size).coerceAtLeast(1f)
            for (f in 0 until totalFrames) {
                val sceneIdx = (f / framesPerScene).toInt().coerceIn(0, bitmaps.size - 1)
                val localProgress = ((f - sceneIdx * framesPerScene) / framesPerScene).coerceIn(0f, 1f)
                val bmp = bitmaps[sceneIdx]
                val prevBmp = if (sceneIdx > 0) bitmaps[sceneIdx - 1] else null

                val capIdx = if (captionChunks.isNotEmpty()) {
                    ((f.toFloat() / totalFrames) * captionChunks.size).toInt().coerceIn(0, captionChunks.size - 1)
                } else -1
                val activeCap = if (capIdx >= 0) captionChunks[capIdx] else ""

                val canvas = inputSurface.lockCanvas(null)
                try {
                    drawFrame(
                        canvas, bmp, prevBmp, width, height, sceneIdx,
                        localProgress, activeCap, textPaint, bgPaint, fadePaint, isShorts
                    )
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainVideo(false)

                if (f % (fps * 3) == 0) {
                    val p = 88 + ((f * 10) / totalFrames)
                    onProgress?.invoke(p.coerceAtMost(98), "প্রো-কার্টুন MP4 বানাচ্ছি...", 4)
                }
            }
            drainVideo(true)

            if (muxerStarted) {
                m.stop()
            }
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

    private fun drawScaledScene(
        canvas: Canvas,
        bmp: Bitmap,
        w: Int,
        h: Int,
        sceneIdx: Int,
        progress: Float,
        paint: Paint?
    ) {
        val baseScale = maxOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val zoom: Float
        var panX = 0f
        when (sceneIdx % 4) {
            0 -> zoom = 1.0f + (0.12f * progress)
            1 -> zoom = 1.12f - (0.10f * progress)
            2 -> {
                zoom = 1.12f
                panX = (-0.04f + 0.08f * progress) * w
            }
            else -> {
                zoom = 1.12f
                panX = (0.04f - 0.08f * progress) * w
            }
        }
        val scale = baseScale * zoom
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (w - dw) / 2f + panX
        val top = (h - dh) / 2f
        canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), paint)
    }

    private fun drawFrame(
        canvas: Canvas,
        bmp: Bitmap,
        prevBmp: Bitmap?,
        w: Int,
        h: Int,
        sceneIdx: Int,
        progress: Float,
        caption: String,
        textPaint: TextPaint,
        bgPaint: Paint,
        fadePaint: Paint,
        isShorts: Boolean
    ) {
        canvas.drawColor(Color.BLACK)

        if (prevBmp != null && progress < 0.14f) {
            drawScaledScene(canvas, prevBmp, w, h, sceneIdx - 1, 1.0f, null)
            fadePaint.alpha = ((progress / 0.14f) * 255f).toInt().coerceIn(0, 255)
            drawScaledScene(canvas, bmp, w, h, sceneIdx, progress, fadePaint)
        } else {
            drawScaledScene(canvas, bmp, w, h, sceneIdx, progress, null)
        }

        if (caption.isNotBlank()) {
            val maxW = (w * 0.86f).toInt()
            val layout = StaticLayout.Builder.obtain(caption, 0, caption.length, textPaint, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(6f, 1.0f)
                .build()
            val padX = 28f
            val padY = 18f
            val boxTop = if (isShorts) h * 0.70f else h * 0.76f
            val boxLeft = (w - maxW) / 2f - padX
            val boxRight = (w + maxW) / 2f + padX
            val boxBottom = boxTop + layout.height + padY * 2

            canvas.drawRoundRect(RectF(boxLeft, boxTop, boxRight, boxBottom), 24f, 24f, bgPaint)
            canvas.save()
            canvas.translate((w - maxW) / 2f, boxTop + padY)
            layout.draw(canvas)
            canvas.restore()
        }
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