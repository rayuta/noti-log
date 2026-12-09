package com.example.notificationlog.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class SchedulePromptTest {

    private val input = LlmInput("OO내과", "진료 예약", "12월 3일 오후 3시 30분 진료 예약 확정", LocalDateTime.of(2026, 11, 27, 14, 0), null)

    @Test
    fun formatByModelFileName() {
        assertEquals(PromptFormat.GEMMA, PromptFormat.forModelFile("gemma3-1b-it-int4.task"))
        assertEquals(PromptFormat.CHATML, PromptFormat.forModelFile("Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"))

        val gemma = SchedulePrompt.format(PromptFormat.GEMMA, input)
        assertTrue(gemma.startsWith("<start_of_turn>user\n"))
        assertTrue(gemma.endsWith("<start_of_turn>model\n"))
        assertTrue(gemma.contains("기준 시각: 2026-11-27"))

        val chatml = SchedulePrompt.format(PromptFormat.CHATML, input)
        assertTrue(chatml.startsWith("<|im_start|>system\n"))
        assertTrue(chatml.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun parseEvent_withCodeFenceAndChatter() {
        val raw = """좋습니다.
```json
{"is_event": true, "title": "내과 진료", "date": "2026-12-03", "start_time": "15:30", "end_time": null, "location": null, "confidence": 0.92}
```"""
        val r = SchedulePrompt.parseResponse(raw) as LlmResult.Event
        assertEquals("내과 진료", r.title)
        assertEquals(LocalDate.of(2026, 12, 3), r.date)
        assertEquals(LocalTime.of(15, 30), r.startTime)
        assertNull(r.endTime)
        assertNull(r.location)
        assertEquals(0.92f, r.confidence, 0.001f)
    }

    @Test
    fun parseNotEvent() {
        assertEquals(LlmResult.NotEvent, SchedulePrompt.parseResponse("""{"is_event": false}"""))
    }

    @Test
    fun parseGarbage_returnsNull() {
        assertNull(SchedulePrompt.parseResponse("모르겠습니다"))
        assertNull(SchedulePrompt.parseResponse("""{"is_event": true, "date": "다음주"}"""))
    }
}
