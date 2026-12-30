package com.aura.ai.speech

import android.content.Context
import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.aura.ai.diag.Timing
import com.aura.ai.voice.AudioEffects
import com.aura.ai.voice.AudioInput
import com.aura.ai.voice.Dsp
import com.aura.ai.voice.HumanSpeech
import com.aura.ai.voice.NoiseFloor
import com.aura.ai.voice.Vad
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.util.concurrent.Executors

/**
 * On-device speech recognition with sherpa-onnx, using a model from [LocalSpeechModels].
 * Audio is processed in memory only: it is never written to a file and never uploaded.
 * The microphone is captured with the same VAD helpers as the rest of the app; each speech
 * segment is decoded on a worker thread and the text goes back to the main thread.
 */
internal class LocalSpeechRecognitionProvider(
    private val context: Context,
    private val model: LocalModel,
    private val callbacks: RecognitionCallbacks,
    private val silenceMs: Long = FinalPolicy.DEFAULT_END_OF_SPEECH_MS,
) : SpeechRecognitionProvider {
    override val name = "on-device ${model.title}"
    override val isLocal = true
    override var language: String = ""
    override var bias: List<String> = emptyList()
    override var pushToTalk: Boolean = false

    @Volatile private var running = false
    @Volatile private var closed = false
    @Volatile private var pttDown = false
    @Volatile private var lastReadAt = 0L

    override var isListening: Boolean = false
        private set

    private companion object {
        const val SAMPLE_RATE = AudioInput.SAMPLE_RATE
        const val CHUNK = AudioInput.CHUNK
        const val MAX_SPEECH_MS = 15_000
        const val MAX_PTT_MS = 15_000
        const val PRE_ROLL_CHUNKS = 4
        const val STALL_MS = 12_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private val decoder = Executors.newSingleThreadExecutor { r -> Thread(r, "aura-local-stt") }
    @Volatile private var generation = 0
    @Volatile private var captureThread: Thread? = null
    @Volatile private var record: AudioRecord? = null
    private var offlineRecognizer: OfflineRecognizer? = null
    private var onlineRecognizer: OnlineRecognizer? = null

    override fun start() {
        if (closed || running) return
        if (!LocalSpeechModels.isInstalled(context, model)) {
            callbacks.onFailure(RecognitionFailure.MODEL_MISSING)
            return
        }
        if (!AudioInput.hasPermission(context)) {
            callbacks.onFailure(RecognitionFailure.PERMISSION)
            return
        }
        running = true
        generation++
        val gen = generation
        decoder.execute {
            try {
                loadEngine()
            } catch (e: Throwable) {
                main.post {
                    if (gen == generation && !closed) {
                        running = false
                        callbacks.onFailure(RecognitionFailure.MODEL_MISSING, e.message ?: "cannot load model")
                    }
                }
                return@execute
            }
            main.post {
                if (gen == generation && running && !closed) startCapture(gen)
            }
        }
    }

    override fun pushDown() {
        if (closed || !pushToTalk) return
        pttDown = true
    }

    override fun pushUp() {
        if (!pushToTalk) return
        pttDown = false
    }

    override fun checkAlive() {
        if (closed || running == false) return
        val active = !pushToTalk || pttDown
        if (!active || !isListening) return
        val now = SystemClock.elapsedRealtime()
        if (lastReadAt > 0L && now - lastReadAt > STALL_MS) {
            isListening = false
            callbacks.onFailure(RecognitionFailure.MICROPHONE, "microphone stalled")
        }
    }

    override fun stop() {
        closed = true
        running = false
        pttDown = false
        generation++
        isListening = false
        val r = record
        runCatching { r?.stop() }
        decoder.execute {
            releaseEngine()
        }
        decoder.shutdown()
    }

    private fun loadEngine() {
        val dir: File = LocalSpeechModels.dir(context, model)
        val threads = 2
        when (model) {
            LocalModel.TELUGU_ENGLISH -> {
                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        nemo = OfflineNemoEncDecCtcModelConfig(model = File(dir, "model.int8.onnx").absolutePath),
                        tokens = File(dir, "tokens.txt").absolutePath,
                        numThreads = threads,
                        provider = "cpu",
                        debug = false,
                    ),
                    decodingMethod = "greedy_search",
                )
                offlineRecognizer = OfflineRecognizer(config = config)
            }
            LocalModel.ENGLISH_INDIA -> {
                val config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = File(dir, "encoder.int8.onnx").absolutePath,
                            decoder = File(dir, "decoder.int8.onnx").absolutePath,
                            joiner = File(dir, "joiner.int8.onnx").absolutePath,
                        ),
                        tokens = File(dir, "tokens.txt").absolutePath,
                        numThreads = threads,
                        provider = "cpu",
                        debug = false,
                    ),
                    decodingMethod = "greedy_search",
                )
                onlineRecognizer = OnlineRecognizer(config = config)
            }
        }
    }

    private fun releaseEngine() {
        runCatching { offlineRecognizer?.release() }
        runCatching { onlineRecognizer?.release() }
        offlineRecognizer = null
        onlineRecognizer = null
    }

    /** Decodes one speech segment. Runs only on the decoder thread. */
    private fun decode(samples: ShortArray): String {
        if (samples.isEmpty()) return ""
        val floats = FloatArray(samples.size) { samples[it] / 32768.0f }
        offlineRecognizer?.let { rec ->
            val stream = rec.createStream()
            try {
                stream.acceptWaveform(floats, SAMPLE_RATE)
                rec.decode(stream)
                return rec.getResult(stream).text.trim()
            } finally {
                runCatching { stream.release() }
            }
        }
        onlineRecognizer?.let { rec ->
            val stream = rec.createStream("")
            try {
                stream.acceptWaveform(floats, SAMPLE_RATE)
                // Tail padding flushes the streaming encoder's right context.
                stream.acceptWaveform(FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)
                stream.inputFinished()
                while (rec.isReady(stream)) rec.decode(stream)
                return rec.getResult(stream).text.trim()
            } finally {
                runCatching { stream.release() }
            }
        }
        return ""
    }

    private fun startCapture(gen: Int) {
        if (closed || gen != generation) return
        val rec = AudioInput.open()
        if (rec == null) {
            running = false
            callbacks.onFailure(RecognitionFailure.MICROPHONE, "cannot open microphone")
            return
        }
        val effects = AudioEffects(rec.audioSessionId)
        effects.enable()
        record = rec
        try {
            rec.startRecording()
        } catch (e: Exception) {
            effects.release()
            runCatching { rec.release() }
            record = null
            running = false
            callbacks.onFailure(RecognitionFailure.MICROPHONE, e.message)
            return
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            effects.release()
            runCatching { rec.release() }
            record = null
            running = false
            callbacks.onFailure(RecognitionFailure.MICROPHONE, "microphone not recording")
            return
        }
        isListening = !pushToTalk
        lastReadAt = SystemClock.elapsedRealtime()
        callbacks.onNote("Offline speech model loaded: ${model.title} (${model.sizeText}, ${model.license})")
        callbacks.onReady()
        val thread = Thread({ captureLoop(gen, rec, effects) }, "aura-local-capture").apply {
            isDaemon = true
            start()
        }
        captureThread = thread
    }

    private fun captureLoop(gen: Int, rec: AudioRecord, effects: AudioEffects) {
        val buffer = ShortArray(CHUNK)
        val floor = NoiseFloor(0.002)
        val preRoll = ArrayDeque<ShortArray>()
        val collected = ShortBuf()
        val pttBuf = ShortBuf()
        var inSpeech = false
        var onsetSent = false
        var speechFrames = 0
        var silenceSamples = 0
        var speechStartMark = 0L
        var prevPttDown = false
        var readErrors = 0
        try {
            while (!closed && running && gen == generation) {
                val n = rec.read(buffer, 0, buffer.size)
                if (n < 0) {
                    if (++readErrors >= 5) {
                        main.post { if (gen == generation && !closed) callbacks.onFailure(RecognitionFailure.MICROPHONE, "microphone read error $n") }
                        break
                    }
                    Thread.sleep(20)
                    continue
                }
                if (n == 0) continue
                lastReadAt = SystemClock.elapsedRealtime()

                if (pushToTalk) {
                    if (pttDown) {
                        if (!prevPttDown) {
                            prevPttDown = true
                            pttBuf.clear()
                            isListening = true
                            main.post { if (gen == generation && !closed) callbacks.onReady() }
                        }
                        if (pttBuf.size < SAMPLE_RATE * MAX_PTT_MS / 1000) pttBuf.add(buffer, n)
                    } else {
                        if (prevPttDown) {
                            prevPttDown = false
                            isListening = false
                            val audio = pttBuf.toArray()
                            pttBuf.clear()
                            if (audio.size >= SAMPLE_RATE / 5) submitDecode(audio, gen, 0L)
                        }
                    }
                    continue
                }

                val rms = Dsp.rms(buffer, 0, n)
                val vad = Vad.analyze(buffer, 0, n, SAMPLE_RATE, floor.value)
                val speech = HumanSpeech.isSpeech(vad) && vad.snrDb >= 6.0
                if (!inSpeech) {
                    if (speech) {
                        inSpeech = true
                        onsetSent = false
                        speechFrames = 1
                        silenceSamples = 0
                        speechStartMark = Timing.mark()
                        collected.clear()
                        for (chunk in preRoll) collected.add(chunk, chunk.size)
                        preRoll.clear()
                        collected.add(buffer, n)
                    } else {
                        floor.update(rms)
                        preRoll.addLast(buffer.copyOf(n))
                        while (preRoll.size > PRE_ROLL_CHUNKS) preRoll.removeFirst()
                    }
                } else {
                    collected.add(buffer, n)
                    if (speech) {
                        speechFrames++
                        silenceSamples = 0
                        // Two speech frames in a row confirm a voice, not one noisy click.
                        if (!onsetSent && speechFrames >= 2) {
                            onsetSent = true
                            main.post { if (gen == generation && !closed) callbacks.onBeginningOfSpeech() }
                        }
                    } else {
                        silenceSamples += n
                    }
                    val quiet = silenceSamples * 1000L / SAMPLE_RATE >= silenceMs
                    val full = collected.size >= SAMPLE_RATE * MAX_SPEECH_MS / 1000
                    if (quiet || full) {
                        val audio = collected.toArray()
                        collected.clear()
                        inSpeech = false
                        onsetSent = false
                        silenceSamples = 0
                        preRoll.clear()
                        val start = speechStartMark
                        speechStartMark = 0L
                        if (speechFrames >= 2) {
                            main.post { if (gen == generation && !closed) callbacks.onEndOfSpeech() }
                            submitDecode(audio, gen, start)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed && gen == generation) {
                main.post { callbacks.onFailure(RecognitionFailure.MICROPHONE, e.message) }
            }
        } finally {
            isListening = false
            runCatching { rec.stop() }
            effects.release()
            runCatching { rec.release() }
            if (record === rec) record = null
        }
    }

    private fun submitDecode(audio: ShortArray, gen: Int, speechStartMark: Long) {
        val decodeMark = Timing.mark()
        decoder.execute {
            val text = try {
                decode(audio)
            } catch (e: Throwable) {
                ""
            }
            main.post {
                if (closed || gen != generation) return@post
                if (speechStartMark > 0L) Timing.record("speech_recognition", speechStartMark)
                Timing.record("local_stt_decode", decodeMark)
                if (text.isNotBlank()) callbacks.onFinal(text, emptyList())
            }
        }
    }
}

/** Growable short array; audio exists only in memory and is dropped after decode. */
private class ShortBuf {
    private var data = ShortArray(16_000)
    var size = 0
        private set

    fun clear() { size = 0 }

    fun add(src: ShortArray, n: Int) {
        if (size + n > data.size) {
            var next = data.size * 2
            while (next < size + n) next *= 2
            data = data.copyOf(next)
        }
        System.arraycopy(src, 0, data, size, n)
        size += n
    }

    fun toArray(): ShortArray = data.copyOf(size)
}
