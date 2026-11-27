package com.example.notificationlog.schedule

import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Gemini Nano(기기 내 모델) 사용 가능 상태 */
enum class NanoAvailability(val label: String) {
    UNKNOWN("확인 중"),
    AVAILABLE("사용 가능"),
    DOWNLOADABLE("모델 다운로드 필요"),
    DOWNLOADING("모델 다운로드 중"),
    UNAVAILABLE("이 기기에서 지원되지 않음"),
}

data class NanoState(
    val availability: NanoAvailability = NanoAvailability.UNKNOWN,
    val downloadedBytes: Long = 0,
    val message: String? = null,
)

/** Gemini Nano 분석 결과 */
sealed interface NanoResult {
    data class Event(
        val title: String,
        val date: LocalDate,
        val startTime: LocalTime?,
        val endTime: LocalTime?,
        val location: String?,
        val confidence: Float,
    ) : NanoResult

    /** 일정이 아니라고 판단함 (광고, 결제, 배송 상태 등) */
    data object NotEvent : NanoResult

    /**
     * 분석 실패.
     * @param stopBatch true 면 지금은 더 분석하지 말아야 하는 상황 (백그라운드 차단, 배터리 할당량, 사용 중)
     */
    data class Failed(val reason: String, val stopBatch: Boolean) : NanoResult
}

/** Gemini Nano 에 넘길 알림 정보 */
data class NanoInput(
    val appName: String,
    val title: String,
    val text: String,
    val receivedAt: LocalDateTime,
    val ruleHint: ParsedSchedule?,
)

/**
 * ML Kit GenAI Prompt API 로 기기 내 Gemini Nano 를 호출해 알림에서 일정을 추출한다.
 *
 * - 추론은 Android 시스템 서비스(AICore)에서 기기 안에서만 수행되며, 알림 내용은 외부로 전송되지 않는다.
 * - 모델 파일은 앱이 아니라 시스템(AICore)이 내려받는다.
 * - Gemini Nano 는 앱이 화면에 보이는(포그라운드) 상태에서만 사용할 수 있다 (BACKGROUND_USE_BLOCKED).
 *   그래서 알림 수신 시에는 분석 대기로 저장해 두고, 앱을 열었을 때 처리한다.
 * - 지원 기기(최신 Pixel, Galaxy 일부 등)가 아니면 UNAVAILABLE 이며 규칙 기반 결과를 그대로 사용한다.
 */
class GeminiNanoExtractor {

    private val model: GenerativeModel by lazy { Generation.getClient() }

    private val _state = MutableStateFlow(NanoState())
    val state: StateFlow<NanoState> = _state.asStateFlow()

