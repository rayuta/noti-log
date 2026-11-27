package com.example.notificationlog.schedule

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.example.notificationlog.domain.ScheduleCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** 기기에 등록된 캘린더 (구글 계정, 삼성 계정, 내 기기 등) */
data class CalendarInfo(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    val color: Int,
    val isPrimary: Boolean,
) {
    /** 화면 표시용 계정 종류 */
    val accountLabel: String
        get() = when {
            accountType == "com.google" -> "Google"
            accountType.contains("samsung", ignoreCase = true) || accountType.contains("osp", ignoreCase = true) -> "Samsung"
            accountType == CalendarContract.ACCOUNT_TYPE_LOCAL -> "내 기기"
            else -> accountType.substringAfterLast('.')
        }
}

/**
 * Android 공용 캘린더 저장소(CalendarContract)에 일정을 넣는다.
 *
 * 삼성 캘린더와 구글 캘린더는 모두 이 저장소를 읽는다.
 * - 구글 계정 캘린더에 넣으면 구글 캘린더로 동기화되고 삼성 캘린더에도 보인다.
 * - 삼성 계정/내 기기 캘린더에 넣으면 삼성 캘린더에 보인다.
 * Google 계정 로그인이나 Calendar API 키는 필요 없다.
 */
class CalendarWriter(private val context: Context) {

    fun hasPermission(): Boolean = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /** 일정을 추가할 수 있는(쓰기 권한이 있는) 캘린더 목록 */
    suspend fun writableCalendars(): List<CalendarInfo> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${CalendarContract.Calendars.VISIBLE} = 1"
        val args = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        val result = mutableListOf<CalendarInfo>()
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, selection, args, null)
            ?.use { c ->
                while (c.moveToNext()) {
                    result += CalendarInfo(
                        id = c.getLong(0),
                        displayName = c.getString(1).orEmpty(),
                        accountName = c.getString(2).orEmpty(),
                        accountType = c.getString(3).orEmpty(),
                        color = c.getInt(4),
                        isPrimary = c.getInt(5) == 1,
                    )
                }
            }
        result.sortedWith(compareByDescending<CalendarInfo> { it.isPrimary }.thenBy { it.accountName })
    }

    /**
     * 선택한 캘린더에 일정을 바로 추가한다 (캘린더 권한 필요).
     * @return 생성된 일정 ID, 실패 시 null
     */
    suspend fun insert(calendarId: Long, candidate: ScheduleCandidate): Long? = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext null
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, candidate.title)
            put(CalendarContract.Events.DESCRIPTION, description(candidate))
            candidate.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            if (candidate.allDay) {
                // 종일 일정은 UTC 자정 기준으로 저장해야 한다.
                val (start, end) = allDayUtcRange(candidate)
                put(CalendarContract.Events.DTSTART, start)
                put(CalendarContract.Events.DTEND, end)
                put(CalendarContract.Events.ALL_DAY, 1)
                put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
            } else {
                put(CalendarContract.Events.DTSTART, candidate.startMillis)
                put(CalendarContract.Events.DTEND, candidate.endMillis)
                put(CalendarContract.Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
            }
        }
        try {
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?.let { ContentUris.parseId(it) }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 권한 없이 캘린더 앱의 "새 일정" 화면을 내용이 채워진 상태로 연다.
     * 사용자가 캘린더 앱에서 내용을 고치고 저장할 수 있다.
     */
    fun insertIntent(candidate: ScheduleCandidate): Intent =
        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, candidate.title)
            putExtra(CalendarContract.Events.DESCRIPTION, description(candidate))
            candidate.location?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, candidate.allDay)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, candidate.startMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, candidate.endMillis)
        }

    /** 추가된 일정을 캘린더 앱에서 연다. */
    fun viewIntent(eventId: Long): Intent =
        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId))

    private fun description(c: ScheduleCandidate): String =
        "알림 기록 앱이 알림에서 감지한 일정입니다.\n[${c.appName}] ${c.sourceTitle}\n${c.sourceText}".take(1000)

    private fun allDayUtcRange(c: ScheduleCandidate): Pair<Long, Long> {
        val date = Instant.ofEpochMilli(c.startMillis).atZone(ZoneId.systemDefault()).toLocalDate()
        val start = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return start to end
    }

    companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    }
}
