package app.radspur.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.radspur.app
import app.radspur.data.Sport
import app.radspur.data.Tour
import app.radspur.export.GpxImport
import app.radspur.export.GpxImportException
import app.radspur.export.GpxImporter
import app.radspur.find.UploadWorker
import app.radspur.tracking.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Eingaben für eine von Hand nachgetragene Tour. */
data class ManualInput(
    val name: String = "",
    val sport: Sport = Sport.BIKE,
    val date: LocalDate = LocalDate.now(),
    val time: LocalTime = LocalTime.of(LocalTime.now().hour, 0),
    val km: String = "",
    val hours: String = "",
    val minutes: String = "",
    val elev: String = "0",
)

/** Prüft die Eingaben wie der Server; liefert Fehlertext oder die fertige Tour. */
fun ManualInput.toTour(zone: ZoneId = ZoneId.systemDefault(), now: Long = System.currentTimeMillis()): Result<Tour> {
    val dist = km.replace(',', '.').toDoubleOrNull()?.times(1000)
    val moving = (hours.ifBlank { "0" }.toLongOrNull() ?: -1) * 3600 + (minutes.ifBlank { "0" }.toLongOrNull() ?: -1) * 60
    val e = elev.ifBlank { "0" }.toDoubleOrNull()
    val start = LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
    val err = when {
        dist == null || dist < 100 || dist > 1_000_000 -> "Distanz muss zwischen 0,1 und 1000 km liegen"
        moving < 60 || moving > 48 * 3600 -> "Zeit muss zwischen 1 Minute und 48 Stunden liegen"
        dist / moving > 30 -> "Distanz und Zeit ergeben über 108 km/h – bitte prüfen"
        e == null || e < 0 || e > 20000 -> "Höhenmeter müssen zwischen 0 und 20 000 liegen"
        start > now + 24 * 3600_000L -> "Datum liegt in der Zukunft"
        else -> null
    }
    if (err != null) return Result.failure(IllegalArgumentException(err))
    return Result.success(
        Tour(
            clientId = "manual-" + UUID.randomUUID(), name = name.trim().take(100).ifEmpty { GpxImporter.defaultName(sport, start, zone) },
            startTs = start, endTs = start + moving * 1000, distanceM = Math.round(dist!!).toDouble(), movingS = moving,
            elevGain = e!!, type = sport.id, source = Tour.SOURCE_MANUAL,
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTourScreen(onSaved: (Long) -> Unit) {
    val ctx = LocalContext.current
    val dao = ctx.app.db.tours()
    val scope = rememberCoroutineScope()
    var mode by remember { mutableIntStateOf(0) }
    var manual by remember { mutableStateOf(ManualInput()) }
    var manualError by remember { mutableStateOf<String?>(null) }
    var gpx by remember { mutableStateOf<GpxImport?>(null) }
    var gpxUri by remember { mutableStateOf<Uri?>(null) }
    var gpxSport by remember { mutableStateOf(Sport.BIKE) }
    var gpxName by remember { mutableStateOf("") }
    var gpxMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }

    fun afterSave(id: Long) {
        if (ctx.app.prefs.autoUpload && ctx.app.prefs.configured) UploadWorker.enqueue(ctx)
        onSaved(id)
    }

    suspend fun readGpx(uri: Uri, sport: Sport?, name: String?) = withContext(Dispatchers.IO) {
        ctx.contentResolver.openInputStream(uri)!!.use { GpxImporter.read(it, sport, name) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; gpxMsg = null; gpx = null
        scope.launch {
            try {
                val r = readGpx(uri, null, null)
                gpx = r; gpxUri = uri; gpxSport = r.detectedSport; gpxName = r.tour.name
            } catch (e: GpxImportException) { gpxMsg = e.message } catch (e: Exception) { gpxMsg = "Datei konnte nicht gelesen werden" }
            busy = false
        }
    }

    AddTourContent(
        mode = mode, onMode = { mode = it },
        manual = manual, onManual = { manual = it; manualError = null }, manualError = manualError,
        onPickDate = { pickDate = true }, onPickTime = { pickTime = true },
        onSaveManual = {
            manual.toTour().fold(
                onSuccess = { t -> busy = true; scope.launch { val id = dao.insert(t); busy = false; afterSave(id) } },
                onFailure = { manualError = it.message },
            )
        },
        gpx = gpx, gpxSport = gpxSport, onGpxSport = { gpxSport = it }, gpxName = gpxName, onGpxName = { gpxName = it },
        gpxMessage = gpxMsg, busy = busy,
        onPickFile = { picker.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream", "*/*")) },
        onSaveGpx = {
            val uri = gpxUri ?: return@AddTourContent
            busy = true
            scope.launch {
                try {
                    // Neu einlesen mit gewählter Sportart (Plausibilitätsgrenzen) und Name
                    val r = readGpx(uri, gpxSport, gpxName)
                    if (dao.countByClientId(r.tour.clientId) > 0) gpxMsg = "Diese Datei ist bereits vorhanden."
                    else afterSave(dao.insertWithPoints(r.tour, r.points))
                } catch (e: Exception) { gpxMsg = e.message ?: "Fehler beim Speichern" }
                busy = false
            }
        },
    )

    if (pickDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = manual.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton({
                    state.selectedDateMillis?.let { manual = manual.copy(date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ pickDate = false }) { Text("Abbrechen") } },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(manual.time.hour, manual.time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            title = { Text("Startzeit") },
            text = { TimePicker(state) },
            confirmButton = { TextButton({ manual = manual.copy(time = LocalTime.of(state.hour, state.minute)); pickTime = false }) { Text("OK") } },
            dismissButton = { TextButton({ pickTime = false }) { Text("Abbrechen") } },
        )
    }
}

/** Reine Darstellung (für Screenshot-Tests). */
@Composable
fun AddTourContent(
    mode: Int, onMode: (Int) -> Unit,
    manual: ManualInput, onManual: (ManualInput) -> Unit, manualError: String?,
    onPickDate: () -> Unit, onPickTime: () -> Unit, onSaveManual: () -> Unit,
    gpx: GpxImport?, gpxSport: Sport, onGpxSport: (Sport) -> Unit, gpxName: String, onGpxName: (String) -> Unit,
    gpxMessage: String?, busy: Boolean, onPickFile: () -> Unit, onSaveGpx: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Tour nachtragen", style = MaterialTheme.typography.titleLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Von Hand", "GPX-Datei").forEachIndexed { i, l ->
                SegmentedButton(mode == i, { onMode(i) }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) }
            }
        }
        if (mode == 0) {
            OutlinedTextField(manual.name, { onManual(manual.copy(name = it)) }, Modifier.fillMaxWidth(),
                label = { Text("Name (optional)") }, singleLine = true)
            SportChooser(manual.sport) { onManual(manual.copy(sport = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PickerField("Datum", manual.date.format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMAN)),
                    Icons.Filled.CalendarMonth, onPickDate, Modifier.weight(1.4f))
                PickerField("Startzeit", manual.time.format(DateTimeFormatter.ofPattern("HH:mm")),
                    Icons.Filled.Schedule, onPickTime, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumField("km", manual.km, { onManual(manual.copy(km = it)) }, Modifier.weight(1.2f), decimal = true)
                NumField("Std.", manual.hours, { onManual(manual.copy(hours = it)) }, Modifier.weight(1f))
                NumField("Min.", manual.minutes, { onManual(manual.copy(minutes = it)) }, Modifier.weight(1f))
            }
            NumField("Höhenmeter", manual.elev, { onManual(manual.copy(elev = it)) }, Modifier.fillMaxWidth())
            manualError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onSaveManual, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !busy) { Text("Tour speichern") }
        } else {
            Text(
                "GPX-Datei vom Radcomputer, aus Garmin Connect, Strava oder Zwift auswählen. " +
                    "Distanz, Zeit und Höhenmeter werden aus dem Track berechnet.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onPickFile, Modifier.fillMaxWidth(), enabled = !busy) {
                Icon(Icons.Filled.FileOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Datei auswählen")
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            gpx?.let { g ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(gpxName, onGpxName, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                        SportChooser(gpxSport, onGpxSport)
                        Text(dateRange(g.tour.startTs, g.tour.endTs), style = MaterialTheme.typography.bodyMedium)
                        StatGrid(
                            listOf(
                                "Distanz" to km(g.tour.distanceM),
                                "Zeit" to formatDuration(g.tour.movingS),
                                "Anstieg" to "%.0f m".format(g.tour.elevGain),
                            )
                        )
                        Text("${g.points.size} Punkte", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onSaveGpx, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !busy) { Text("Tour speichern") }
                    }
                }
            }
            gpxMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun SportChooser(selected: Sport, onSelect: (Sport) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Sport.entries.forEachIndexed { i, sp ->
            SegmentedButton(
                selected = sp == selected, onClick = { onSelect(sp) },
                shape = SegmentedButtonDefaults.itemShape(i, Sport.entries.size),
                icon = { Icon(sp.icon, null, Modifier.size(18.dp)) },
            ) { Text(sp.label, maxLines = 1) }
        }
    }
}

@Composable
private fun PickerField(label: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit, modifier: Modifier) {
    // Nicht editierbares Feld, das beim Antippen den Auswahldialog öffnet
    Box(modifier) {
        OutlinedTextField(value, {}, Modifier.fillMaxWidth(), label = { Text(label) }, readOnly = true, singleLine = true,
            trailingIcon = { Icon(icon, null) })
        Box(Modifier.matchParentSize().clickable(onClick = onClick))
    }
}

@Composable
private fun NumField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier, decimal: Boolean = false) {
    OutlinedTextField(
        value, { v -> if (v.all { it.isDigit() || (decimal && (it == ',' || it == '.')) } && v.length <= 7) onChange(v) },
        modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
    )
}
