package com.example.notificationlog.schedule

import android.util.Log
import com.example.notificationlog.data.local.ScheduleCandidateEntity
import com.example.notificationlog.data.repository.ScheduleRepository
import com.example.notificationlog.data.repository.SettingsRepository
import com.example.notificationlog.domain.AnalysisSource
import com.example.notificationlog.domain.CapturedNotification
import com.example.notificationlog.domain.ScheduleCandidate
import com.example.notificationlog.domain.ScheduleMode
import com.example.notificationlog.domain.ScheduleStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 캘린더 추가 결과 */
sealed interface AddResult {
    data class Added(val eventId: Long) : AddResult
    /** 권한이 없거나 캘린더를 고르지 않아 캘린더 앱 화면으로 넘겨야 함 */
    data object NeedsCalendarApp : AddResult
    data class Failed(val message: String) : AddResult
}

/**
 * 알림 → 일정 후보 → 캘린더 흐름을 조율한다.
 *
 * 1) 알림 수신(백그라운드): 규칙 기반 파서로 날짜·시간과 일정 키워드를 확인해 후보를 저장한다.
 *    Gemini Nano 를 쓸 수 있는 기기면 "분석 대기"로, 아니면 바로 "추천"으로 저장한다.
 * 2) 앱이 화면에 있을 때(포그라운드): 분석 대기 후보를 Gemini Nano 로 다시 분석한다.
 *    (Gemini Nano 는 백그라운드 사용이 막혀 있다.)
 * 3) 자동 추가 모드면 확신도가 높은 일정을 선택한 캘린더에 넣는다.
 */