    suspend fun refreshStatus(): NanoAvailability {
        val availability = try {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> NanoAvailability.AVAILABLE
                FeatureStatus.DOWNLOADABLE -> NanoAvailability.DOWNLOADABLE
                FeatureStatus.DOWNLOADING -> NanoAvailability.DOWNLOADING
                else -> NanoAvailability.UNAVAILABLE
            }
        } catch (e: Exception) {
            // AICore 가 없는 기기 등
            Log.i(TAG, "Gemini Nano 상태 확인 실패", e)
            NanoAvailability.UNAVAILABLE
        }
        _state.value = _state.value.copy(availability = availability, message = null)
        return availability
    }

    /** 모델 다운로드 (시스템 AICore 가 내려받음, 수백 MB ~ 1GB 이상일 수 있음) */
    suspend fun download() {
        try {
            model.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadStarted ->
                        _state.value = NanoState(NanoAvailability.DOWNLOADING)
                    is DownloadStatus.DownloadProgress ->
                        _state.value = NanoState(NanoAvailability.DOWNLOADING, status.totalBytesDownloaded)
                    is DownloadStatus.DownloadCompleted ->
                        _state.value = NanoState(NanoAvailability.AVAILABLE)
                    is DownloadStatus.DownloadFailed ->
                        _state.value = NanoState(NanoAvailability.DOWNLOADABLE, message = describe(status.e))
                }
            }
        } catch (e: Exception) {
            _state.value = NanoState(NanoAvailability.DOWNLOADABLE, message = e.message)
        }
    }

    suspend fun extract(input: NanoInput): NanoResult {
        val userText = buildUserPrompt(input)
        return try {
            val builder = if (Feature.SYSTEM_PROMPT in model.getAvailableFeatures()) {
                GenerateContentRequest.Builder(SystemInstruction(SYSTEM_PROMPT), TextPart(userText))
            } else {
                GenerateContentRequest.Builder(TextPart(SYSTEM_PROMPT + "\n\n" + userText))
            }
            val request = builder.apply { configure() }.build()
            val text = model.generateContent(request).candidates.firstOrNull()?.text
                ?: return NanoResult.Failed("빈 응답", stopBatch = false)
            parseResponse(text) ?: NanoResult.Failed("응답 형식 오류", stopBatch = false)
        } catch (e: GenAiException) {
            val stop = e.errorCode in STOP_BATCH_CODES
            if (e.errorCode == GenAiException.ErrorCode.NOT_AVAILABLE ||
                e.errorCode == GenAiException.ErrorCode.NOT_SUPPORTED
            ) {
                _state.value = _state.value.copy(availability = NanoAvailability.UNAVAILABLE)
            }
            NanoResult.Failed(describe(e), stopBatch = stop)
        } catch (e: Exception) {
            NanoResult.Failed(e.message ?: "알 수 없는 오류", stopBatch = false)
        }
    }

    private fun GenerateContentRequest.Builder.configure() {
        // 추출 작업이므로 결정적으로(낮은 temperature) 짧게 답하게 한다.
        temperature = 0.1f
        topK = 1
        candidateCount = 1
        maxOutputTokens = 256
    }

    private fun buildUserPrompt(input: NanoInput): String {
        val ref = input.receivedAt
        val sb = StringBuilder()
        sb.append("기준 시각: ").append(ref.format(REF_FORMAT)).append('\n')
        sb.append("앱: ").append(input.appName).append('\n')
        sb.append("알림 제목: ").append(input.title.take(200)).append('\n')
        sb.append("알림 내용: ").append(input.text.take(1500)).append('\n')
        input.ruleHint?.let { hint ->
            sb.append("참고(규칙 분석): ").append(hint.date)
            hint.startTime?.let { sb.append(' ').append(it) }
            sb.append('\n')
        }
        return sb.toString()
    }

    /** 모델 응답에서 JSON 객체를 찾아 해석한다. */
    internal fun parseResponse(raw: String): NanoResult? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val json = JSONObject(raw.substring(start, end + 1))
            if (!json.optBoolean("is_event", false)) return NanoResult.NotEvent
            val date = LocalDate.parse(json.optString("date"))
            NanoResult.Event(
                title = json.optString("title").trim().ifBlank { "일정" }.take(60),
                date = date,
                startTime = parseTime(json.opt("start_time")),
                endTime = parseTime(json.opt("end_time")),
                location = json.optString("location").trim().takeIf { it.isNotBlank() && it != "null" }?.take(80),
                confidence = json.optDouble("confidence", 0.7).toFloat().coerceIn(0f, 1f),
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun parseTime(value: Any?): LocalTime? {
        val s = (value as? String)?.trim().orEmpty()
        if (s.isEmpty() || s == "null") return null
        return runCatching { LocalTime.parse(if (s.length == 4) "0$s" else s) }.getOrNull()
    }

    private fun describe(e: GenAiException): String = when (e.errorCode) {
        GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> "앱이 화면에 있을 때만 분석할 수 있습니다"
        GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> "배터리 사용 한도를 넘어 잠시 후 다시 분석합니다"
        GenAiException.ErrorCode.BUSY -> "기기 내 AI가 사용 중입니다"
        GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> "저장 공간이 부족해 모델을 내려받을 수 없습니다"
        GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE -> "시스템 업데이트가 필요합니다"
        GenAiException.ErrorCode.NOT_AVAILABLE, GenAiException.ErrorCode.NOT_SUPPORTED -> "이 기기에서 지원되지 않습니다"
        else -> e.message ?: "오류 코드 ${e.errorCode}"
    }

    companion object {
        private const val TAG = "GeminiNano"

        private val STOP_BATCH_CODES = setOf(
            GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED,
            GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED,
            GenAiException.ErrorCode.BUSY,
            GenAiException.ErrorCode.NOT_AVAILABLE,
            GenAiException.ErrorCode.NOT_SUPPORTED,
            GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE,
            GenAiException.ErrorCode.AICORE_INCOMPATIBLE,
        )

        private val REF_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd (E) HH:mm", Locale.KOREAN)

        private const val SYSTEM_PROMPT = """너는 휴대폰 알림에서 일정 정보를 추출하는 도우미다.
반드시 JSON 객체 하나만 출력하고 다른 말은 하지 않는다.
형식: {"is_event": true 또는 false, "title": "짧은 일정 제목", "date": "YYYY-MM-DD", "start_time": "HH:mm" 또는 null, "end_time": "HH:mm" 또는 null, "location": "장소" 또는 null, "confidence": 0.0~1.0}
규칙:
- 사용자가 참석·방문·이용해야 하는 일정(예약, 예매, 진료, 회의, 약속, 면접, 수업, 출발, 행사, 제출 마감)만 is_event 를 true 로 한다.
- 광고, 할인 기한, 결제·입출금, 배송 상태, 인증번호, 단순 대화는 is_event 를 false 로 한다.
- 오늘, 내일, 다음주 금요일 같은 상대 날짜는 기준 시각으로 계산한다.
- 시각이 없으면 start_time 과 end_time 은 null 이다. 오전/오후 표시가 없는 1~7시는 오후로 본다.
- title 은 20자 이내로, 무엇을 하는 일정인지 알 수 있게 쓴다. 날짜와 시각은 title 에 넣지 않는다.
- confidence 는 확정된 일정일수록 높게 준다."""
    }
}
