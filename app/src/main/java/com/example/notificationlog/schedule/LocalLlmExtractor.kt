package com.example.notificationlog.schedule

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.util.Log
import com.example.notificationlog.data.repository.SettingsRepository
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.google.mediapipe.tasks.genai.llminference.PromptTemplates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

enum class ModelStatus(val label: String) {
    NOT_INSTALLED("모델 없음"),
    IMPORTING("모델 파일 복사 중"),
    READY("사용 가능"),
}

data class ModelState(
    val status: ModelStatus = ModelStatus.NOT_INSTALLED,
    val fileName: String? = null,
    val sizeBytes: Long = 0,
    /** 불러오기(복사) 진행 */
    val copiedBytes: Long = 0,
    val message: String? = null,
)

/** Hugging Face 에서 받을 수 있는 권장 모델 (MediaPipe LLM Inference 용 .task 파일) */
data class RecommendedModel(
    val name: String,
    val fileName: String,
    val sizeLabel: String,
    val note: String,
    /** 브라우저로 여는 주소 (모델 페이지 또는 직접 다운로드) */
    val url: String,
)

/**
 * Hugging Face 등에서 받은 모델 파일(.task)을 MediaPipe LLM Inference 로 기기에서 실행해 일정을 추출한다.
 *
 * - 모델 파일은 사용자가 브라우저로 직접 내려받고, 앱은 SAF 로 그 파일을 골라 앱 내부 저장소로 복사한다.
 *   그래서 이 앱에는 인터넷 권한이 필요 없고, 알림 내용도 기기 밖으로 나가지 않는다.
 * - Gemini Nano 와 달리 시스템 서비스(AICore)가 필요 없어 대부분의 기기에서 동작한다 (RAM 4GB 이상 권장).
 * - 모델은 분석할 때만 메모리에 올리고 끝나면 해제한다.
 */
