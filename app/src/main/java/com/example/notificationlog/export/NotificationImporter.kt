package com.example.notificationlog.export

import android.content.Context
import android.net.Uri
import android.util.Xml
import androidx.room.withTransaction
import com.example.notificationlog.data.local.AppDatabase
import com.example.notificationlog.data.local.NotificationEntity
import com.example.notificationlog.data.repository.NotificationRepository
import com.example.notificationlog.data.repository.SettingsRepository
import com.example.notificationlog.domain.CapturedNotification
import com.example.notificationlog.domain.RetentionPeriod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.TimeUnit

data class ImportResult(
    /** 새로 복원한 건수 */
    val inserted: Int,
    /** 이미 있어서 건너뛴 건수 */
    val duplicates: Int,
    /** 수신 시각 등을 읽지 못한 행 */
    val failed: Int,
    /** 현재 보관 기간보다 오래되어 다음 자동 정리 때 삭제될 건수 (즐겨찾기 제외) */
    val olderThanRetention: Int,
    val retention: RetentionPeriod,
)

/**
 * 이전에 XLSX 로 내보낸 알림 기록을 다시 불러와 복원한다.
 *
 * - 앱 재설치, 기기 변경 시 백업/복원 용도. 파일은 사용자가 SAF 로 직접 고른다.
 * - 같은 파일을 여러 번 가져와도 (앱·제목·본문·수신 시각이 같은) 중복은 건너뛴다.
 * - 500건씩 트랜잭션으로 저장해 대량 복원도 빠르게 처리한다.
 */
class NotificationImporter(
    private val context: Context,
    private val database: AppDatabase,
    private val settings: SettingsRepository,
) {
    private val dao = database.notificationDao()

    suspend fun import(uri: Uri, onProgress: (Int) -> Unit = {}): ImportResult = withContext(Dispatchers.IO) {
        // ZIP 안의 파일 순서와 상관없이 읽기 위해 임시 파일로 복사 (앱 캐시, 복원 후 삭제)
        val temp = File.createTempFile("import_", ".xlsx", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("파일을 열 수 없습니다")
            input.use { src -> temp.outputStream().use { src.copyTo(it) } }

            val zone = ZoneId.systemDefault()
            val retention = settings.retentionNow()
            val cutoff = if (retention.isForever) null
            else System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retention.days.toLong())

            var columns: XlsxColumnMap? = null
            var inserted = 0
            var duplicates = 0
            var failed = 0
            var older = 0
            var processed = 0
            val batch = ArrayList<ImportedNotification>(BATCH_SIZE)

            suspend fun flush() {
                if (batch.isEmpty()) return
                database.withTransaction {
                    for (item in batch) {
                        if (saveIfNew(item)) {
                            inserted++
                            if (cutoff != null && item.postedAt < cutoff && !item.isFavorite) older++
                        } else {
                            duplicates++
                        }
                    }
                }
                batch.clear()
                onProgress(processed)
            }

            for (row in XlsxReader { Xml.newPullParser() }.rows(temp)) {
                if (row.all { it.isBlank() }) continue
                val map = columns
                if (map == null) {
                    // 첫 번째 비어 있지 않은 행은 헤더여야 한다.
                    columns = XlsxColumnMap.fromHeader(row)
                        ?: throw IOException("알림 기록 앱에서 내보낸 엑셀 파일이 아닙니다 (수신 시각/앱 이름 열을 찾을 수 없음)")
                    continue
                }
                processed++
                val item = NotificationXlsxImport.parseRow(row, map, zone)
                if (item == null) failed++ else batch += item
                if (batch.size >= BATCH_SIZE) flush()
            }
            flush()
            if (columns == null) throw IOException("엑셀 파일이 비어 있습니다")

            ImportResult(inserted, duplicates, failed, older, retention)
        } finally {
            temp.delete()
        }
    }

    /** @return 새로 저장했으면 true, 이미 있으면 false */
    private suspend fun saveIfNew(item: ImportedNotification): Boolean {
        // 내보내기 파일의 시각은 초 단위이므로 같은 초 안의 같은 알림을 중복으로 본다.
        val secondStart = item.postedAt - item.postedAt % 1000
        if (dao.existsSame(item.packageName, item.title, item.text, secondStart, secondStart + 999)) return false
        val hash = NotificationRepository.hashOf(
            CapturedNotification(
                postedAt = item.postedAt,
                whenTime = 0,
                packageName = item.packageName,
                appName = item.appName,
                title = item.title,
                text = item.text,
                category = item.category,
                channelId = item.channelId,
                isOngoing = false,
            )
        )
        val id = dao.insert(
            NotificationEntity(
                postedAt = item.postedAt,
                packageName = item.packageName,
                appName = item.appName,
                title = item.title,
                text = item.text,
                category = item.category,
                channelId = item.channelId,
                isFavorite = item.isFavorite,
                hash = hash,
            )
        )
        return id != -1L
    }

    private companion object {
        const val BATCH_SIZE = 500
    }
}