class ScheduleDetector(
    private val repository: ScheduleRepository,
    private val settings: SettingsRepository,
    private val nano: GeminiNanoExtractor,
    private val calendar: CalendarWriter,
) {
    private val processMutex = Mutex()
    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** 알림이 기록된 직후 호출된다 (NotificationListenerService, 백그라운드). */
    suspend fun onNotificationRecorded(notificationId: Long, captured: CapturedNotification) {
        if (!settings.scheduleEnabledNow()) return
        val receivedAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(captured.postedAt), zone)
        val parsed = KoreanScheduleParser.parse(captured.title, captured.text, receivedAt) ?: return
        if (parsed.score < KoreanScheduleParser.CANDIDATE_THRESHOLD) return

        val waitForNano = settings.useNanoNow() && settings.nanoAvailableNow()
        val (start, end) = toMillis(parsed.date, parsed.startTime, parsed.endTime)
        val saved = repository.insert(
            ScheduleCandidateEntity(
                notificationId = notificationId,
                packageName = captured.packageName,
                appName = captured.appName,
                sourceTitle = captured.title,
                sourceText = captured.text.take(2000),
                receivedAt = captured.postedAt,
                title = parsed.title,
                startMillis = start,
                endMillis = end,
                allDay = parsed.isAllDay,
                location = parsed.location,
                confidence = parsed.score,
                analyzedBy = AnalysisSource.RULE.name,
                status = (if (waitForNano) ScheduleStatus.PENDING else ScheduleStatus.SUGGESTED).name,
                calendarEventId = null,
                dedupKey = ScheduleRepository.dedupKey(captured.packageName, start, parsed.isAllDay),
                createdAt = System.currentTimeMillis(),
            )
        ) ?: return
        // Gemini Nano 를 기다리지 않는 경우(미지원 기기 등) 규칙 결과로 바로 자동 추가를 시도한다.
        if (!waitForNano) maybeAutoAdd(saved)
    }

    /**
     * 분석 대기 후보를 Gemini Nano 로 분석한다. 반드시 앱이 화면에 있을 때 호출해야 한다.
     * @return 처리한 후보 수
     */
    suspend fun processPending(limit: Int = 20): Int = processMutex.withLock {
        if (!settings.scheduleEnabledNow()) return 0
        val useNano = settings.useNanoNow()
        val nanoReady = useNano && nano.refreshStatus() == NanoAvailability.AVAILABLE
        settings.setNanoAvailable(nanoReady)

        var processed = 0
        for (candidate in repository.pending(limit)) {
            if (!nanoReady) {
                // Nano 를 끄거나 사용할 수 없게 되면 규칙 결과를 그대로 추천으로 넘긴다.
                repository.setStatus(candidate.id, ScheduleStatus.SUGGESTED)
                maybeAutoAdd(candidate.copy(status = ScheduleStatus.SUGGESTED))
                processed++
                continue
            }
            val receivedAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(candidate.receivedAt), zone)
            val hint = KoreanScheduleParser.parse(candidate.sourceTitle, candidate.sourceText, receivedAt)
            val result = nano.extract(
                NanoInput(candidate.appName, candidate.sourceTitle, candidate.sourceText, receivedAt, hint)
            )
            when (result) {
                is NanoResult.Event -> {
                    val (start, end) = toMillis(result.date, result.startTime, result.endTime)
                    val updated = repository.updateAnalysis(
                        candidate,
                        title = result.title,
                        startMillis = start,
                        endMillis = end,
                        allDay = result.startTime == null,
                        location = result.location ?: candidate.location,
                        confidence = result.confidence,
                        source = AnalysisSource.NANO,
                        status = ScheduleStatus.SUGGESTED,
                    )
                    maybeAutoAdd(updated)
                }
                NanoResult.NotEvent -> repository.updateAnalysis(
                    candidate,
                    title = candidate.title,
                    startMillis = candidate.startMillis,
                    endMillis = candidate.endMillis,
                    allDay = candidate.allDay,
                    location = candidate.location,
                    confidence = 0f,
                    source = AnalysisSource.NANO,
                    status = ScheduleStatus.DISMISSED,
                )
                is NanoResult.Failed -> {
                    Log.i(TAG, "Gemini Nano 분석 실패: ${result.reason}")
                    // 백그라운드 전환·배터리 한도 등은 다음에 다시 시도한다.
                    if (result.stopBatch) break
                    repository.setStatus(candidate.id, ScheduleStatus.SUGGESTED)
                    maybeAutoAdd(candidate.copy(status = ScheduleStatus.SUGGESTED))
                }
            }
            processed++
        }
        processed
    }

    /** 사용자가 "캘린더에 추가"를 눌렀을 때 */
    suspend fun addToCalendar(candidate: ScheduleCandidate): AddResult {
        val calendarId = settings.scheduleCalendarIdNow()
        if (calendarId == null || !calendar.hasPermission()) return AddResult.NeedsCalendarApp
        val eventId = calendar.insert(calendarId, candidate)
            ?: return AddResult.Failed("캘린더에 추가하지 못했습니다")
        repository.setStatus(candidate.id, ScheduleStatus.ADDED, eventId)
        return AddResult.Added(eventId)
    }

    /** 캘린더 앱 화면으로 넘겨 추가한 경우 (저장 여부는 알 수 없으므로 추가됨으로 표시만 한다) */
    suspend fun markAddedViaCalendarApp(candidate: ScheduleCandidate) =
        repository.setStatus(candidate.id, ScheduleStatus.ADDED)

    suspend fun dismiss(candidate: ScheduleCandidate) = repository.setStatus(candidate.id, ScheduleStatus.DISMISSED)

    suspend fun restore(candidate: ScheduleCandidate) = repository.setStatus(candidate.id, ScheduleStatus.SUGGESTED)

    /** 자동 추가 모드 + 캘린더 선택 + 권한 + 높은 확신도 + 미래 일정일 때만 추가한다. */
    private suspend fun maybeAutoAdd(candidate: ScheduleCandidate) {
        if (candidate.status != ScheduleStatus.SUGGESTED) return
        if (settings.scheduleModeNow() != ScheduleMode.AUTO) return
        if (candidate.confidence < AUTO_ADD_THRESHOLD) return
        if (candidate.endMillis < System.currentTimeMillis()) return
        val calendarId = settings.scheduleCalendarIdNow() ?: return
        if (!calendar.hasPermission()) return
        val eventId = calendar.insert(calendarId, candidate) ?: return
        repository.setStatus(candidate.id, ScheduleStatus.ADDED, eventId)
    }

    /** 날짜/시각 → (시작, 종료) epoch millis. 종료가 없으면 시작 + 1시간, 종일이면 하루 */
    private fun toMillis(date: LocalDate, start: LocalTime?, end: LocalTime?): Pair<Long, Long> {
        if (start == null) {
            val s = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val e = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            return s to e
        }
        val s = date.atTime(start).atZone(zone)
        val e = if (end != null && end.isAfter(start)) date.atTime(end).atZone(zone) else s.plusHours(1)
        return s.toInstant().toEpochMilli() to e.toInstant().toEpochMilli()
    }

    companion object {
        private const val TAG = "ScheduleDetector"

        /** 자동 추가에 필요한 최소 확신도 */
        const val AUTO_ADD_THRESHOLD = 0.8f
    }
}
