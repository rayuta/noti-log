package com.example.notificationlog.schedule

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** 규칙 기반 분석 결과 */
data class ParsedSchedule(
    val date: LocalDate,
    /** null 이면 종일 일정 */
    val startTime: LocalTime?,
    val endTime: LocalTime?,
    val title: String,
    val location: String?,
    /** 0.0 ~ 1.0 일정일 가능성 점수 */
    val score: Float,
    val keywords: List<String>,
) {
    val isAllDay: Boolean get() = startTime == null
}

/**
 * 한국어 알림 문구에서 날짜·시간·일정 키워드를 찾아 일정 후보를 만드는 규칙 기반 파서.
 *
 * - 기기 밖으로 데이터를 보내지 않고, Gemini Nano 를 쓸 수 없는 기기에서도 동작한다.
 * - Gemini Nano 분석 전 1차 필터 역할도 한다 (날짜 표현이 없는 알림은 분석하지 않음).
 * - 상대 날짜(오늘·내일·다음주 금요일)는 알림 수신 시각을 기준으로 계산한다.
 */
object KoreanScheduleParser {

    /** 이 점수 이상이면 일정 후보로 저장한다. */
    const val CANDIDATE_THRESHOLD = 0.5f

    private const val WEEKDAY_CHARS = "월화수목금토일"
    private const val MAX_TITLE_LENGTH = 40

    /** 일정 가능성을 높이는 키워드 */
    private val POSITIVE_KEYWORDS = listOf(
        "예약", "예매", "확정", "진료", "검진", "접수", "면접", "회의", "미팅", "약속", "일정", "방문",
        "상담", "수업", "강의", "레슨", "탑승", "출발", "체크인", "공연", "행사", "입장", "시험",
        "모임", "초대", "결혼식", "세미나", "교육", "설명회", "마감", "납부기한", "제출",
    )

    /** 광고·결제성 알림을 걸러내는 키워드 */
    private val NEGATIVE_KEYWORDS = listOf(
        "(광고)", "할인", "쿠폰", "특가", "세일", "혜택", "적립", "포인트", "이벤트", "증정", "최대",
        "결제", "승인", "입금", "출금", "이체", "잔액", "%",
    )

    /** 인증번호 등 민감 알림은 아예 분석하지 않는다. */
    private val EXCLUDE_KEYWORDS = listOf("인증번호", "인증 번호", "OTP", "보안코드", "비밀번호")

    private val TIME_MARKER = "(오전|오후|아침|낮|저녁|밤|새벽|AM|PM|am|pm)?"

    private val FULL_DATE = Regex("""(20\d{2})\s*[.\-/년]\s*(\d{1,2})\s*[.\-/월]\s*(\d{1,2})\s*일?""")
    private val MONTH_DAY_KR = Regex("""(\d{1,2})\s*월\s*(\d{1,2})\s*일""")
    private val MONTH_DAY_SLASH = Regex("""(?<![\d/])(\d{1,2})/(\d{1,2})(?![\d/])""")
    private val MONTH_DAY_DOT_WEEKDAY = Regex("""(?<![\d.])(\d{1,2})\.(\d{1,2})(?=\s*\(?[월화수목금토일](?:요일)?\)?)""")
    private val DAY_ONLY = Regex(
        """(?<![\d.월/])(\d{1,2})\s*일(?=\s*(?:\(?[월화수목금토일](?:요일)?\)|오전|오후|저녁|아침|낮|밤|\d{1,2}\s*[시:]))"""
    )
    private val RELATIVE_DAY = Regex("""(오늘|금일|내일|명일|모레|글피)""")
    private val WEEKDAY = Regex("""(이번\s*주|금주|다음\s*주|담주|차주)?\s*([월화수목금토일])요일""")

    private val TIME_HOUR = Regex("""$TIME_MARKER\s*(\d{1,2})\s*시(?!간)\s*(?:(\d{1,2})\s*분|(반))?""")
    private val TIME_COLON = Regex("""$TIME_MARKER\s*(?<!\d)(\d{1,2}):(\d{2})(?!\d)""")
    private val TIME_WORD = Regex("""(정오|자정)""")
    private val RANGE_SEPARATOR = Regex("""^\s*(~|-|–|～|부터|에서)\s*$""")

    private val LOCATION = Regex("""(?:장소|위치|주소|지점|매장|병원)\s*[:：]\s*([^\n)\]]+)""")
    private val NOISE = Regex("""\[(?:Web발신|웹발신|국외발신|국제발신)]|\(광고\)""")

    private data class DateHit(val date: LocalDate, val range: IntRange, val explicit: Boolean)
    private data class TimeHit(val time: LocalTime, val range: IntRange, val hasMarker: Boolean)

