package com.fengkao.timetable.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.saveable.rememberSaveable
import com.fengkao.timetable.BuildConfig
import com.fengkao.timetable.data.local.AppSettings
import com.fengkao.timetable.ui.MainViewModel
import java.time.LocalDate
import com.fengkao.timetable.data.model.PeriodTime
import com.fengkao.timetable.ui.theme.*

private val TIME_REGEX = Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileEditors(editor: String?, settings: AppSettings, start: LocalDate, model: MainViewModel, dismiss: () -> Unit) {
    if (editor == "date") {
        val picker = rememberDatePickerState(initialSelectedDateMillis = start.toEpochDay() * 86_400_000L)
        DatePickerDialog(onDismissRequest = dismiss, confirmButton = {
            TextButton(onClick = { picker.selectedDateMillis?.let { model.setTermStartEpochDay(it / 86_400_000L) }; dismiss() }) { Text("确定") }
        }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }) {
            DatePicker(picker, title = { Text("第一周第一天", modifier = Modifier.padding(16.dp), color = InkDark) })
        }
    }
    if (editor == "periods") PeriodEditorDialog(
        initial = settings.periodTimes(),
        onDismiss = dismiss,
        onResetDefault = { model.resetPeriodTimesToDefault(); dismiss() },
    ) { model.setPeriodTimes(it); dismiss() }
    if (editor == "weeks") {
        var value by rememberSaveable(settings.termWeeks) { mutableStateOf(settings.termWeeks.toString()) }
        var error by remember { mutableStateOf(false) }
        val inferred = model.inferredTermWeeksFromSchedule()
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("学期周数") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value,
                        { value = it; error = false },
                        singleLine = true,
                        label = { Text("4–30 周") },
                        isError = error,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = {
                            when {
                                error -> Text("请输入 4–30 的整数")
                                inferred != null -> Text(
                                    "当前课表有课至第 $inferred 周（${if (settings.termWeeksManual) "当前为手动设置" else "已自动识别"}）"
                                )
                            }
                        },
                    )
                    if (inferred != null && (settings.termWeeksManual || settings.termWeeks != inferred)) {
                        TextButton(
                            onClick = {
                                model.resetTermWeeksAuto()
                                dismiss()
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        ) {
                            Text("按课表自动识别（$inferred 周）", color = BrandInk, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val weeks = value.toIntOrNull()
                    if (weeks != null && weeks in 4..30) {
                        model.setTermWeeks(weeks)
                        dismiss()
                    } else {
                        error = true
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
            containerColor = CardWhite,
        )
    }
    if (editor == "theme") {
        AlertDialog(onDismissRequest = dismiss, title = { Text("外观") }, text = {
            Column {
                ThemeMode.entries.forEach { mode ->
                    Row(Modifier.fillMaxWidth().clickable { model.setThemeMode(mode); dismiss() }
                        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = ThemeMode.of(settings.themeMode) == mode,
                            onClick = { model.setThemeMode(mode); dismiss() })
                        Text(mode.label, fontSize = 15.sp, color = InkDark)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } }, containerColor = CardWhite)
    }
    if (editor == "url") {
        var url by rememberSaveable { mutableStateOf(settings.baseUrl) }
        AlertDialog(onDismissRequest = dismiss, title = { Text("教务系统地址") }, text = {
            OutlinedTextField(url, { url = it }, singleLine = true, placeholder = { Text("https://jwxt.xxx.edu.cn") })
        }, confirmButton = { TextButton(onClick = { model.setBaseUrl(url.trim().removeSuffix("/")); dismiss() }) { Text("保存") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }, containerColor = CardWhite)
    }
    if (editor == "update_source") {
        var repo by rememberSaveable(settings.updateRepo) {
            mutableStateOf(settings.updateRepo.ifBlank { BuildConfig.UPDATE_REPO })
        }
        var mirror by rememberSaveable(settings.updateMirrorPrefix) {
            mutableStateOf(settings.updateMirrorPrefix)
        }
        var manifest by rememberSaveable(settings.updateManifestUrl) {
            mutableStateOf(settings.updateManifestUrl.ifBlank { BuildConfig.UPDATE_MANIFEST_URL })
        }
        AlertDialog(
            onDismissRequest = dismiss,
            containerColor = CardWhite,
            title = { Text("更新源与加速设置") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "支持填 GitHub 仓库（owner/repo），可选配静态 update.json 与下载镜像前缀。",
                        fontSize = 12.sp,
                        color = InkGray,
                    )
                    OutlinedTextField(
                        value = repo,
                        onValueChange = { repo = it },
                        singleLine = true,
                        label = { Text("GitHub 仓库（owner/repo）") },
                        placeholder = { Text("例如 yourname/muye-hmu") },
                    )
                    OutlinedTextField(
                        value = mirror,
                        onValueChange = { mirror = it },
                        singleLine = true,
                        label = { Text("下载加速前缀（可选）") },
                        placeholder = { Text("例如 https://gh-proxy.com/") },
                    )
                    OutlinedTextField(
                        value = manifest,
                        onValueChange = { manifest = it },
                        singleLine = true,
                        label = { Text("静态 update.json 地址（可选）") },
                        placeholder = { Text("https://.../update.json") },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.setUpdateConfig(repo, manifest, mirror)
                        dismiss()
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
        )
    }
}

@Composable
internal fun PeriodEditorDialog(
    initial: List<PeriodTime>,
    onDismiss: () -> Unit,
    onResetDefault: (() -> Unit)? = null,
    onSave: (List<PeriodTime>) -> Unit,
) {
    val periods = remember { initial.sortedBy { it.period } }
    val starts = remember { periods.map { it.startText() }.toMutableStateList() }
    val ends = remember { periods.map { it.endText() }.toMutableStateList() }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("作息时间", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "默认对齐学习通作息，共 12 节；缺失晚课节次自动补齐",
                    fontSize = 11.5.sp,
                    color = InkGray,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                periods.forEachIndexed { i, p ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("第${p.period}节", fontSize = 13.sp, color = InkMid, modifier = Modifier.width(52.dp))
                        OutlinedTextField(
                            value = starts[i],
                            onValueChange = { starts[i] = it },
                            singleLine = true,
                            modifier = Modifier.width(86.dp),
                            textStyle = MaterialTheme.typography.bodySmall,
                        )
                        Text("  –  ", fontSize = 13.sp, color = InkGray)
                        OutlinedTextField(
                            value = ends[i],
                            onValueChange = { ends[i] = it },
                            singleLine = true,
                            modifier = Modifier.width(86.dp),
                            textStyle = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val parsed = mutableListOf<PeriodTime>()
                for ((i, p) in periods.withIndex()) {
                    val sm = TIME_REGEX.matchEntire(starts[i].trim())
                    val em = TIME_REGEX.matchEntire(ends[i].trim())
                    if (sm == null || em == null) {
                        error = "时间格式应为 HH:mm，如 08:00"
                        return@TextButton
                    }
                    val sh = sm.groupValues[1].toInt()
                    val smMin = sm.groupValues[2].toInt()
                    val eh = em.groupValues[1].toInt()
                    val emMin = em.groupValues[2].toInt()
                    if (sh * 60 + smMin >= eh * 60 + emMin) {
                        error = "第${p.period}节开始时间须早于结束时间"
                        return@TextButton
                    }
                    parsed += PeriodTime(
                        period = p.period,
                        startHour = sh,
                        startMinute = smMin,
                        endHour = eh,
                        endMinute = emMin,
                    )
                }
                onSave(parsed)
            }) { Text("保存", color = BrandInk) }
        },
        dismissButton = {
            Row {
                if (onResetDefault != null) {
                    TextButton(onClick = onResetDefault) { Text("恢复默认", color = InkGray) }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
        containerColor = CardWhite,
        shape = RoundedCornerShape(20.dp),
    )
}
