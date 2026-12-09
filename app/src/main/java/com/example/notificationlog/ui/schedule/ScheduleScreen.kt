@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.notificationlog.ui.schedule

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.notificationlog.domain.AnalysisSource
import com.example.notificationlog.domain.ScheduleCandidate
import com.example.notificationlog.domain.ScheduleMode
import com.example.notificationlog.domain.ScheduleStatus
import com.example.notificationlog.schedule.CalendarInfo
import com.example.notificationlog.schedule.CalendarWriter
import com.example.notificationlog.schedule.LocalLlmExtractor
import com.example.notificationlog.schedule.ModelState
import com.example.notificationlog.schedule.ModelStatus
import com.example.notificationlog.ui.common.AppIcon
import com.example.notificationlog.ui.common.CenterMessage
import com.example.notificationlog.ui.common.Formatters

/** 일정 탭: 알림에서 감지한 일정 후보 확인 → 캘린더 추가 */
@Composable
fun ScheduleScreen(viewModel: ScheduleViewModel = viewModel(factory = ScheduleViewModel.Factory)) {
    val context = LocalContext.current
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val candidates by viewModel.candidates.collectAsStateWithLifecycle()
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val useLlm by viewModel.useLlm.collectAsStateWithLifecycle()
    val modelState by viewModel.modelState.collectAsStateWithLifecycle()
    // 모델 파일(.task) 선택. 파일 관리자마다 형식 표시가 달라 모든 파일을 허용하고 확장자로 확인한다.
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importModel(uri)
    }
    val analyzing by viewModel.analyzing.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettings by remember { mutableStateOf(false) }

    // 캘린더 앱 "새 일정" 화면에서 돌아오면 추가됨으로 표시
    var pendingAppAdd by remember { mutableStateOf<ScheduleCandidate?>(null) }
    val calendarAppLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingAppAdd?.let { viewModel.markAddedViaCalendarApp(it) }
        pendingAppAdd = null
    }

    LaunchedEffect(Unit) {
        viewModel.refreshModel()
        viewModel.events.collect { event ->
            when (event) {
                is ScheduleUiEvent.Message -> snackbarHostState.showSnackbar(event.text)
                is ScheduleUiEvent.OpenCalendarApp -> try {
                    pendingAppAdd = event.candidate
                    calendarAppLauncher.launch(event.intent)
                } catch (_: ActivityNotFoundException) {
                    pendingAppAdd = null
                    Toast.makeText(context, "캘린더 앱을 찾을 수 없습니다", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("일정") },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "일정 감지 설정")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (!enabled) {
                item(key = "disabled") {
                    InfoCard(
                        title = "일정 감지가 꺼져 있습니다",
                        body = "켜면 알림에서 예약·예매·회의 같은 일정을 찾아 캘린더에 넣을 수 있습니다. 분석은 모두 기기 안에서 이뤄집니다.",
                        action = "켜기",
                        onAction = { viewModel.setEnabled(true) },
                    )
                }
            }
            item(key = "model") {
                ModelCard(
                    state = modelState,
                    useLlm = useLlm,
                    pendingCount = counts[ScheduleStatus.PENDING] ?: 0,
                    analyzing = analyzing,
                    onImport = { modelPicker.launch(arrayOf("*/*")) },
                    onDelete = viewModel::deleteModel,
                    onOpenUrl = { url ->
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "브라우저를 찾을 수 없습니다", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onAnalyze = viewModel::analyzeNow,
                )
            }
            item(key = "filters") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(ScheduleStatus.SUGGESTED, ScheduleStatus.PENDING, ScheduleStatus.ADDED, ScheduleStatus.DISMISSED)
                        .forEach { status ->
                            FilterChip(
                                selected = filter == status,
                                onClick = { viewModel.setFilter(status) },
                                label = { Text("${status.label} ${counts[status] ?: 0}") },
                            )
                        }
                }
            }
            if (candidates.isEmpty()) {
                item(key = "empty") {
                    CenterMessage(
                        when (filter) {
                            ScheduleStatus.SUGGESTED -> "추천할 일정이 없습니다.\n날짜·시간이 있는 예약·예매·회의 알림이 오면 여기에 표시됩니다."
                            ScheduleStatus.PENDING -> "분석을 기다리는 알림이 없습니다."
                            ScheduleStatus.ADDED -> "캘린더에 추가한 일정이 없습니다."
                            ScheduleStatus.DISMISSED -> "무시한 일정이 없습니다."
                        }
                    )
                }
            }
            items(candidates, key = { it.id }) { candidate ->
                CandidateCard(
                    candidate = candidate,
                    onAdd = { viewModel.addToCalendar(candidate) },
                    onDismiss = { viewModel.dismiss(candidate) },
                    onRestore = { viewModel.restore(candidate) },
                    onView = { eventId ->
                        try {
                            context.startActivity(viewModel.viewIntent(eventId))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "캘린더 앱을 찾을 수 없습니다", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }

    if (showSettings) {
        ScheduleSettingsDialog(viewModel = viewModel, onDismiss = { showSettings = false })
    }
}

@Composable
private fun InfoCard(title: String, body: String, action: String? = null, onAction: () -> Unit = {}) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            if (action != null) Button(onClick = onAction) { Text(action) }
        }
    }
}

/**
 * 기기 내 AI 모델 카드.
 * 모델 파일은 사용자가 브라우저로 Hugging Face 에서 내려받고, "모델 파일 불러오기"로 앱 안에 복사한다.
 */
@Composable
private fun ModelCard(
    state: ModelState,
    useLlm: Boolean,
    pendingCount: Int,
    analyzing: Boolean,
    onImport: () -> Unit,
    onDelete: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onAnalyze: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    val mb = 1024 * 1024
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("기기 내 AI 모델", style = MaterialTheme.typography.titleSmall)
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            when (state.status) {
                ModelStatus.IMPORTING -> {
                    Text("${state.fileName} 복사 중…", style = MaterialTheme.typography.bodyMedium)
                    if (state.sizeBytes > 0) {
                        val fraction = (state.copiedBytes.toFloat() / state.sizeBytes).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Text("${state.copiedBytes / mb} / ${state.sizeBytes / mb} MB", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("${state.copiedBytes / mb} MB", style = MaterialTheme.typography.bodySmall)
                    }
                }
                ModelStatus.READY -> {
                    Text(
                        "${state.fileName} (${state.sizeBytes / mb} MB)" + if (!useLlm) " · 사용 안 함" else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "알림 내용은 기기 밖으로 나가지 않습니다. 앱을 열 때 대기 중인 알림을 분석합니다 (한 건에 수 초).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (useLlm) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("분석 대기 ${pendingCount}건", Modifier.weight(1f))
                            OutlinedButton(onClick = onAnalyze, enabled = !analyzing && pendingCount > 0) {
                                Text(if (analyzing) "분석 중…" else "지금 분석")
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onImport) { Text("다른 모델로 교체") }
                        TextButton(onClick = { confirmDelete = true }) { Text("모델 삭제") }
                    }
                }
                ModelStatus.NOT_INSTALLED -> {
                    Text(
                        "지금은 규칙 기반으로 분석합니다. AI 모델 파일을 넣으면 더 정확하게 일정을 찾습니다.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "1) 아래에서 모델을 브라우저로 내려받고  2) '모델 파일 불러오기'로 받은 .task 파일을 고르세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LocalLlmExtractor.RECOMMENDED.forEach { model ->
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${model.name} · ${model.sizeLabel}", style = MaterialTheme.typography.bodyMedium)
                                Text(model.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { onOpenUrl(model.url) }) { Text("받기") }
                        }
                    }
                    HorizontalDivider()
                    Button(onClick = onImport) { Text("모델 파일 불러오기") }
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("모델 삭제") },
            text = { Text("앱 안에 복사한 모델 파일을 삭제합니다. 일정 감지는 규칙 기반으로 계속 동작합니다.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("삭제") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun CandidateCard(
    candidate: ScheduleCandidate,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
    onRestore: () -> Unit,
    onView: (Long) -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(candidate.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                Formatters.scheduleRange(candidate.startMillis, candidate.endMillis, candidate.allDay),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            candidate.location?.let { Text("장소: $it", style = MaterialTheme.typography.bodyMedium) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(candidate.packageName, candidate.appName, size = 20.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    "${candidate.appName} · ${candidate.sourceTitle} ${candidate.sourceText}".trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = {},
                    label = {
                        val who = if (candidate.analyzedBy == AnalysisSource.LLM) "AI" else "규칙"
                        Text("$who ${(candidate.confidence * 100).toInt()}%")
                    },
                )
                Spacer(Modifier.weight(1f))
                when (candidate.status) {
                    ScheduleStatus.SUGGESTED, ScheduleStatus.PENDING -> {
                        TextButton(onClick = onDismiss) { Text("무시") }
                        Button(onClick = onAdd) { Text("캘린더에 추가") }
                    }
                    ScheduleStatus.ADDED -> candidate.calendarEventId?.let { eventId ->
                        OutlinedButton(onClick = { onView(eventId) }) { Text("캘린더에서 보기") }
                    }
                    ScheduleStatus.DISMISSED -> OutlinedButton(onClick = onRestore) { Text("다시 추천") }
                }
            }
        }
    }
}

/** 일정 감지 설정: 사용 여부, AI 모델, 자동 추가 모드, 저장할 캘린더 */
@Composable
private fun ScheduleSettingsDialog(viewModel: ScheduleViewModel, onDismiss: () -> Unit) {
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val useLlm by viewModel.useLlm.collectAsStateWithLifecycle()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val calendarId by viewModel.calendarId.collectAsStateWithLifecycle()
    val calendars by viewModel.calendars.collectAsStateWithLifecycle()
    var showCalendarPicker by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) {
            viewModel.loadCalendars()
            showCalendarPicker = true
        }
    }
    val pickCalendar = {
        if (viewModel.hasCalendarPermission()) {
            viewModel.loadCalendars()
            showCalendarPicker = true
        } else {
            permissionLauncher.launch(CalendarWriter.PERMISSIONS)
        }
    }

    LaunchedEffect(Unit) { if (viewModel.hasCalendarPermission()) viewModel.loadCalendars() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("일정 감지 설정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SwitchRow("알림에서 일정 감지", enabled, viewModel::setEnabled)
                SwitchRow("기기 내 AI 모델 사용", useLlm, viewModel::setUseLlm)
                Text(
                    "모델 파일을 불러온 경우에만 동작하며, 없으면 규칙 기반으로 분석합니다. 어느 쪽이든 알림 내용은 기기 밖으로 나가지 않습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Text("추가 방식", style = MaterialTheme.typography.labelLarge)
                ScheduleMode.entries.forEach { option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = option == mode,
                                role = Role.RadioButton,
                                onClick = {
                                    viewModel.setMode(option)
                                    if (option == ScheduleMode.AUTO && calendarId == null) pickCalendar()
                                },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == mode, onClick = null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(option.label)
                            Text(option.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                HorizontalDivider()
                Text("저장할 캘린더", style = MaterialTheme.typography.labelLarge)
                val selected = calendars.firstOrNull { it.id == calendarId }
                Text(
                    when {
                        selected != null -> "${selected.displayName} (${selected.accountLabel} · ${selected.accountName})"
                        calendarId != null -> "선택됨 (캘린더 권한을 확인하세요)"
                        else -> "선택 안 함 · '캘린더에 추가'를 누르면 캘린더 앱 화면이 열립니다"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = pickCalendar) { Text("캘린더 선택") }
                Text(
                    "구글 계정 캘린더를 고르면 구글 캘린더와 삼성 캘린더 모두에 표시됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
    )

    if (showCalendarPicker) {
        CalendarPickerDialog(
            calendars = calendars,
            selectedId = calendarId,
            onSelect = { viewModel.selectCalendar(it); showCalendarPicker = false },
            onDismiss = { showCalendarPicker = false },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CalendarPickerDialog(
    calendars: List<CalendarInfo>,
    selectedId: Long?,
    onSelect: (CalendarInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("캘린더 선택") },
        text = {
            if (calendars.isEmpty()) {
                Text("일정을 추가할 수 있는 캘린더가 없습니다. 캘린더 앱에서 계정을 추가하거나 동기화를 확인하세요.")
            } else {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(calendars, key = { it.id }) { cal ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(cal) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = cal.id == selectedId, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(cal.color)))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(cal.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${cal.accountLabel} · ${cal.accountName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
    )
}
