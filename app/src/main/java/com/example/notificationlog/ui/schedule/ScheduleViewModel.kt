package com.example.notificationlog.ui.schedule

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.notificationlog.AppContainer
import com.example.notificationlog.NotificationLogApp
import com.example.notificationlog.domain.ScheduleCandidate
import com.example.notificationlog.domain.ScheduleMode
import com.example.notificationlog.domain.ScheduleStatus
import com.example.notificationlog.schedule.AddResult
import com.example.notificationlog.schedule.CalendarInfo
import com.example.notificationlog.schedule.ModelState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ScheduleUiEvent {
    data class Message(val text: String) : ScheduleUiEvent
    /** 캘린더 앱의 새 일정 화면을 연다 (권한이 없거나 캘린더를 고르지 않은 경우) */
    data class OpenCalendarApp(val intent: Intent, val candidate: ScheduleCandidate) : ScheduleUiEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModel(private val container: AppContainer) : ViewModel() {

    private val detector = container.scheduleDetector
    private val repository = container.scheduleRepository
    private val settings = container.settingsRepository
    private val calendar = container.calendarWriter
    private val llm = container.localLlm

    private val _filter = MutableStateFlow(ScheduleStatus.SUGGESTED)
    val filter: StateFlow<ScheduleStatus> = _filter.asStateFlow()

    val candidates: StateFlow<List<ScheduleCandidate>> = _filter
        .flatMapLatest { repository.observe(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val counts: StateFlow<Map<ScheduleStatus, Int>> = repository.observeCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val enabled: StateFlow<Boolean> = settings.scheduleEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val mode: StateFlow<ScheduleMode> = settings.scheduleMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScheduleMode.SUGGEST)
    val calendarId: StateFlow<Long?> = settings.scheduleCalendarId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val useLlm: StateFlow<Boolean> = settings.useLlm
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val modelState: StateFlow<ModelState> = llm.state

    private val _calendars = MutableStateFlow<List<CalendarInfo>>(emptyList())
    val calendars: StateFlow<List<CalendarInfo>> = _calendars.asStateFlow()

    private val _analyzing = MutableStateFlow(false)
    val analyzing: StateFlow<Boolean> = _analyzing.asStateFlow()

    private val _events = MutableSharedFlow<ScheduleUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<ScheduleUiEvent> = _events.asSharedFlow()

    fun hasCalendarPermission(): Boolean = calendar.hasPermission()

    fun setFilter(status: ScheduleStatus) {
        _filter.value = status
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { settings.setScheduleEnabled(value) }
    }

    fun setMode(value: ScheduleMode) {
        viewModelScope.launch { settings.setScheduleMode(value) }
    }

    fun setUseLlm(value: Boolean) {
        viewModelScope.launch { settings.setUseLlm(value) }
    }

    fun selectCalendar(info: CalendarInfo) {
        viewModelScope.launch { settings.setScheduleCalendarId(info.id) }
    }

    fun loadCalendars() {
        viewModelScope.launch { _calendars.value = calendar.writableCalendars() }
    }

    fun refreshModel() {
        viewModelScope.launch { llm.refresh() }
    }

    /** 사용자가 고른 모델 파일(.task)을 앱 안으로 복사한다. */
    fun importModel(uri: Uri) {
        viewModelScope.launch {
            llm.importModel(uri)
            if (llm.isInstalled()) {
                settings.setUseLlm(true)
                _events.emit(ScheduleUiEvent.Message("모델을 불러왔습니다. 대기 중인 알림을 분석합니다."))
                analyzeNow()
            }
        }
    }

    fun deleteModel() {
        viewModelScope.launch {
            llm.deleteModel()
            _events.emit(ScheduleUiEvent.Message("모델 파일을 삭제했습니다"))
        }
    }

    /** 분석 대기 후보를 지금 분석한다 (화면이 보이는 동안). */
    fun analyzeNow() {
        if (_analyzing.value) return
        viewModelScope.launch {
            _analyzing.value = true
            try {
                val count = detector.processPending()
                _events.emit(ScheduleUiEvent.Message(if (count > 0) "${count}건을 분석했습니다" else "분석할 알림이 없습니다"))
            } finally {
                _analyzing.value = false
            }
        }
    }

    fun addToCalendar(candidate: ScheduleCandidate) {
        viewModelScope.launch {
            when (val result = detector.addToCalendar(candidate)) {
                is AddResult.Added -> _events.emit(ScheduleUiEvent.Message("캘린더에 추가했습니다"))
                AddResult.NeedsCalendarApp ->
                    _events.emit(ScheduleUiEvent.OpenCalendarApp(calendar.insertIntent(candidate), candidate))
                is AddResult.Failed -> _events.emit(ScheduleUiEvent.Message(result.message))
            }
        }
    }

    fun markAddedViaCalendarApp(candidate: ScheduleCandidate) {
        viewModelScope.launch { detector.markAddedViaCalendarApp(candidate) }
    }

    fun viewIntent(eventId: Long): Intent = calendar.viewIntent(eventId)

    fun dismiss(candidate: ScheduleCandidate) {
        viewModelScope.launch { detector.dismiss(candidate) }
    }

    fun restore(candidate: ScheduleCandidate) {
        viewModelScope.launch { detector.restore(candidate) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as NotificationLogApp
                ScheduleViewModel(app.container)
            }
        }
    }
}
