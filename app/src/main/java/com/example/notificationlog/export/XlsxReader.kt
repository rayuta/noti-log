package com.example.notificationlog.export

import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * 의존성 없는 XLSX 읽기 도구 (첫 번째 시트만).
 *
 * 이 앱이 내보낸 파일(inlineStr)뿐 아니라, Excel·구글 시트에서 다시 저장한 파일
 * (sharedStrings 공유 문자열, 서식 있는 텍스트)도 읽을 수 있다.
 * ZIP 안의 파일 순서와 상관없이 읽기 위해 임시 파일(ZipFile)로 연다.
 *
 * @param parserFactory 기기에서는 android.util.Xml.newPullParser(), 단위 테스트에서는 KXmlParser
 */
class XlsxReader(private val parserFactory: () -> XmlPullParser) {

    /** 각 행을 열 순서대로(빈 칸은 "") 돌려준다. 시트를 다 읽을 때까지 ZIP 파일을 열어 둔다. */
    fun rows(file: File): Sequence<List<String>> = sequence {
        val zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            throw IOException("XLSX 파일을 읽을 수 없습니다", e)
        }
        zip.use {
            val shared = zip.getEntry("xl/sharedStrings.xml")
                ?.let { entry -> zip.getInputStream(entry).use { readSharedStrings(it) } }
                .orEmpty()
            val sheet = zip.getEntry("xl/worksheets/sheet1.xml")
                ?: zip.entries().asSequence()
                    .filter { it.name.startsWith("xl/worksheets/") && it.name.endsWith(".xml") }
                    .minByOrNull { it.name }
                ?: throw IOException("엑셀 시트를 찾을 수 없습니다")
            zip.getInputStream(sheet).use { input -> yieldAll(readSheet(input, shared)) }
        }
    }

    private fun newParser(input: InputStream): XmlPullParser =
        parserFactory().apply { setInput(input, "UTF-8") }

    private fun XmlPullParser.localName(): String = name.substringAfter(':')

    /** 공유 문자열 표. 서식 있는 텍스트(<r><t>)는 이어 붙이고, 일본어 후리가나(<rPh>)는 제외한다. */
    private fun readSharedStrings(input: InputStream): List<String> {
        val p = newParser(input)
        val result = ArrayList<String>()
        var current: StringBuilder? = null
        var inText = false
        var phonetic = 0
        while (true) {
            when (p.next()) {
                XmlPullParser.START_TAG -> when (p.localName()) {
                    "si" -> current = StringBuilder()
                    "rPh" -> phonetic++
                    "t" -> inText = phonetic == 0
                }
                XmlPullParser.TEXT -> if (inText) current?.append(p.text)
                XmlPullParser.END_TAG -> when (p.localName()) {
                    "t" -> inText = false
                    "rPh" -> phonetic--
                    "si" -> { result += current?.toString().orEmpty(); current = null }
                }
                XmlPullParser.END_DOCUMENT -> return result
            }
        }
    }

    /** 시트를 스트리밍으로 읽어 행 단위로 돌려준다 (큰 파일도 메모리 사용이 일정). */
    private fun readSheet(input: InputStream, shared: List<String>): Sequence<List<String>> = sequence {
        val p = newParser(input)
        var row: MutableList<String>? = null
        var nextColumn = 0
        var column = 0
        var type: String? = null
        val value = StringBuilder()
        var inValue = false
        var inInline = false
        var inInlineText = false
        while (true) {
            when (p.next()) {
                XmlPullParser.START_TAG -> when (p.localName()) {
                    "row" -> { row = mutableListOf(); nextColumn = 0 }
                    "c" -> {
                        column = p.getAttributeValue(null, "r")?.let { columnIndex(it) } ?: nextColumn
                        type = p.getAttributeValue(null, "t")
                        value.setLength(0)
                    }
                    "v" -> inValue = true
                    "is" -> inInline = true
                    "t" -> inInlineText = inInline
                }
                XmlPullParser.TEXT -> if (inValue || inInlineText) value.append(p.text)
                XmlPullParser.END_TAG -> when (p.localName()) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "is" -> inInline = false
                    "c" -> {
                        val raw = value.toString()
                        val text = if (type == "s") raw.trim().toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty() else raw
                        row?.let { cells ->
                            while (cells.size < column) cells += ""
                            if (column < cells.size) cells[column] = text else cells += text
                        }
                        nextColumn = column + 1
                    }
                    "row" -> { row?.let { yield(it.toList()) }; row = null }
                }
                XmlPullParser.END_DOCUMENT -> return@sequence
            }
        }
    }

    companion object {
        /** "C12" → 2 (0부터 시작) */
        fun columnIndex(cellRef: String): Int? {
            var index = 0
            var seen = false
            for (ch in cellRef) {
                if (ch in 'A'..'Z') {
                    index = index * 26 + (ch - 'A' + 1)
                    seen = true
                } else {
                    break
                }
            }
            return if (seen) index - 1 else null
        }
    }
}
