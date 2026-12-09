package com.example.notificationlog.domain

/** 저장된 알림 한 건 (UI/내보내기에서 사용하는 도메인 모델). */
data class NotificationItem(
    val id: Long,
    val postedAt: Long,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val category: String?,
    val channelId: String?,
    val isFavorite: Boolean,
)

/** NotificationListenerService 에서 추출한 원본 알림 정보 (저장 전 단계). */
data class CapturedNotification(
    val postedAt: Long,
    /** Notification.when 값. 같은 알림이 다시 게시될 때도 유지되므로 중복 판별에 사용한다. */
    val whenTime: Long,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val category: String?,
    val channelId: String?,
    val isOngoing: Boolean,
)

/** 사용자 키워드 필터. keywords 중 하나라도 제목/본문에 포함되면 일치한다. */
data class KeywordFilter(
    val id: Long = 0,
    val name: String,
    val keywords: List<String>,
    /** 비어 있으면 모든 앱 대상 */
    val targetPackages: Set<String> = emptySet(),
    val enabled: Boolean = true,
)

/** 설치된 앱 정보 */
data class AppInfo(val packageName: String, val label: String)

/** 알림이 저장된 적이 있는 앱과 저장 건수 */
data class RecordedApp(val packageName: String, val appName: String, val count: Int)

/** 앱별 기록 대상 모드 */
enum class RecordMode(val label: String, val description: String) {
    ALL("모든 앱 기록", "모든 앱의 알림을 기록합니다"),
    ALLOW_LIST("선택한 앱만 기록", "선택한 앱의 알림만 기록됩니다"),
    BLOCK_LIST("선택한 앱 제외", "선택한 앱의 알림은 기록되지 않습니다");

    companion object {
        fun fromName(name: String?): RecordMode = entries.firstOrNull { it.name == name } ?: ALL
    }
}

/** 보관 기간. days < 0 이면 무기한 */
enum class RetentionPeriod(val days: Int, val label: String) {
    DAYS_7(7, "7일"),
    DAYS_30(30, "30일"),
    DAYS_90(90, "90일"),
    MONTHS_6(180, "6개월"),
    YEAR_1(365, "1년"),
    FOREVER(-1, "무기한");

    val isForever: Boolean get() = days < 0

    companion object {
        val DEFAULT = DAYS_30
        fun fromDays(days: Int?): RetentionPeriod = entries.firstOrNull { it.days == days } ?: DEFAULT
    }
}

/**
 * 목록/검색/내보내기에서 공통으로 사용하는 조회 조건.
 * 화면에 보이는 조건 그대로 XLSX 로 내보낼 수 있도록 하나의 모델로 관리한다.
 */
data class NotificationQuery(
    val keyword: String = "",
    val packages: Set<String> = emptySet(),
    /** 포함 (>=) */
    val fromMillis: Long? = null,
    /** 미포함 (<) */
    val toMillis: Long? = null,
    val favoritesOnly: Boolean = false,
    val filter: KeywordFilter? = null,
) {
    /** 공백으로 구분된 검색어. 모든 단어가 포함되어야 한다 (AND). */
    val searchTerms: List<String>
        get() = keyword.trim().split(Regex("\\s+")).filter { it.isNotBlank() }

    /** 화면에서 강조 표시할 단어 목록 */
    val highlightTerms: List<String>
        get() = (searchTerms + filter?.keywords.orEmpty()).filter { it.isNotBlank() }.distinct()
}

/** Notification.category 값을 한국어로 표시한다. */
object NotificationCategories {
    private val labels = mapOf(
        "msg" to "메시지",
        "email" to "이메일",
        "call" to "전화",
        "event" to "일정",
        "promo" to "프로모션",
        "alarm" to "알람",
        "progress" to "진행 상태",
        "social" to "소셜",
        "err" to "오류",
        "transport" to "미디어",
        "sys" to "시스템",
        "service" to "서비스",
        "reminder" to "리마인더",
        "recommendation" to "추천",
        "status" to "상태",
        "navigation" to "내비게이션",
        "location_sharing" to "위치 공유",
        "stopwatch" to "스톱워치",
        "workout" to "운동",
        "missed_call" to "부재중 전화",
        "voicemail" to "음성 메시지",
    )

    /**
     * label() 의 역변환: "메시지 (채널: abc)" → ("msg", "abc").
     * 엑셀 복원 시 카테고리/채널 정보를 되살리는 데 쓴다.
     */
    fun parseLabel(label: String): Pair<String?, String?> {
        val text = label.trim()
        if (text.isEmpty()) return null to null
        CHANNEL_ONLY.matchEntire(text)?.let { return null to it.groupValues[1].trim() }
        val withChannel = WITH_CHANNEL.matchEntire(text)
        val categoryLabel = withChannel?.groupValues?.get(1)?.trim() ?: text
        val channel = withChannel?.groupValues?.get(2)?.trim()
        val code = labels.entries.firstOrNull { it.value == categoryLabel }?.key ?: categoryLabel
        return code.ifEmpty { null } to channel?.ifEmpty { null }
    }

    private val CHANNEL_ONLY = Regex("""채널:\s*(.*)""")
    private val WITH_CHANNEL = Regex("""(.*?)\s*\(채널:\s*(.*)\)""")

    fun label(category: String?, channelId: String?): String {
        val cat = category?.let { labels[it] ?: it }
        return when {
            cat != null && !channelId.isNullOrBlank() -> "$cat (채널: $channelId)"
            cat != null -> cat
            !channelId.isNullOrBlank() -> "채널: $channelId"
            else -> ""
        }
    }
}

/** 알림에서 감지한 일정 후보 */
data class ScheduleCandidate(
    val id: Long,
    val notificationId: Long,
    val packageName: String,
    val appName: String,
    val sourceTitle: String,
    val sourceText: String,
    val receivedAt: Long,
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val location: String?,
    /** 0.0 ~ 1.0 */
    val confidence: Float,
    val analyzedBy: AnalysisSource,
    val status: ScheduleStatus,
    val calendarEventId: Long?,
)

/** 일정 후보를 마지막으로 분석한 방식 */
enum class AnalysisSource(val label: String) {
    RULE("규칙"),
    NANO("Gemini Nano"),
}

enum class ScheduleStatus(val label: String) {
    /** 기기 내 AI(Gemini Nano) 분석 대기 - 앱이 화면에 있을 때 처리된다 */
    PENDING("분석 대기"),
    SUGGESTED("추천"),
    ADDED("추가됨"),
    DISMISSED("무시됨"),
}

/** 일정 감지 동작 방식 */
enum class ScheduleMode(val label: String, val description: String) {
    SUGGEST("추천만", "감지한 일정을 목록에 보여 주고, 사용자가 눌러서 캘린더에 추가합니다"),
    AUTO("확실한 일정 자동 추가", "확신도가 높은 일정은 선택한 캘린더에 바로 추가합니다");

    companion object {
        fun fromName(name: String?): ScheduleMode = entries.firstOrNull { it.name == name } ?: SUGGEST
    }
}
