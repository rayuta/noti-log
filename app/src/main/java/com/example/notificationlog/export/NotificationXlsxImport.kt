package com.example.notificationlog.export

import com.example.notificationlog.domain.NotificationCategories
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** 엑셀에서 읽은 알림 한 건 */
data class ImportedNotification(
    val postedAt: Long,
    val appName: String,
    val packageName: String,
    val title: String,
    val text: String,
    val category: String?,
    val channelId: String?,
    val isFavorite: Boolean,
)

/** 헤더 행에서 찾은 열 위치 */
data class XlsxColumnMap(
    val time: Int,
    val appName: Int?,
    val packageName: Int?,
    val title: Int?,
    val text: Int?,
    val category: Int?,
    val favorite: Int?,
) {
    companion object {
        /**
         * 이 앱이 내보낸 엑셀의 헤더(수신 시각/앱 이름/패키지명/제목/내용/카테고리/즐겨찾기)를 찾는다.
         * 엑셀에서 열 순서를 바꿨어도 헤더 이름으로 찾으므로 괜찮다.
         * @return 수신 시각과 (앱 이름 또는 패키지명) 열이 없으면 null
         */
        fun fromHeader(header: List<String>): XlsxColumnMap? {
            val normalized = header.map { it.replace(" ", "").trim().lowercase() }
            fun find(vararg names: String): Int? =
                normalized.indexOfFirst { it in names }.takeIf { it >= 0 }

            val time = find("수신시각", "시각", "postedat", "time") ?: return null
            val app = find("앱이름", "앱", "appname", "app")
            val pkg = find("패키지명", "패키지", "packagename", "package")
            if (app == null && pkg == null) return null
            return XlsxColumnMap(
                time = time,
                appName = app,
                packageName = pkg,
                title = find("제목", "title"),
                text = find("내용", "본문", "text", "content"),
                category = find("카테고리", "category"),
                favorite = find("즐겨찾기", "favorite"),
            )
        }
    }
}

/** 엑셀 행 → 알림 변환 (내보내기 형식의 역변환) */
object NotificationXlsxImport {

    private val TIME_FORMATS = listOf(
        "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm",
        "yyyy.MM.dd HH:mm:ss", "yyyy.MM.dd HH:mm", "yyyy-MM-dd'T'HH:mm:ss",
    ).map { DateTimeFormatter.ofPattern(it) }

    /** 엑셀 날짜 일련번호의 기준일 (1900 날짜 체계) */
    private val EXCEL_EPOCH: LocalDateTime = LocalDateTime.of(1899, 12, 30, 0, 0)

    /** @return 수신 시각을 해석할 수 없으면 null (오류 행) */
    fun parseRow(row: List<String>, columns: XlsxColumnMap, zone: ZoneId): ImportedNotification? {
        fun cell(index: Int?): String = index?.let { row.getOrNull(it) }?.trim().orEmpty()

        val time = parseTime(cell(columns.time)) ?: return null
        val packageName = cell(columns.packageName)
        val appName = cell(columns.appName)
        if (packageName.isEmpty() && appName.isEmpty()) return null
        val (category, channelId) = NotificationCategories.parseLabel(cell(columns.category))
        return ImportedNotification(
            postedAt = time.atZone(zone).toInstant().toEpochMilli(),
            appName = appName.ifEmpty { packageName },
            packageName = packageName.ifEmpty { appName },
            title = cell(columns.title),
            text = cell(columns.text),
            category = category,
            channelId = channelId,
            isFavorite = cell(columns.favorite).uppercase() in setOf("Y", "YES", "TRUE", "1", "O", "★"),
        )
    }

    /** "2026-10-27 07:44:01" 같은 문자열, 또는 엑셀이 날짜로 바꿔 저장한 일련번호(45958.32…) */
    fun parseTime(value: String): LocalDateTime? {
        if (value.isBlank()) return null
        for (format in TIME_FORMATS) {
            try {
                return LocalDateTime.parse(value, format)
            } catch (_: DateTimeParseException) {
            }
        }
        val serial = value.toDoubleOrNull() ?: return null
        if (serial < 1 || serial > 100_000) return null
        val seconds = Math.round(serial * 86_400)
        return EXCEL_EPOCH.plusSeconds(seconds)
    }
}