class LocalLlmExtractor(
    private val context: Context,
    private val settings: SettingsRepository,
) {
    private val _state = MutableStateFlow(ModelState())
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private val engineMutex = Mutex()
    private var engine: LlmInference? = null
    private var engineFile: String? = null

    private val modelDir: File get() = File(context.filesDir, "models")

    private suspend fun modelFile(): File? =
        settings.llmModelPathNow()?.let { File(it) }?.takeIf { it.isFile && it.length() > 0 }

    suspend fun isInstalled(): Boolean = modelFile() != null

    /** 저장된 모델 파일 상태를 다시 확인한다. */
    suspend fun refresh() {
        if (_state.value.status == ModelStatus.IMPORTING) return
        val file = modelFile()
        _state.update {
            if (file == null) ModelState(ModelStatus.NOT_INSTALLED, message = it.message)
            else ModelState(ModelStatus.READY, file.name, file.length(), message = it.message)
        }
    }

    /**
     * 사용자가 고른 모델 파일을 앱 내부 저장소로 복사한다 (수백 MB ~ 수 GB).
     * 기존 모델이 있으면 교체한다.
     */
    suspend fun importModel(uri: Uri) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.task"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val lower = name.lowercase()
        if (!SUPPORTED_EXTENSIONS.any { lower.endsWith(it) }) {
            _state.update { it.copy(message = "지원하지 않는 파일입니다: $name (.task 파일을 골라 주세요)") }
            return@withContext
        }
        modelDir.mkdirs()
        if (size > 0 && StatFs(modelDir.path).availableBytes < size + SPACE_MARGIN) {
            _state.update { it.copy(message = "저장 공간이 부족합니다 (필요: 약 ${(size + SPACE_MARGIN) / MB} MB)") }
            return@withContext
        }

        release()
        val safeName = name.replace(Regex("""[^\w.\-]"""), "_")
        val target = File(modelDir, safeName)
        val temp = File(modelDir, "$safeName.part")
        _state.value = ModelState(ModelStatus.IMPORTING, safeName, size.coerceAtLeast(0))
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("파일을 열 수 없습니다")
            input.use { src ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 20)
                    var copied = 0L
                    var lastReport = 0L
                    while (true) {
                        val read = src.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        copied += read
                        if (copied - lastReport >= 16 * MB) {
                            lastReport = copied
                            _state.update { it.copy(copiedBytes = copied) }
                        }
                    }
                }
            }
            // 이전 모델 파일 정리 후 교체
            modelDir.listFiles()?.filter { it != temp && it.name != safeName }?.forEach { it.delete() }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IOException("모델 파일을 저장하지 못했습니다")
            settings.setLlmModelPath(target.path)
            _state.value = ModelState(ModelStatus.READY, target.name, target.length())
        } catch (e: Exception) {
            temp.delete()
            Log.w(TAG, "모델 불러오기 실패", e)
            _state.value = ModelState(message = "모델을 불러오지 못했습니다: ${e.message}")
            refresh()
        }
    }

    suspend fun deleteModel() = withContext(Dispatchers.IO) {
        release()
        modelDir.listFiles()?.forEach { it.delete() }
        settings.clearLlmModelPath()
        _state.value = ModelState()
    }

    /** 알림 한 건에서 일정을 추출한다. 처음 호출 시 모델을 메모리에 올린다 (수 초 소요). */
    suspend fun extract(input: LlmInput): LlmResult = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            val file = modelFile() ?: return@withLock LlmResult.Failed("모델 파일이 없습니다", stopBatch = true)
            val llm = try {
                loadEngine(file)
            } catch (e: Throwable) {
                // 형식이 맞지 않는 파일, 메모리 부족 등
                Log.w(TAG, "모델 로드 실패", e)
                _state.update { it.copy(message = "모델을 실행하지 못했습니다: ${e.message ?: e.javaClass.simpleName}") }
                return@withLock LlmResult.Failed("모델 로드 실패", stopBatch = true)
            }
            try {
                val prompt = SchedulePrompt.format(PromptFormat.forModelFile(file.name), input)
                val response = LlmInferenceSession.createFromOptions(llm, sessionOptions()).use { session ->
                    session.addQueryChunk(prompt)
                    session.generateResponse()
                }
                _state.update { it.copy(message = null) }
                SchedulePrompt.parseResponse(response) ?: LlmResult.Failed("응답 형식 오류", stopBatch = false)
            } catch (e: Throwable) {
                Log.w(TAG, "추론 실패", e)
                LlmResult.Failed(e.message ?: "추론 실패", stopBatch = false)
            }
        }
    }

    /** 분석이 끝나면 모델을 메모리에서 내린다 (약 0.5~2GB). */
    suspend fun release() = engineMutex.withLock {
        engine?.close()
        engine = null
        engineFile = null
    }

    private fun loadEngine(file: File): LlmInference {
        engine?.let { if (engineFile == file.path) return it }
        engine?.close()
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(file.path)
            .setMaxTokens(MAX_TOKENS)
            // 호환성을 위해 CPU 사용 (GPU 는 기기마다 지원 여부가 달라 실패할 수 있음)
            .setPreferredBackend(LlmInference.Backend.CPU)
            .build()
        return LlmInference.createFromOptions(context, options).also {
            engine = it
            engineFile = file.path
        }
    }

    /** 추출 작업이므로 결정적으로(낮은 temperature) 답하게 하고, 대화 템플릿은 직접 넣으므로 비워 둔다. */
    private fun sessionOptions(): LlmInferenceSession.LlmInferenceSessionOptions =
        LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setTopK(1)
            .setTemperature(0.0f)
            .setRandomSeed(1)
            .setPromptTemplates(
                PromptTemplates.builder()
                    .setUserPrefix("").setUserSuffix("")
                    .setModelPrefix("").setModelSuffix("")
                    .setSystemPrefix("").setSystemSuffix("")
                    .build()
            )
            .build()

    companion object {
        private const val TAG = "LocalLlm"
        private const val MB = 1024L * 1024L
        private const val SPACE_MARGIN = 200 * MB
        /** 입력 + 출력 토큰 상한 (권장 모델의 KV 캐시 크기 1280 에 맞춤) */
        private const val MAX_TOKENS = 1280
        private val SUPPORTED_EXTENSIONS = listOf(".task", ".litertlm", ".bin")

        val RECOMMENDED = listOf(
            RecommendedModel(
                name = "Gemma 3 1B (권장)",
                fileName = "gemma3-1b-it-int4.task",
                sizeLabel = "555MB",
                note = "한국어 이해가 좋고 빠릅니다. Hugging Face 로그인 후 라이선스 동의가 필요합니다.",
                url = "https://huggingface.co/litert-community/Gemma3-1B-IT/blob/main/gemma3-1b-it-int4.task",
            ),
            RecommendedModel(
                name = "Qwen2.5 1.5B",
                fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                sizeLabel = "1.6GB",
                note = "로그인 없이 바로 받을 수 있습니다. 더 크고 느립니다 (RAM 6GB 이상 권장).",
                url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/" +
                    "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task?download=true",
            ),
        )
    }
}
