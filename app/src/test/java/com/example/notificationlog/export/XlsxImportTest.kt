package com.example.notificationlog.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class XlsxImportTest {

    private val reader = XlsxReader { KXmlParser() }
    private val zone = ZoneId.of("Asia/Seoul")

    /** 이 앱의 내보내기 → 읽기 → 변환이 원래 값과 같아야 한다 (백업/복원 왕복). */
    @Test
    fun roundTrip_ownExportFormat() {
        val file = File.createTempFile("roundtrip", ".xlsx")
        try {
            FileOutputStream(file).use { out ->
                XlsxExporter.newWriter(out).use { w ->
                    w.writeRow(listOf("2026-10-27 07:44:01", "카카오톡", "com.kakao.talk", "홍길동 <단톡>", "내일 3시 & \"약속\"\n줄2 😀", "메시지 (채널: chat)", "Y"))
                    w.writeRow(listOf("2026-10-28 09:00:00", "문자", "com.samsung.android.messaging", "", "", "", "N"))
                }
            }
            val rows = reader.rows(file).toList()
            assertEquals(3, rows.size)
            val map = XlsxColumnMap.fromHeader(rows[0])
            assertNotNull(map)

            val first = NotificationXlsxImport.parseRow(rows[1], map!!, zone)!!
            assertEquals(LocalDateTime.of(2026, 10, 27, 7, 44, 1).atZone(zone).toInstant().toEpochMilli(), first.postedAt)
            assertEquals("카카오톡", first.appName)
            assertEquals("com.kakao.talk", first.packageName)
            assertEquals("홍길동 <단톡>", first.title)
            assertEquals("내일 3시 & \"약속\"\n줄2 😀", first.text)
            assertEquals("msg", first.category)
            assertEquals("chat", first.channelId)
            assertTrue(first.isFavorite)

            val second = NotificationXlsxImport.parseRow(rows[2], map, zone)!!
            assertEquals("", second.title)
            assertNull(second.category)
            assertFalse(second.isFavorite)
        } finally {
            file.delete()
        }
    }

    /** Excel 에서 다시 저장한 파일: 공유 문자열, 서식 있는 텍스트, 열 순서 변경, 날짜 일련번호 */
    @Test
    fun excelResavedFile_sharedStringsAndDateSerial() {
        val file = File.createTempFile("excel", ".xlsx")
        try {
            ZipOutputStream(FileOutputStream(file)).use { zip ->
                fun put(name: String, xml: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(xml.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                // 시트가 sharedStrings 보다 먼저 와도 읽을 수 있어야 한다.
                put(
                    "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="D1" t="s"><v>2</v></c><c r="E1" t="s"><v>3</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>4</v></c><c r="B2" s="1"><v>46322.5</v></c><c r="D2" t="s"><v>5</v></c><c r="E2" t="str"><v>Y</v></c></row>
                    </sheetData></worksheet>""",
                )
                put(
                    "xl/sharedStrings.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <si><t>패키지명</t></si><si><t>수신 시각</t></si><si><t>내용</t></si><si><t>즐겨찾기</t></si>
                    <si><t>com.example.bank</t></si>
                    <si><r><t>결제 </t></r><r><rPr><b/></rPr><t>완료</t></r><rPh><t>무시</t></rPh></si>
                    </sst>""",
                )
            }
            val rows = reader.rows(file).toList()
            val map = XlsxColumnMap.fromHeader(rows[0])!!
            assertEquals(1, map.time)
            assertEquals(0, map.packageName)
            assertNull(map.appName)

            val item = NotificationXlsxImport.parseRow(rows[1], map, zone)!!
            // 46322.5 = 2026-10-27 12:00
            assertEquals(LocalDateTime.of(2026, 10, 27, 12, 0).atZone(zone).toInstant().toEpochMilli(), item.postedAt)
            assertEquals("com.example.bank", item.packageName)
            assertEquals("com.example.bank", item.appName)
            assertEquals("결제 완료", item.text)
            assertTrue(item.isFavorite)
        } finally {
            file.delete()
        }
    }

    @Test
    fun unrelatedSheet_hasNoHeader() {
        assertNull(XlsxColumnMap.fromHeader(listOf("이름", "전화번호")))
    }

    @Test
    fun invalidTime_isFailedRow() {
        val map = XlsxColumnMap.fromHeader(listOf("수신 시각", "앱 이름"))!!
        assertNull(NotificationXlsxImport.parseRow(listOf("어제쯤", "카카오톡"), map, zone))
    }

    @Test
    fun columnIndex() {
        assertEquals(0, XlsxReader.columnIndex("A1"))
        assertEquals(25, XlsxReader.columnIndex("Z9"))
        assertEquals(26, XlsxReader.columnIndex("AA10"))
        assertNull(XlsxReader.columnIndex("12"))
    }
}
