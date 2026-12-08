package app.radspur.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.radspur.app
import app.radspur.data.Sport
import app.radspur.data.Tour
import app.radspur.data.TrackPoint
import app.radspur.find.UploadWorker
import app.radspur.sync.SyncWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import app.radspur.tracking.Gpx
import app.radspur.tracking.formatDuration
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ToursScreen(onOpen: (Long) -> Unit, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.app.prefs
    val tours by remember { ctx.app.db.tours().finishedTours() }.collectAsStateWithLifecycle(emptyList())
    var filter by rememberSaveable { mutableStateOf<Sport?>(null) }
    // Abgleich beim Öffnen; Zustand für den Aktualisieren-Indikator
    val work by remember { WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(SyncWorker.NOW) }
        .collectAsStateWithLifecycle(emptyList())
    val running = work.any { it.state == WorkInfo.State.RUNNING }
    var userRefresh by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (prefs.configured) SyncWorker.enqueue(ctx) }
    LaunchedEffect(running) { if (!running) userRefresh = false }
    PullToRefreshBox(
        isRefreshing = userRefresh && running,
        onRefresh = { if (prefs.configured) { userRefresh = true; SyncWorker.enqueue(ctx) } },
    ) {
        TourListContent(
            tours, filter, { filter = it }, onOpen, onAdd,
            syncInfo = syncInfo(prefs.configured, prefs.lastSyncShown, prefs.syncError, running),
        )
    }
}

/** Kurztext zum Abgleich für die Liste. */
fun syncInfo(configured: Boolean, last: Long, error: String, running: Boolean): String? = when {
    !configured -> null
    running -> "Gleiche mit Server ab …"
    error.isNotEmpty() -> "Abgleich fehlgeschlagen: $error"
    last > 0 -> "Abgeglichen ${dateTime(last).substringAfter(' ')} · zum Aktualisieren nach unten ziehen"
    else -> null
}

/** Filterchips „Alle / Rad / Laufen“. */
@Composable
fun SportFilter(filter: Sport?, onFilter: (Sport?) -> Unit, modifier: Modifier = Modifier) {
    // Seitlich verschiebbar statt zusammengequetscht, wenn der Platz nicht reicht
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(filter == null, { onFilter(null) }, label = { Text("Alle") })
        Sport.entries.forEach { sp ->
            FilterChip(
                filter == sp, { onFilter(sp) }, label = { Text(sp.label) },
                leadingIcon = { Icon(sp.icon, null, Modifier.size(18.dp)) },
            )
        }
    }
}

