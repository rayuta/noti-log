package com.example.notificationlog.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class KoreanScheduleParserTest {

    /** 기준 시각: 2026-11-27 (금) 14:00 */
    private val now = LocalDateTime.of(2026, 11, 27, 14, 0)

    private fun parse(title: String, text: String) = KoreanScheduleParser.parse(title, text, now)

    @Test
    fun hospitalReservation_absoluteDateAndPmTime() {
        val r = parse("OO내과", "[Web발신] 홍길동님 12월 3일(목) 오후 3시 30분 진료 예약이 확정되었습니다.")
        assertNotNull(r)
        r!!
        assertEquals(LocalDate.of(2026, 12, 3), r.date)
        assertEquals(LocalTime.of(15, 30), r.startTime)
        assertTrue(r.score >= 0.8f)
        assertTrue(r.title.contains("진료"))
        assertTrue(!r.title.contains("Web발신"))
    }

    @Test
    fun fullDateWithTimeRange() {
        val r = parse("회의 초대", "2026.12.01 14:00~15:30 주간 회의 (장소: 3층 대회의실)")!!
        assertEquals(LocalDate.of(2026, 12, 1), r.date)
        assertEquals(LocalTime.of(14, 0), r.startTime)
        assertEquals(LocalTime.of(15, 30), r.endTime)
        assertEquals("3층 대회의실", r.location)
    }

    @Test
    fun relativeTomorrowWithoutMarker_isAfternoon() {
        val r = parse("김철수", "내일 3시에 강남역에서 보자, 약속 잊지마")!!
        assertEquals(LocalDate.of(2026, 11, 28), r.date)
        assertEquals(LocalTime.of(15, 0), r.startTime)
    }

    @Test
    fun nextWeekWeekday() {
        // 2026-11-27 은 금요일 → 다음주 화요일 = 12월 1일
        val r = parse("미용실", "다음주 화요일 오전 11시 커트 예약 완료")!!
        assertEquals(LocalDate.of(2026, 12, 1), r.date)
        assertEquals(LocalTime.of(11, 0), r.startTime)
    }

    @Test
    fun rangeWithKoreanWords() {
        val r = parse("교육 안내", "11월 30일 오후 2시부터 4시까지 안전 교육이 진행됩니다")!!
        assertEquals(LocalTime.of(14, 0), r.startTime)
        assertEquals(LocalTime.of(16, 0), r.endTime)
    }

    @Test
    fun trainTicket_slashDate() {
        val r = parse("코레일", "12/24 08:30 서울→부산 KTX 101 승차권 예매가 완료되었습니다")!!
        assertEquals(LocalDate.of(2026, 12, 24), r.date)
        assertEquals(LocalTime.of(8, 30), r.startTime)
    }

    @Test
    fun yearRollover() {
        val dec = LocalDateTime.of(2026, 12, 20, 9, 0)
        val r = KoreanScheduleParser.parse("치과", "1월 5일 오전 10시 정기검진 예약", dec)!!
        assertEquals(LocalDate.of(2027, 1, 5), r.date)
    }

    @Test
    fun allDayWhenNoTime() {
        val r = parse("주민센터", "12월 10일 서류 제출 마감입니다")!!
        assertNull(r.startTime)
        assertTrue(r.isAllDay)
        assertTrue(r.score >= KoreanScheduleParser.CANDIDATE_THRESHOLD)
    }

    @Test
    fun promotion_scoresLow() {
        val r = parse("쇼핑몰", "(광고) 11월 30일 오후 6시까지 최대 70% 할인 쿠폰!")
        assertTrue(r == null || r.score < KoreanScheduleParser.CANDIDATE_THRESHOLD)
    }

    @Test
    fun otp_isExcluded() {
        assertNull(parse("은행", "인증번호 [123456] 내일까지 유효합니다"))
    }

    @Test
    fun pastEvent_isExcluded() {
        assertNull(parse("병원", "11월 20일 오후 2시 진료 예약 안내"))
    }

    @Test
    fun casualChat_isNotCandidate() {
        val r = parse("친구", "오늘따라 피곤하네 ㅋㅋ 2시간 잤어")
        assertTrue(r == null || r.score < KoreanScheduleParser.CANDIDATE_THRESHOLD)
    }

    @Test
    fun durationIsNotTime() {
        // "2시간" 은 시각이 아니다.
        val r = parse("알림", "내일 회의 2시간 진행")!!
        assertNull(r.startTime)
    }

    @Test
    fun weekdayDotDate() {
        val r = parse("공연", "12.5(토) 19:30 뮤지컬 예매 확정")!!
        assertEquals(LocalDate.of(2026, 12, 5), r.date)
        assertEquals(LocalTime.of(19, 30), r.startTime)
    }

    @Test
    fun noonWord() {
        val r = parse("모임", "모레 정오에 점심 모임")!!
        assertEquals(LocalDate.of(2026, 11, 29), r.date)
        assertEquals(LocalTime.NOON, r.startTime)
    }
}