    /**
     * @param title 알림 제목
     * @param text 알림 본문
     * @param receivedAt 알림 수신 시각 (상대 날짜 계산 기준)
     * @return 날짜를 찾지 못했거나, 제외 대상이거나, 이미 지난 일정이면 null
     */
    fun parse(title: String, text: String, receivedAt: LocalDateTime): ParsedSchedule? {
        val full = listOf(title, text).filter { it.isNotBlank() }.joinToString("\n")
        if (full.isBlank()) return null
        if (EXCLUDE_KEYWORDS.any { full.contains(it, ignoreCase = true) }) return null

        val today = receivedAt.toLocalDate()
        val dateHit = findDates(full, today).firstOrNull() ?: return null
        val times = findTimes(full)

        // 날짜 표현 뒤(가까운 위치)에 나오는 시간을 우선, 없으면 문장 내 첫 시간
        val startHit = times.firstOrNull { it.range.first >= dateHit.range.last && it.range.first - dateHit.range.last <= 30 }
            ?: times.firstOrNull()
        val endHit = startHit?.let { start -> findEndTime(full, times, start) }

        val startTime = startHit?.time
        val endTime = endHit?.time?.takeIf { startTime != null && it.isAfter(startTime) }

        // 이미 지난 일정이거나 너무 먼 미래(1년 초과)는 제외
        val eventEnd = when {
            startTime == null -> dateHit.date.plusDays(1).atStartOfDay()
            else -> dateHit.date.atTime(endTime ?: startTime)
        }
        if (eventEnd.isBefore(receivedAt.minusHours(1))) return null
        if (dateHit.date.isAfter(today.plusDays(400))) return null

        val positives = POSITIVE_KEYWORDS.filter { full.contains(it) }
        val negatives = NEGATIVE_KEYWORDS.filter { full.contains(it) }

        var score = 0.3f
        if (dateHit.explicit) score += 0.1f
        if (startTime != null) score += 0.2f
        if (positives.isNotEmpty()) score += 0.35f
        score -= (negatives.size.coerceAtMost(2) * 0.4f)
        score = score.coerceIn(0f, 1f)

        return ParsedSchedule(
            date = dateHit.date,
            startTime = startTime,
            endTime = endTime,
            title = buildTitle(title, text, positives),
            location = LOCATION.find(full)?.groupValues?.get(1)?.trim()?.take(60)?.ifBlank { null },
            score = score,
            keywords = positives,
        )
    }

    // ---------------------------------------------------------------- 날짜

