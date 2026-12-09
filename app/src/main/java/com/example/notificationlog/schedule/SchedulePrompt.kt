package com.example.notificationlog.schedule

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 기기 내 AI 모델에 넘길 알림 정보 */
data class LlmInput(
    val appName: String,
    val title: String,
    val text: String,
    val receivedAt: LocalDateTime,
    val ruleHint: ParsedSchedule?,
)

/** 기기 내 AI 모델 분석 결과 */
sealed interface LlmResult {
    data class Event(
        val title: String,
        val date: LocalDate,
        val startTime: LocalTime?,
        val endTime: LocalTime?,
        val location: String?,
        val confidence: Float,
    ) : LlmResult

    /** 일정이 아니라고 판단함 (광고, 결제, 배송 상태 등) */
    data object NotEvent : LlmResult

    /**
     * 분석 실패.
     * @param stopBatch true 면 이번 분석을 멈추고 나중에 다시 시도한다 (모델을 불러오지 못함 등)
     */
    data class Failed(val reason: String, val stopBatch: Boolean) : LlmResult
}

/** 모델 종류별 대화 형식 (모델 파일 이름으로 판단) */
enum class PromptFormat {
    /** Gemma: <start_of_turn>user … <end_of_turn> (시스템 역할이 없어 지시문을 사용자 턴에 넣는다) */
    GEMMA,

    /** Qwen 등 ChatML: <|im_start|>system … <|im_end|> */
    CHATML;

    companion object {
        fun forModelFile(fileName: String): PromptFormat =
            if (fileName.lowercase().contains("gemma")) GEMMA else CHATML
    }
}

/** 일정 추출 프롬프트 작성과 응답 해석 (모델 종류와 무관한 부분) */
object SchedulePrompt {

    private val REF_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd (E) HH:mm", Locale.KOREAN)

    const val SYSTEM_PROMPT = """너는 휴대폰 알림에서 일정 정보를 추출하는 도우미다.
반드시 JSON 객체 하나만 출력하고 다른 말은 하지 않는다.
형식: {"is_event": true 또는 false, "title": "짧은 일정 제목", "date": "YYYY-MM-DD", "start_time": "HH:mm" 또는 null, "end_time": "HH:mm" 또는 null, "location": "장소" 또는 null, "confidence": 0.0~1.0}
규칙:
- 사용자가 참석·방문·이용해야 하는 일정(예약, 예매, 진료, 회의, 약속, 면접, 수업, 출발, 행사, 제출 마감)만 is_event 를 true 로 한다.
- 광고, 할인 기한, 결제·입출금, 배송 상태, 인증번호, 단순 대화는 is_event 를 false 로 한다.
- 오늘, 내일, 다음주 금요일 같은 상대 날짜는 기준 시각으로 계산한다.
- 시각이 없으면 start_time 과 end_time 은 null 이다. 오전/오후 표시가 없는 1~7시는 오후로 본다.
- title 은 20자 이내로, 무엇을 하는 일정인지 알 수 있게 쓴다. 날짜와 시각은 title 에 넣지 않는다.
- confidence 는 확정된 일정일수록 높게 준다."""

    fun buildUserPrompt(input: LlmInput): String {
        val sb = StringBuilder()
        sb.append("기준 시각: ").append(input.receivedAt.format(REF_FORMAT)).append('\n')
        sb.append("앱: ").append(input.appName).append('\n')
        sb.append("알림 제목: ").append(input.title.take(200)).append('\n')
        sb.append("알림 내용: ").append(input.text.take(1000)).append('\n')
        input.ruleHint?.let { hint ->
            sb.append("참고(규칙 분석): ").append(hint.date)
            hint.startTime?.let { sb.append(' ').append(it) }
            sb.append('\n')
        }
        sb.append("JSON:")
        return sb.toString()
    }

    /** 모델 형식에 맞춘 최종 프롬프트 (대화 템플릿 포함) */
    fun format(format: PromptFormat, input: LlmInput): String {
        val user = buildUserPrompt(input)
        return when (format) {
            PromptFormat.GEMMA ->
                "<start_of_turn>user\n$SYSTEM_PROMPT\n\n$user<end_of_turn>\n<start_of_turn>model\n"
            PromptFormat.CHATML ->
                "<|im_start|>system\n$SYSTEM_PROMPT<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n"
        }
    }

    /** 모델 응답에서 JSON 객체를 찾아 해석한다 (```json 코드 블록, 앞뒤 설명문이 있어도 됨). */
    fun parseResponse(raw: String): LlmResult? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val json = JSONObject(raw.substring(start, end + 1))
            if (!json.optBoolean("is_event", false)) return LlmResult.NotEvent
            val date = LocalDate.parse(json.optString("date").trim())
            LlmResult.Event(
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
}
