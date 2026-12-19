package inc.`fun`.joyride.skydive

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.genai.AsyncSession
import com.google.genai.Client
import com.google.genai.types.AudioTranscriptionConfig
import com.google.genai.types.Blob
import com.google.genai.types.Content
import com.google.genai.types.ContextWindowCompressionConfig
import com.google.genai.types.FunctionCall
import com.google.genai.types.FunctionDeclaration
import com.google.genai.types.FunctionResponse
import com.google.genai.types.HttpOptions
import com.google.genai.types.LiveConnectConfig
import com.google.genai.types.LiveSendRealtimeInputParameters
import com.google.genai.types.LiveSendToolResponseParameters
import com.google.genai.types.LiveServerMessage
import com.google.genai.types.Modality
import com.google.genai.types.Part
import com.google.genai.types.Schema
import com.google.genai.types.SlidingWindow
import com.google.genai.types.Tool
import com.google.genai.types.Type
import com.google.genai.types.UsageMetadata
import inc.`fun`.joyride.GeminiScreenSettings
import inc.`fun`.joyride.GeminiTokenUsage
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class GeminiLivePeer(
    private val owner: SkydiveForeground,
    @Volatile private var size: Pair<Int, Int>,
    private val screenSettings: GeminiScreenSettings,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "Gemini-live") }
    private val microphoneWorker: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "Gemini-microphone") }
    private val playbackWorker = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_QUEUED_AUDIO_CHUNKS),
    ) { Thread(it, "Gemini-playback") }
    private val closed = AtomicBoolean(false)
    private val failurePosted = AtomicBoolean(false)
    private val screenshotPending = AtomicBoolean(false)
    private val actionPending = AtomicBoolean(false)
    private val actionCount = AtomicInteger()
    private val playbackGeneration = AtomicLong()
    private val client = AtomicReference<Client?>()
    private val audioLock = Any()
    private val playbackLock = Any()
    @Volatile private var usage = GeminiTokenUsage(screenSettings.model.modelId)
    private val session = AtomicReference<AsyncSession?>()
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var lastFrameEpoch = -1L
    @Volatile private var lastFrameAt = 0L

    private val screenshotLoop = object : Runnable {
        override fun run() {
            if (closed.get()) return
            captureAndSend()
            main.postDelayed(this, screenSettings.pace.intervalMs)
        }
    }

    fun start() {
        worker.execute {
            try {
                val newClient = Client.builder().apiKey(
                    inc.`fun`.joyride.GeminiApiKeyStore(owner).read()
                ).httpOptions(HttpOptions.builder().apiVersion("v1beta").build()).build()
                if (!client.compareAndSet(null, newClient)) {
                    newClient.close()
                    error("Gemini client already initialized")
                }
                if (closed.get()) {
                    closeClient()
                    return@execute
                }
                val config = LiveConnectConfig.builder()
                    .systemInstruction(Content.fromParts(Part.fromText(SYSTEM_INSTRUCTION)))
                    .responseModalities(listOf(Modality(Modality.Known.AUDIO)))
                    .inputAudioTranscription(AudioTranscriptionConfig.builder().build())
                    .outputAudioTranscription(AudioTranscriptionConfig.builder().build())
                    .contextWindowCompression(ContextWindowCompressionConfig.builder()
                        .triggerTokens(CONTEXT_COMPRESSION_TRIGGER_TOKENS)
                        .slidingWindow(SlidingWindow.builder()
                            .targetTokens(CONTEXT_COMPRESSION_TARGET_TOKENS)))
                    .tools(Tool.builder().functionDeclarations(functions()).build())
                    .build()
                val connected = newClient.async.live.connect(screenSettings.model.modelId, config)
                    .get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                session.set(connected)
                if (closed.get()) {
                    session.getAndSet(null)?.let(::closeSession)
                    return@execute
                }
                if (!initializeAudio()) return@execute
                connected.receive(::receive).whenComplete { _, failure ->
                    if (failure != null) fail("Gemini Live connection ended")
                }
                main.post {
                    if (!closed.get()) {
                        owner.connected(voice = true)
                        startMicrophone()
                        main.removeCallbacks(screenshotLoop)
                        main.post(screenshotLoop)
                    }
                }
            } catch (failure: Exception) {
                Log.w("Joyride", "Gemini Live startup failed: ${failure.javaClass.simpleName}")
                fail("Gemini Live could not connect. Check the API key, selected model access, and internet connection.")
            }
        }
    }

    fun resize(next: Pair<Int, Int>) {
        if (next == size) return
        size = next
        invalidateFrame()
        captureAndSend()
    }

    fun interrupt() {
        if (!closed.get()) {
            invalidateFrame()
            interruptPlayback()
            main.post { captureAndSend() }
        }
    }

    private fun initializeAudio(): Boolean {
        var recorder: AudioRecord? = null
        var track: AudioTrack? = null
        try {
            val minimum = AudioRecord.getMinBufferSize(
                INPUT_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            check(minimum > 0) { "Microphone format unavailable" }
            val createdRecorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(INPUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum, AUDIO_CHUNK_BYTES * 2))
                .build()
            recorder = createdRecorder
            check(createdRecorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
            val createdTrack = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(OUTPUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(OUTPUT_RATE / 2)
                .build()
            track = createdTrack
            check(createdTrack.state == AudioTrack.STATE_INITIALIZED) { "Speaker unavailable" }
            val started = synchronized(audioLock) {
                if (closed.get()) false
                else {
                    createdTrack.play()
                    createdRecorder.startRecording()
                    audioTrack = createdTrack
                    audioRecord = createdRecorder
                    true
                }
            }
            if (!started) {
                createdRecorder.release()
                createdTrack.release()
                return false
            }
            return true
        } catch (failure: Exception) {
            Log.w("Joyride", "Gemini audio initialization failed: ${failure.javaClass.simpleName}")
            runCatching { recorder?.release() }
                .onFailure { Log.w("Joyride", "Could not release Gemini microphone", it) }
            runCatching { track?.release() }
                .onFailure { Log.w("Joyride", "Could not release Gemini speaker", it) }
            fail("Could not start Gemini voice audio")
            return false
        }
    }

    private fun startMicrophone() {
        if (closed.get()) return
        try {
            microphoneWorker.execute {
                val recorder = audioRecord ?: return@execute
                val buffer = ByteArray(AUDIO_CHUNK_BYTES)
                try {
                    while (!closed.get()) {
                        val read = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                        if (read > 0) sendAudio(buffer.copyOf(read))
                        else if (read < 0 && !closed.get()) error("Microphone read failed")
                    }
                } catch (failure: Exception) {
                    if (!closed.get()) {
                        Log.w("Joyride", "Gemini microphone failed: ${failure.javaClass.simpleName}")
                        fail("Microphone capture stopped")
                    }
                }
            }
        } catch (failure: RejectedExecutionException) {
            if (!closed.get()) fail("Could not start Gemini microphone capture")
        }
    }

    private fun sendAudio(data: ByteArray) {
        send(LiveSendRealtimeInputParameters.builder().audio(
            Blob.builder().mimeType("audio/pcm;rate=$INPUT_RATE").data(data)
        ).build())
    }

    private fun captureAndSend() {
        if (closed.get() || !screenshotPending.compareAndSet(false, true)) return
        val epoch = owner.generation
        if (epoch < 0) {
            screenshotPending.set(false)
            invalidateFrame()
            return
        }
        if (epoch != lastFrameEpoch) invalidateFrame()
        val (width, height) = size
        try {
            owner.screenshot(width, height, screenSettings.imageDetail.jpegQuality) { bytes, error ->
                if (closed.get()) {
                    screenshotPending.set(false)
                    return@screenshot
                }
                if (bytes == null) {
                    screenshotPending.set(false)
                    fail(error ?: "Could not capture the screen")
                    return@screenshot
                }
                main.post {
                    if (closed.get()) {
                        screenshotPending.set(false)
                        return@post
                    }
                    val stamp = SystemClock.elapsedRealtime()
                    if (!owner.frame(epoch, stamp, width, height)) {
                        screenshotPending.set(false)
                        return@post
                    }
                    send(LiveSendRealtimeInputParameters.builder().video(
                        Blob.builder().mimeType("image/jpeg").data(bytes)
                    ).build()) {
                        if (!closed.get() && owner.generation == epoch) {
                            lastFrameAt = SystemClock.elapsedRealtime()
                            lastFrameEpoch = epoch
                            if (owner.generation != epoch) invalidateFrame()
                        }
                        screenshotPending.set(false)
                    }
                }
            }
        } catch (failure: RuntimeException) {
            screenshotPending.set(false)
            if (!closed.get()) {
                Log.w("Joyride", "Gemini screenshot request failed: ${failure.javaClass.simpleName}")
                fail("Could not capture the screen")
            }
        }
    }

    private fun receive(message: LiveServerMessage) {
        message.serverContent().ifPresent { content ->
            if (content.turnComplete().orElse(false)) message.usageMetadata().ifPresent(::recordUsage)
            if (content.interrupted().orElse(false)) interruptPlayback()
            content.outputTranscription().flatMap { it.text() }.ifPresent { text ->
                main.post { if (!closed.get()) MainActivity.update(text) }
            }
            content.modelTurn().flatMap { it.parts() }.ifPresent { parts ->
                parts.forEach { part ->
                    part.inlineData().flatMap { it.data() }.ifPresent { data ->
                        queueAudio(data)
                    }
                    part.text().ifPresent { text ->
                        if (text.isNotBlank()) main.post { if (!closed.get()) MainActivity.update(text) }
                    }
                }
            }
        }
        message.toolCall().ifPresent { call ->
            val calls = call.functionCalls().orElse(emptyList())
            if (calls.isEmpty()) {
                fail("Gemini returned an empty action request")
            } else if (calls.size != 1 && calls.any {
                    it.id().orElse(null) == null || it.name().orElse(null) == null
                }) {
                fail("Gemini returned an invalid action request")
            } else if (calls.size != 1) {
                respond(calls.map { response(it, false, "Only one action at a time is allowed.") })
            } else execute(calls.single())
        }
        if (message.toolCallCancellation().isPresent) main.post { owner.interruptInput() }
    }

    private fun recordUsage(metadata: UsageMetadata) {
        val prompt = metadata.promptTokenCount().orElse(0).toLong()
        val response = metadata.responseTokenCount().orElse(0).toLong()
        val tool = metadata.toolUsePromptTokenCount().orElse(0).toLong()
        val thoughts = metadata.thoughtsTokenCount().orElse(0).toLong()
        val total = metadata.totalTokenCount().orElse(0).toLong()
            .takeIf { it > 0 } ?: (prompt + response + tool + thoughts)
        synchronized(this) {
            val previous = usage
            usage = previous.copy(
                promptTokens = previous.promptTokens + prompt,
                responseTokens = previous.responseTokens + response,
                toolTokens = previous.toolTokens + tool,
                thoughtsTokens = previous.thoughtsTokens + thoughts,
                totalTokens = previous.totalTokens + total,
                completedTurns = previous.completedTurns + 1,
            )
        }
    }

    fun usageSnapshot() = usage

    private fun execute(call: FunctionCall) {
        val name = call.name().orElse(null)
        val id = call.id().orElse(null)
        if (name == null || id == null) {
            fail("Gemini returned an invalid action request")
            return
        }
        if (closed.get() || actionCount.incrementAndGet() > MAX_ACTIONS ||
            !actionPending.compareAndSet(false, true)) {
            respond(listOf(response(call, false, "Action limit reached or another action is still running.")))
            return
        }
        val inputWindow = lastFrameEpoch
        if (inputWindow < 0 || inputWindow != owner.generation ||
            SystemClock.elapsedRealtime() - lastFrameAt > MAX_FRAME_AGE_MS) {
            actionPending.set(false)
            respond(listOf(response(call, false, "The screen changed or is stale; inspect the latest screen before acting.")))
            return
        }
        val args = call.args().orElse(emptyMap())
        val operation = try {
            action(name, args, inputWindow)
        } catch (failure: JSONException) {
            Log.w("Joyride", "Gemini returned malformed action arguments", failure)
            null
        }
        if (operation == null) {
            actionPending.set(false)
            respond(listOf(response(call, false, "Action arguments were invalid or unsupported.")))
            return
        }
        main.post {
            if (closed.get() || inputWindow < 0 || inputWindow != owner.generation) {
                actionPending.set(false)
                respond(listOf(response(call, false, "The screen changed; inspect the latest screen before acting.")))
                return@post
            }
            try {
                owner.dispatch(operation.first, operation.second) { accepted ->
                    actionPending.set(false)
                    val result = response(call, accepted,
                        if (accepted) "Action completed." else "Android rejected the action.")
                    respond(listOf(result)) {
                        if (accepted) main.postDelayed({ captureAndSend() }, POST_ACTION_FRAME_MS)
                    }
                }
            } catch (failure: RuntimeException) {
                actionPending.set(false)
                Log.w("Joyride", "Android could not perform Gemini action", failure)
                respond(listOf(response(call, false, "Android could not perform the action.")))
            }
        }
    }

    private fun action(name: String, args: Map<String, Any>, inputWindow: Long): Pair<String, JSONObject>? {
        val params = JSONObject().put("input_window", inputWindow)
        return when (name) {
            "tap" -> {
                val x = integer(args, "x") ?: return null
                val y = integer(args, "y") ?: return null
                if (x !in 0 until size.first || y !in 0 until size.second) return null
                params.put("x", x).put("y", y).put("mouse_button", "left")
                "click" to params
            }
            "swipe" -> {
                val x1 = integer(args, "x1") ?: return null
                val y1 = integer(args, "y1") ?: return null
                val x2 = integer(args, "x2") ?: return null
                val y2 = integer(args, "y2") ?: return null
                if (listOf(x1 to size.first, x2 to size.first).any { it.first !in 0 until it.second } ||
                    listOf(y1 to size.second, y2 to size.second).any { it.first !in 0 until it.second }) return null
                params.put("x", x1).put("y", y1).put("to_x", x2).put("to_y", y2)
                "drag" to params
            }
            "type_text" -> {
                val text = args["text"] as? String ?: return null
                if (text.isBlank() || text.length > 8192) return null
                params.put("text", text)
                "type_text" to params
            }
            "press_key" -> {
                val key = args["key"] as? String ?: return null
                if (key !in KEYS) return null
                params.put("key", key)
                "press_key" to params
            }
            "scroll" -> {
                val direction = args["direction"] as? String ?: return null
                val amount = integer(args, "amount") ?: return null
                if (direction !in DIRECTIONS || amount !in 1..3) return null
                val cx = size.first / 2
                val cy = size.second / 2
                val distance = (if (direction == "up" || direction == "down") size.second else size.first) *
                    amount / 6
                val endX = (cx + when (direction) {
                    "left" -> distance
                    "right" -> -distance
                    else -> 0
                }).coerceIn(0, size.first - 1)
                val endY = (cy + when (direction) {
                    "up" -> -distance
                    "down" -> distance
                    else -> 0
                }).coerceIn(0, size.second - 1)
                params.put("x", cx).put("y", cy).put("to_x", endX).put("to_y", endY)
                "drag" to params
            }
            else -> null
        }
    }

    private fun integer(args: Map<String, Any>, key: String): Int? {
        val number = args[key] as? Number ?: return null
        val value = number.toDouble()
        if (!value.isFinite() || value % 1.0 != 0.0 || value < Int.MIN_VALUE || value > Int.MAX_VALUE)
            return null
        return value.toInt()
    }

    private fun response(call: FunctionCall, ok: Boolean, message: String): FunctionResponse {
        val id = call.id().orElseThrow { IllegalStateException("Tool call ID missing") }
        val name = call.name().orElseThrow { IllegalStateException("Tool call name missing") }
        return FunctionResponse.builder().id(id).name(name)
            .response(mapOf("ok" to ok, "message" to message)).build()
    }

    private fun respond(responses: List<FunctionResponse>, after: (() -> Unit)? = null) {
        val current = session.get() ?: return fail("Gemini session is not available")
        try {
            current.sendToolResponse(LiveSendToolResponseParameters.builder()
                .functionResponses(responses).build()).whenComplete { _, failure ->
                if (failure != null) fail("Could not return the Android action result to Gemini")
                else after?.invoke()
            }
        } catch (failure: RuntimeException) {
            Log.w("Joyride", "Could not return the Android action result to Gemini", failure)
            fail("Could not return the Android action result to Gemini")
        }
    }

    private fun send(input: LiveSendRealtimeInputParameters, after: (() -> Unit)? = null) {
        if (closed.get()) {
            screenshotPending.set(false)
            return
        }
        val current = session.get() ?: run {
            screenshotPending.set(false)
            return fail("Gemini session is not available")
        }
        try {
            current.sendRealtimeInput(input).whenComplete { _, failure ->
                if (failure != null) {
                    screenshotPending.set(false)
                    if (!closed.get()) fail("Could not send live input to Gemini")
                } else after?.invoke()
            }
        } catch (failure: RuntimeException) {
            screenshotPending.set(false)
            if (!closed.get()) {
                Log.w("Joyride", "Could not send live input to Gemini", failure)
                fail("Could not send live input to Gemini")
            }
        }
    }

    private fun queueAudio(bytes: ByteArray) {
        synchronized(playbackLock) {
            if (closed.get()) return
            val generation = playbackGeneration.get()
            try {
                playbackWorker.execute { writeAudio(bytes, generation) }
            } catch (failure: RejectedExecutionException) {
                if (!closed.get() && generation == playbackGeneration.get())
                    fail("Gemini audio playback fell behind")
            }
        }
    }

    private fun writeAudio(bytes: ByteArray, generation: Long) {
        val track = audioTrack ?: return
        var offset = 0
        while (offset < bytes.size && !closed.get() && generation == playbackGeneration.get()) {
            val written = try {
                track.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_BLOCKING)
            } catch (failure: IllegalStateException) {
                if (!closed.get() && generation == playbackGeneration.get()) {
                    Log.w("Joyride", "Gemini audio playback failed", failure)
                    fail("Gemini audio playback failed")
                }
                return
            }
            if (written <= 0) {
                if (!closed.get() && generation == playbackGeneration.get())
                    fail("Gemini audio playback failed")
                return
            }
            offset += written
        }
    }

    private fun interruptPlayback() {
        val track = synchronized(playbackLock) {
            if (closed.get()) return
            playbackGeneration.incrementAndGet()
            playbackWorker.queue.clear()
            audioTrack
        } ?: return
        try {
            track.pause()
            track.flush()
            if (!closed.get()) track.play()
        } catch (failure: IllegalStateException) {
            if (!closed.get()) {
                Log.w("Joyride", "Could not interrupt Gemini audio playback", failure)
                fail("Gemini audio playback could not be interrupted")
            }
        }
    }

    private fun invalidateFrame() {
        lastFrameEpoch = -1L
        lastFrameAt = 0L
    }

    private fun closeClient() {
        client.getAndSet(null)?.let { current ->
            try {
                current.close()
            } catch (failure: Exception) {
                Log.w("Joyride", "Gemini client close failed: ${failure.javaClass.simpleName}")
            }
        }
    }

    private fun closeSession(current: AsyncSession) {
        try {
            current.close().whenComplete { _, failure ->
                if (failure != null)
                    Log.w("Joyride", "Gemini session close failed: ${failure.javaClass.simpleName}")
                closeClient()
            }
        } catch (failure: Exception) {
            Log.w("Joyride", "Gemini session close failed: ${failure.javaClass.simpleName}")
            closeClient()
        }
    }

    private fun fail(reason: String) {
        if (failurePosted.compareAndSet(false, true)) {
            Log.w("Joyride", reason)
            main.post { owner.end(reason) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        main.removeCallbacks(screenshotLoop)
        invalidateFrame()
        playbackGeneration.incrementAndGet()
        synchronized(audioLock) {
            val recorder = audioRecord
            audioRecord = null
            runCatching { recorder?.stop() }
                .onFailure { Log.w("Joyride", "Could not stop Gemini microphone", it) }
            runCatching { recorder?.release() }
                .onFailure { Log.w("Joyride", "Could not release Gemini microphone", it) }
            val track = audioTrack
            audioTrack = null
            runCatching { track?.pause() }
                .onFailure { Log.w("Joyride", "Could not pause Gemini speaker", it) }
            runCatching { track?.flush() }
                .onFailure { Log.w("Joyride", "Could not flush Gemini speaker", it) }
            runCatching { track?.release() }
                .onFailure { Log.w("Joyride", "Could not release Gemini speaker", it) }
        }
        val currentSession = session.getAndSet(null)
        if (currentSession != null) {
            closeSession(currentSession)
        } else closeClient()
        worker.shutdownNow()
        microphoneWorker.shutdownNow()
        playbackWorker.shutdownNow()
    }

    private fun functions() = listOf(
        function("tap", "Tap a point in the latest screen image.", mapOf(
            "x" to integerSchema("Horizontal coordinate in the latest image."),
            "y" to integerSchema("Vertical coordinate in the latest image."),
        ), listOf("x", "y")),
        function("swipe", "Swipe from one point to another in the latest screen image.", mapOf(
            "x1" to integerSchema("Starting horizontal coordinate."),
            "y1" to integerSchema("Starting vertical coordinate."),
            "x2" to integerSchema("Ending horizontal coordinate."),
            "y2" to integerSchema("Ending vertical coordinate."),
        ), listOf("x1", "y1", "x2", "y2")),
        function("type_text", "Type plain text into the currently focused, non-sensitive text field.", mapOf(
            "text" to Schema.builder().type(Type(Type.Known.STRING))
                .description("Text to enter. Do not include passwords or authentication codes.")
                .maxLength(8192L).build(),
        ), listOf("text")),
        function("press_key", "Press a basic navigation or editing key.", mapOf(
            "key" to Schema.builder().type(Type(Type.Known.STRING))
                .description("One of: back, enter, tab, escape, home, end, delete, backspace, left, right, up, down.")
                .build(),
        ), listOf("key")),
        function("scroll", "Scroll the current app by one to three bounded increments.", mapOf(
            "direction" to Schema.builder().type(Type(Type.Known.STRING))
                .description("One of: up, down, left, right.").build(),
            "amount" to integerSchema("Number of increments, from 1 through 3."),
        ), listOf("direction", "amount")),
    )

    private fun function(
        name: String, description: String, properties: Map<String, Schema>, required: List<String>
    ) = FunctionDeclaration.builder().name(name).description(description)
        .parameters(Schema.builder().type(Type(Type.Known.OBJECT))
            .properties(properties).required(required).build())
        .build()

    private fun integerSchema(description: String) = Schema.builder()
        .type(Type(Type.Known.INTEGER)).description(description).build()

    companion object {
        private const val INPUT_RATE = 16_000
        private const val OUTPUT_RATE = 24_000
        private const val AUDIO_CHUNK_BYTES = 3_200
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val POST_ACTION_FRAME_MS = 350L
        private const val MAX_FRAME_AGE_MS = 5_000L
        private const val CONTEXT_COMPRESSION_TRIGGER_TOKENS = 25_600L
        private const val CONTEXT_COMPRESSION_TARGET_TOKENS = 12_800L
        private const val MAX_QUEUED_AUDIO_CHUNKS = 32
        private const val MAX_ACTIONS = 512
        private val KEYS = setOf(
            "back", "enter", "tab", "escape", "home", "end", "delete", "backspace",
            "left", "right", "up", "down"
        )
        private val DIRECTIONS = setOf("up", "down", "left", "right")
        private const val SYSTEM_INSTRUCTION = """
            You are Joy, helping the user operate their Android phone. The images are current phone
            screenshots. Use only the declared Android functions for actions, one action at a time.
            Coordinates refer to the most recently provided image. After each action, inspect the
            next image before deciding what to do. Never type passwords, authentication codes, or
            payment details. Do not send messages, submit forms, make purchases, delete content, or
            change account/security settings without first asking the user and receiving explicit
            confirmation. If you cannot safely identify a target, ask the user instead of guessing.
        """
    }
}
