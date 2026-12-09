package com.example.notificationlog.data.repository

import com.example.notificationlog.data.local.SettingDao
import com.example.notificationlog.data.local.SettingEntity
import com.example.notificationlog.domain.RecordMode
import com.example.notificationlog.domain.RetentionPeriod
import com.example.notificationlog.domain.ScheduleMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Room 의 settings 테이블에 저장되는 앱 설정. 재부팅/재설치 전까지 유지된다. */
class SettingsRepository(private val dao: SettingDao) {

    val retention: Flow<RetentionPeriod> =
        dao.observe(KEY_RETENTION).map { RetentionPeriod.fromDays(it?.toIntOrNull()) }

    val recordMode: Flow<RecordMode> = dao.observe(KEY_RECORD_MODE).map { RecordMode.fromName(it) }

    /** 음악 재생·다운로드 진행률 등 "진행 중(고정)" 알림 제외 여부. 기본값: 제외 */
    val excludeOngoing: Flow<Boolean> = dao.observe(KEY_EXCLUDE_ONGOING).map { it?.toBooleanStrictOrNull() ?: true }

    /** 첫 실행 개인정보 안내를 확인했는지 여부 */
    val onboardingDone: Flow<Boolean> = dao.observe(KEY_ONBOARDING_DONE).map { it == "true" }

    // ---- 일정 감지 ----

    /** 알림에서 일정 감지 사용 여부 (기본: 켜짐, 모든 분석은 기기 안에서 수행) */
    val scheduleEnabled: Flow<Boolean> = dao.observe(KEY_SCHEDULE_ENABLED).map { it?.toBooleanStrictOrNull() ?: true }
    val scheduleMode: Flow<ScheduleMode> = dao.observe(KEY_SCHEDULE_MODE).map { ScheduleMode.fromName(it) }
    /** 일정을 저장할 캘린더 ID (CalendarContract.Calendars._ID). null 이면 미선택 */
    val scheduleCalendarId: Flow<Long?> = dao.observe(KEY_SCHEDULE_CALENDAR).map { it?.toLongOrNull() }
    /** 기기 내 AI 모델 사용 여부 (모델 파일을 불러온 경우에만 실제로 사용) */
    val useLlm: Flow<Boolean> = dao.observe(KEY_USE_LLM).map { it?.toBooleanStrictOrNull() ?: true }

    suspend fun scheduleEnabledNow(): Boolean = dao.get(KEY_SCHEDULE_ENABLED)?.toBooleanStrictOrNull() ?: true
    suspend fun scheduleModeNow(): ScheduleMode = ScheduleMode.fromName(dao.get(KEY_SCHEDULE_MODE))
    suspend fun scheduleCalendarIdNow(): Long? = dao.get(KEY_SCHEDULE_CALENDAR)?.toLongOrNull()
    suspend fun useLlmNow(): Boolean = dao.get(KEY_USE_LLM)?.toBooleanStrictOrNull() ?: true
    /** 앱 내부 저장소에 복사한 모델 파일 경로 */
    suspend fun llmModelPathNow(): String? = dao.get(KEY_LLM_MODEL_PATH)?.ifBlank { null }

    suspend fun setScheduleEnabled(enabled: Boolean) = put(KEY_SCHEDULE_ENABLED, enabled.toString())
    suspend fun setScheduleMode(mode: ScheduleMode) = put(KEY_SCHEDULE_MODE, mode.name)
    suspend fun setScheduleCalendarId(id: Long) = put(KEY_SCHEDULE_CALENDAR, id.toString())
    suspend fun setUseLlm(use: Boolean) = put(KEY_USE_LLM, use.toString())
    suspend fun setLlmModelPath(path: String) = put(KEY_LLM_MODEL_PATH, path)
    suspend fun clearLlmModelPath() = put(KEY_LLM_MODEL_PATH, "")

    suspend fun retentionNow(): RetentionPeriod = RetentionPeriod.fromDays(dao.get(KEY_RETENTION)?.toIntOrNull())
    suspend fun recordModeNow(): RecordMode = RecordMode.fromName(dao.get(KEY_RECORD_MODE))
    suspend fun excludeOngoingNow(): Boolean = dao.get(KEY_EXCLUDE_ONGOING)?.toBooleanStrictOrNull() ?: true

    suspend fun setRetention(period: RetentionPeriod) = put(KEY_RETENTION, period.days.toString())
    suspend fun setRecordMode(mode: RecordMode) = put(KEY_RECORD_MODE, mode.name)
    suspend fun setExcludeOngoing(exclude: Boolean) = put(KEY_EXCLUDE_ONGOING, exclude.toString())
    suspend fun setOnboardingDone() = put(KEY_ONBOARDING_DONE, "true")

    private suspend fun put(key: String, value: String) = dao.put(SettingEntity(key, value))

    private companion object {
        const val KEY_RETENTION = "retention_days"
        const val KEY_RECORD_MODE = "record_mode"
        const val KEY_EXCLUDE_ONGOING = "exclude_ongoing"
        const val KEY_ONBOARDING_DONE = "onboarding_done"
        const val KEY_SCHEDULE_ENABLED = "schedule_enabled"
        const val KEY_SCHEDULE_MODE = "schedule_mode"
        const val KEY_SCHEDULE_CALENDAR = "schedule_calendar_id"
        const val KEY_USE_LLM = "schedule_use_llm"
        const val KEY_LLM_MODEL_PATH = "llm_model_path"
    }
}