    private fun findDates(text: String, today: LocalDate): List<DateHit> {
        val hits = mutableListOf<DateHit>()
        fun overlaps(range: IntRange) = hits.any { it.range.first <= range.last && range.first <= it.range.last }
        fun add(range: IntRange, date: LocalDate?, explicit: Boolean) {
            if (date != null && !overlaps(range)) hits += DateHit(date, range, explicit)
        }

        FULL_DATE.findAll(text).forEach { m ->
            val (y, mo, d) = m.destructured
            add(m.range, safeDate(y.toInt(), mo.toInt(), d.toInt()), explicit = true)
        }
        MONTH_DAY_KR.findAll(text).forEach { m ->
            add(m.range, inferYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), today), explicit = true)
        }
        MONTH_DAY_SLASH.findAll(text).forEach { m ->
            add(m.range, inferYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), today), explicit = true)
        }
        MONTH_DAY_DOT_WEEKDAY.findAll(text).forEach { m ->
            add(m.range, inferYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), today), explicit = true)
        }
        DAY_ONLY.findAll(text).forEach { m ->
            add(m.range, inferMonth(m.groupValues[1].toInt(), today), explicit = true)
        }
        RELATIVE_DAY.findAll(text).forEach { m ->
            val offset = when (m.value) {
                "오늘", "금일" -> 0L
                "내일", "명일" -> 1L
                "모레" -> 2L
                else -> 3L
            }
            add(m.range, today.plusDays(offset), explicit = false)
        }
        WEEKDAY.findAll(text).forEach { m ->
            val prefix = m.groupValues[1].replace(" ", "")
            val dow = DayOfWeek.of(WEEKDAY_CHARS.indexOf(m.groupValues[2][0]) + 1)
            val date = when (prefix) {
                "이번주", "금주" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(dow))
                "다음주", "담주", "차주" -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(dow))
                else -> today.with(TemporalAdjusters.nextOrSame(dow))
            }
            add(m.range, date, explicit = false)
        }
        return hits.sortedBy { it.range.first }
    }

    private fun safeDate(year: Int, month: Int, day: Int): LocalDate? =
        runCatching { LocalDate.of(year, month, day) }.getOrNull()

    /** 연도가 없는 날짜: 수신일보다 30일 넘게 과거면 내년으로 본다 (12월에 받은 "1월 3일" 등). */
    private fun inferYear(month: Int, day: Int, today: LocalDate): LocalDate? {
        val date = safeDate(today.year, month, day) ?: return null
        return if (date.isBefore(today.minusDays(30))) date.plusYears(1) else date
    }

    /** "28일 오후 3시" 처럼 일만 있는 경우: 이번 달, 이미 지났으면 다음 달 */
    private fun inferMonth(day: Int, today: LocalDate): LocalDate? {
        val thisMonth = safeDate(today.year, today.monthValue, day)
        if (thisMonth != null && !thisMonth.isBefore(today)) return thisMonth
        val next = today.plusMonths(1)
        return safeDate(next.year, next.monthValue, day)
    }

    // ---------------------------------------------------------------- 시간

    private fun findTimes(text: String): List<TimeHit> {
        val hits = mutableListOf<TimeHit>()
        fun overlaps(range: IntRange) = hits.any { it.range.first <= range.last && range.first <= it.range.last }

        TIME_COLON.findAll(text).forEach { m ->
            val time = toTime(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3].toInt(), hourWord = false)
            if (time != null && !overlaps(m.range)) hits += TimeHit(time, m.range, m.groupValues[1].isNotEmpty())
        }
        TIME_HOUR.findAll(text).forEach { m ->
            val minute = when {
                m.groupValues[4].isNotEmpty() -> 30
                m.groupValues[3].isNotEmpty() -> m.groupValues[3].toInt()
                else -> 0
            }
            val time = toTime(m.groupValues[1], m.groupValues[2].toInt(), minute, hourWord = true)
            if (time != null && !overlaps(m.range)) hits += TimeHit(time, m.range, m.groupValues[1].isNotEmpty())
        }
        TIME_WORD.findAll(text).forEach { m ->
            val time = if (m.value == "정오") LocalTime.NOON else LocalTime.MIDNIGHT
            if (!overlaps(m.range)) hits += TimeHit(time, m.range, true)
        }
        return hits.sortedBy { it.range.first }
    }

    /**
     * 오전/오후 표시에 따라 24시간제로 변환한다.
     * 표시 없이 "3시" 처럼 쓰면 약속 문맥상 오후로 본다 (1~7시).
     */
    private fun toTime(marker: String, hour: Int, minute: Int, hourWord: Boolean): LocalTime? {
        if (hour > 24 || minute > 59) return null
        var h = hour
        when (marker.lowercase()) {
            "오후", "저녁", "밤", "pm" -> if (h < 12) h += 12
            "낮" -> if (h in 1..5) h += 12
            "오전", "아침", "새벽", "am" -> if (h == 12) h = 0
            else -> if (hourWord && h in 1..7) h += 12
        }
        if (h == 24) h = 0
        if (h > 23) return null
        return LocalTime.of(h, minute)
    }

    /** "14:00~16:00", "오후 2시부터 4시까지" 같은 범위의 종료 시각 */
    private fun findEndTime(text: String, times: List<TimeHit>, start: TimeHit): TimeHit? {
        val next = times.firstOrNull { it.range.first > start.range.last } ?: return null
        val between = text.substring(start.range.last + 1, next.range.first)
        if (!RANGE_SEPARATOR.matches(between)) return null
        // "2시~4시" 처럼 종료 시각에 오전/오후 표시가 없으면 시작 시각 기준으로 맞춘다.
        if (!next.hasMarker && next.time.isBefore(start.time) && next.time.hour < 12) {
            return next.copy(time = next.time.plusHours(12))
        }
        return next
    }

    // ---------------------------------------------------------------- 제목

    /**
     * 키워드가 들어 있는 줄에서 날짜·시간 표현을 지워 짧은 제목을 만든다.
     * 키워드가 없으면 알림 제목을 사용한다.
     */
    private fun buildTitle(title: String, text: String, keywords: List<String>): String {
        val lines = (listOf(title) + text.lines()).map { it.trim() }.filter { it.isNotEmpty() }
        val source = lines.firstOrNull { line -> keywords.any { line.contains(it) } }
            ?: title.takeIf { it.isNotBlank() }
            ?: lines.firstOrNull()
            ?: return "일정"
        var cleaned = NOISE.replace(source, " ")
        listOf(FULL_DATE, MONTH_DAY_KR, MONTH_DAY_SLASH, MONTH_DAY_DOT_WEEKDAY, DAY_ONLY, RELATIVE_DAY, WEEKDAY, TIME_COLON, TIME_HOUR, TIME_WORD)
            .forEach { cleaned = it.replace(cleaned, " ") }
        cleaned = cleaned
            .replace(Regex("""\(\s*\)"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', ',', '.', ':', '-', '~', '!', '에')
            .trim()
        if (cleaned.length < 2) cleaned = title.ifBlank { "일정" }
        return if (cleaned.length > MAX_TITLE_LENGTH) cleaned.take(MAX_TITLE_LENGTH - 1) + "…" else cleaned
    }
}