@Composable
fun TourListContent(
    tours: List<Tour>, filter: Sport?, onFilter: (Sport?) -> Unit, onOpen: (Long) -> Unit, onAdd: () -> Unit,
    syncInfo: String? = null,
) {
    val shown = if (filter == null) tours else tours.filter { it.sport == filter }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SportFilter(filter, onFilter, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            syncInfo?.let {
                Text(
                    it, Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (shown.isEmpty()) {
                // scrollbar, damit Herunterziehen auch bei leerer Liste funktioniert
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    Text("Noch keine Aufzeichnungen.", Modifier.padding(top = 120.dp))
                }
            } else {
                LazyColumn(
                    // unten Platz für den Knopf „Tour nachtragen“
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shown, key = { it.id }) { t -> TourCard(t) { onOpen(t.id) } }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = onAdd, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Tour nachtragen") },
        )
    }
}

private fun sourceLabel(t: Tour) = when (t.source) {
    Tour.SOURCE_MANUAL -> " · manuell"
    Tour.SOURCE_GPX -> " · GPX"
    else -> ""
}

@Composable
private fun TourCard(t: Tour, onClick: () -> Unit) {
    val run = t.sport == Sport.RUN
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(t.sport.icon, t.sport.label, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${km(t.distanceM)} · ${hours(t.movingS)} · " +
                        (if (run) avgPace(t.distanceM, t.movingS) else "Ø " + avgKmh(t.distanceM, t.movingS)) + sourceLabel(t),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                if (t.uploaded) Icons.Filled.CloudDone else Icons.Filled.CloudOff,
                contentDescription = if (t.uploaded) "hochgeladen" else "nicht hochgeladen",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
fun TourDetailScreen(id: Long, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val dao = ctx.app.db.tours()
    val scope = rememberCoroutineScope()
    val tour by remember(id) { dao.tourFlow(id) }.collectAsStateWithLifecycle(null)
    var points by remember { mutableStateOf<List<TrackPoint>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(id) { points = dao.points(id) }

    val t: Tour = tour ?: return
    TourDetailContent(
        tour = t,
        pointCount = points.size,
        canUpload = ctx.app.prefs.configured,
        onShare = { Gpx.share(ctx, t, points) },
        onUpload = { scope.launch { dao.update(t.copy(uploaded = false)); UploadWorker.enqueue(ctx) } },
        onDelete = { confirmDelete = true },
        map = { OsmMap(points.map { it.lat to it.lon }, follow = false, modifier = it) },
    )

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Aufzeichnung löschen?") },
        text = { Text("Die Tour wird auf dem Handy und am Server gelöscht – auch in der Weboberfläche und auf anderen Handys.") },
        confirmButton = {
            TextButton({
                confirmDelete = false
                scope.launch {
                    dao.delete(t)
                    // am Server löschen – beim nächsten Abgleich, auch wenn gerade kein Netz da ist
                    val prefs = ctx.app.prefs
                    if (prefs.configured) { prefs.pendingDeletes = prefs.pendingDeletes + t.clientId; SyncWorker.enqueue(ctx) }
                    onDeleted()
                }
            }) { Text("Löschen") }
        },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Abbrechen") } },
    )
}

@Composable
fun TourDetailContent(
    tour: Tour,
    pointCount: Int,
    canUpload: Boolean,
    onShare: () -> Unit,
    onUpload: () -> Unit,
    onDelete: () -> Unit,
    map: @Composable (Modifier) -> Unit,
) {
    val t = tour
    val run = t.sport == Sport.RUN
    val hasTrack = pointCount > 1
    Column(Modifier.fillMaxSize()) {
        if (hasTrack) map(Modifier.weight(1f).fillMaxWidth())
        else Box(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                if (t.source == Tour.SOURCE_MANUAL) "Von Hand eingetragen – ohne Streckenverlauf." else "Kein Streckenverlauf vorhanden.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Höchstens die halbe Höhe, damit die Karte sichtbar bleibt; bei Bedarf scrollen.
        Column(
            (if (hasTrack) Modifier.weight(1f, fill = false) else Modifier).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(t.sport.icon, t.sport.label, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        dateRange(t.startTs, t.endTs),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onDelete) {
                    Icon(Icons.Filled.Delete, "Löschen", tint = MaterialTheme.colorScheme.error)
                }
            }
            StatGrid(
                listOf(
                    "Distanz" to km(t.distanceM),
                    "Zeit" to formatDuration(t.movingS),
                    (if (run) "Ø Tempo" else "Ø") to (if (run) avgPace(t.distanceM, t.movingS) else avgKmh(t.distanceM, t.movingS)),
                    (if (run) "Top-Tempo" else "max") to (if (t.maxSpeed <= 0) "–" else if (run) pace(t.maxSpeed) else kmh(t.maxSpeed)),
                    "Anstieg" to "%.0f m".format(t.elevGain),
                    "Punkte" to (if (hasTrack) pointCount.toString() else "–"),
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onShare, Modifier.weight(1f), enabled = hasTrack) {
                    Text("GPX teilen", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onUpload, Modifier.weight(1f), enabled = canUpload) {
                    Text(if (t.uploaded) "Neu senden" else "Hochladen", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
