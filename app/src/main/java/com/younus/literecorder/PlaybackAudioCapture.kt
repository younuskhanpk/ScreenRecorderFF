package com.younus.literecorder

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioPlaybackCaptureConfiguration
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures eligible app playback on Android 10+ and encodes it to an AAC MP4 audio track.
 * Android/game capture policies may prevent some audio from being captured.
 */
class PlaybackAudioCapture(
    projection: MediaProjection,
    private val outputFile: File
) {
    companion object {
        private const val SAMPLE_RATE = 44100
        private const val CHANNELS = 2
    }

    private val stopping = AtomicBoolean(false)
    private val audioRecord: AudioRecord
    private val encoder: MediaCodec
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var worker: Thread? = null
    private var muxerStarted = false
    private var audioTrackIndex = -1

    @Volatile
    var hasAudioSamples: Boolean = false
        private set

    @Volatile
    var failure: String? = null
        private set

    init {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        require(minBuffer > 0) { "Device audio capture is not supported on this phone." }

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .build()

        audioRecord = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer * 2, 16384))
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()

        check(audioRecord.state == AudioRecord.STATE_INITIALIZED) {
            "Could not initialize game-audio capture."
        }

        outputFile.parentFile?.mkdirs()
        muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val codecFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            SAMPLE_RATE,
            CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }

        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(codecFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
    }

    fun start() {
        audioRecord.startRecording()
        check(audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            "Game-audio capture did not start."
        }
        worker = Thread { captureLoop() }.apply {
            name = "ClutchRecGameAudio"
            start()
        }
    }

    fun stop() {
        stopping.set(true)
        try { if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) audioRecord.stop() } catch (_: Exception) {}
        try { worker?.join(2500L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        try { audioRecord.release() } catch (_: Exception) {}
        try { encoder.stop() } catch (_: Exception) {}
        try { encoder.release() } catch (_: Exception) {}
        try { if (muxerStarted) muxer.stop() } catch (_: Exception) {}
        try { muxer.release() } catch (_: Exception) {}
    }

    private fun captureLoop() {
        val pcm = ByteArray(8192)
        var totalFrames = 0L
        try {
            while (!stopping.get()) {
                val read = audioRecord.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    val inputIndex = encoder.dequeueInputBuffer(10000L)
                    if (inputIndex >= 0) {
                        val input = encoder.getInputBuffer(inputIndex)
                        if (input != null) {
                            input.clear()
                            val accepted = minOf(read, input.remaining())
                            input.put(pcm, 0, accepted)
                            val presentationTimeUs =
                                totalFrames * 1_000_000L / SAMPLE_RATE
                            encoder.queueInputBuffer(inputIndex, 0, accepted, presentationTimeUs, 0)
                            totalFrames += accepted / (CHANNELS * 2)
                        } else {
                            encoder.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
                        }
                    }
                } else if (read < 0 && !stopping.get()) {
                    failure = "Game-audio stream became unavailable."
                    break
                }
                drainEncoder(false)
            }
        } catch (e: Exception) {
            failure = e.localizedMessage ?: "Game-audio capture failed."
        } finally {
            try {
                val inputIndex = encoder.dequeueInputBuffer(10000L)
                if (inputIndex >= 0) {
                    val presentationTimeUs = totalFrames * 1_000_000L / SAMPLE_RATE
                    encoder.queueInputBuffer(
                        inputIndex, 0, 0, presentationTimeUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    drainEncoder(true)
                }
            } catch (e: Exception) {
                if (failure == null) failure = e.localizedMessage
            }
        }
    }

    private fun drainEncoder(waitForEnd: Boolean) {
        var attempts = 0
        while (attempts < if (waitForEnd) 50 else 8) {
            val outputIndex = encoder.dequeueOutputBuffer(info, if (waitForEnd) 10000L else 0L)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!waitForEnd) return
                    attempts++
                }
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        audioTrackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                outputIndex >= 0 -> {
                    val output = encoder.getOutputBuffer(outputIndex)
                    if (info.size > 0 && output != null && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        output.position(info.offset)
                        output.limit(info.offset + info.size)
                        muxer.writeSampleData(audioTrackIndex, output, info)
                        hasAudioSamples = true
                    }
                    val end = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(outputIndex, false)
                    if (end) return
                }
                else -> return
            }
        }
    }
}
