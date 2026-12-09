package com.example.notificationlog.data.repository

import com.example.notificationlog.data.local.ScheduleCandidateDao
import com.example.notificationlog.data.local.ScheduleCandidateEntity
import com.example.notificationlog.domain.AnalysisSource
import com.example.notificationlog.domain.ScheduleCandidate
import com.example.notificationlog.domain.ScheduleStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

/** 알림에서 감지한 일정 후보 저장소 */
class ScheduleRepository(private val dao: ScheduleCandidateDao) {

    fun observe(status: ScheduleStatus): Flow<List<ScheduleCandidate>> =
        dao.observeByStatus(status.name).map { list -> list.map { it.toDomain() } }

    fun observeCounts(): Flow<Map<ScheduleStatus, Int>> = dao.observeStatusCounts().map { rows ->
        rows.mapNotNull { row ->
            ScheduleStatus.entries.firstOrNull { it.name == row.status }?.let { it to row.count }
        }.toMap()
    }

    /** @return 새로 저장된 후보, 같은 일정이 이미 있으면 null */
    suspend fun insert(entity: ScheduleCandidateEntity): ScheduleCandidate? {
        val id = dao.insert(entity)
        return if (id == -1L) null else entity.copy(id = id).toDomain()
    }

    suspend fun pending(limit: Int): List<ScheduleCandidate> =
        dao.listByStatus(ScheduleStatus.PENDING.name, limit).map { it.toDomain() }

    suspend fun get(id: Long): ScheduleCandidate? = dao.getById(id)?.toDomain()

    /** 분석 결과로 후보 내용을 갱신한다. 갱신된 일정이 다른 후보와 겹치면 중복으로 보고 숨긴다. */
    suspend fun updateAnalysis(
        candidate: ScheduleCandidate,
        title: String,
        startMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        location: String?,
        confidence: Float,
        source: AnalysisSource,
        status: ScheduleStatus,
    ): ScheduleCandidate {
        val entity = dao.getById(candidate.id) ?: return candidate
        val key = dedupKey(entity.packageName, startMillis, allDay)
        val duplicated = dao.existsKey(key, entity.id)
        val updated = entity.copy(
            title = title,
            startMillis = startMillis,
            endMillis = endMillis,
            allDay = allDay,
            location = location,
            confidence = confidence,
            analyzedBy = source.name,
            status = if (duplicated) ScheduleStatus.DISMISSED.name else status.name,
            dedupKey = if (duplicated) entity.dedupKey else key,
        )
        dao.update(updated)
        return updated.toDomain()
    }

    suspend fun setStatus(id: Long, status: ScheduleStatus, calendarEventId: Long? = null) =
        dao.updateStatus(id, status.name, calendarEventId)

    /** 일정이 끝난 지 30일 지난 후보 정리 */
    suspend fun cleanup(now: Long = System.currentTimeMillis()): Int =
        dao.deleteEndedBefore(now - TimeUnit.DAYS.toMillis(30))

    suspend fun deleteAll() = dao.deleteAll()

    companion object {
        /** 같은 앱에서 온 같은 시각의 일정은 하나로 본다 (리마인더 알림 중복 방지). */
        fun dedupKey(packageName: String, startMillis: Long, allDay: Boolean): String =
            "$packageName|${startMillis / 60_000}|${if (allDay) "D" else "T"}"
    }

    private fun ScheduleCandidateEntity.toDomain() = ScheduleCandidate(
        id = id,
        notificationId = notificationId,
        packageName = packageName,
        appName = appName,
        sourceTitle = sourceTitle,
        sourceText = sourceText,
        receivedAt = receivedAt,
        title = title,
        startMillis = startMillis,
        endMillis = endMillis,
        allDay = allDay,
        location = location,
        confidence = confidence,
        // 이전 버전(Gemini Nano)으로 분석한 기록("NANO")도 AI 모델 분석으로 표시
        analyzedBy = if (analyzedBy == "NANO") AnalysisSource.LLM
        else AnalysisSource.entries.firstOrNull { it.name == analyzedBy } ?: AnalysisSource.RULE,
        status = ScheduleStatus.entries.firstOrNull { it.name == status } ?: ScheduleStatus.SUGGESTED,
        calendarEventId = calendarEventId,
    )
}
