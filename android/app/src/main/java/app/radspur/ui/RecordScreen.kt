package app.radspur.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.radspur.data.Sport
import app.radspur.tracking.ActiveRoute
import app.radspur.tracking.GuideState
import app.radspur.tracking.GuidedRoute
import app.radspur.tracking.LiveTrack
import app.radspur.tracking.RouteGuide
import app.radspur.tracking.TrackStatus
import app.radspur.tracking.TrackingService
import app.radspur.tracking.formatDuration

@Composable
fun RecordScreen() {
    val ctx = LocalContext.current
    val s by TrackingService.state.collectAsStateWithLifecycle()
    val guided by ActiveRoute.route.collectAsStateWithLifecycle()
    val guide by ActiveRoute.guide.collectAsStateWithLifecycle()
    var sport by rememberSaveable { mutableStateOf(Sport.BIKE) }
    var routeTab by rememberSaveable { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    var permDenied by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Perms.location(ctx)) TrackingService.send(ctx, TrackingService.ACTION_START, sport) else permDenied = true
    }

    // Reiter „Route“: Schnellplanung (nur solange nicht aufgezeichnet wird)
    if (routeTab && s.status == TrackStatus.IDLE) {
        RoutePanel(
            tabs = { ModeTabs(null, { sport = it; routeTab = false }, {}) },
            onGo = { sp -> sport = sp; routeTab = false; launcher.launch(Perms.foreground) },
        )
        return
    }

    RecordContent(
        state = s,
        selectedSport = sport,
        onSelectSport = { sport = it },
        onSelectRoute = { routeTab = true },
        permDenied = permDenied,
        onStart = { launcher.launch(Perms.foreground) },
        onPause = { TrackingService.send(ctx, TrackingService.ACTION_PAUSE) },
        onResume = { TrackingService.send(ctx, TrackingService.ACTION_RESUME) },
        onStop = { confirmStop = true },
        map = { OsmMap(s.path, follow = true, modifier = it, planned = guided?.route?.track.orEmpty()) },
        guided = guided,
        guide = guide,
        onToggleVoice = { guided?.let { g -> ActiveRoute.setVoice(ctx, !g.voice) } },
        onEndRoute = { ActiveRoute.clear(ctx) },
    )

    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text(if (s.sport == Sport.RUN) "Lauf beenden?" else "Tour beenden?") },
        text = { Text("Die Aufzeichnung wird gespeichert und – falls eingestellt – zum Server hochgeladen.") },
        confirmButton = {
            TextButton({ confirmStop = false; TrackingService.send(ctx, TrackingService.ACTION_STOP) }) { Text("Beenden") }
        },
        dismissButton = { TextButton({ confirmStop = false }) { Text("Abbrechen") } },
    )
}

/** Reine Darstellung (ohne Service/Berechtigungen), damit sie auch in Tests gerendert werden kann. */
@Composable
fun RecordContent(
    state: LiveTrack,
    selectedSport: Sport,
    onSelectSport: (Sport) -> Unit,
    permDenied: Boolean,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    map: @Composable (Modifier) -> Unit,
    onSelectRoute: () -> Unit = {},
    guided: GuidedRoute? = null,
    guide: GuideState? = null,
    onToggleVoice: () -> Unit = {},
    onEndRoute: () -> Unit = {},
) {
    val idle = state.status == TrackStatus.IDLE
    val sport = if (idle) selectedSport else state.sport
    val run = sport == Sport.RUN

    Column(Modifier.fillMaxSize()) {
        map(Modifier.weight(1f).fillMaxWidth())

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (guided != null) GuideCard(guided, guide, onToggleVoice, onEndRoute)
            if (idle && guided == null) ModeTabs(selectedSport, onSelectSport, onSelectRoute)

            // displayMedium bringt eine zur Schriftgröße passende Zeilenhöhe mit;
            // eine bloße fontSize erbt die Zeilenhöhe des Fließtexts und wird oben abgeschnitten.
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    when {
                        idle -> "–"
                        run -> pace(state.speed)
                        else -> kmh(state.speed)
                    },
                    style = MaterialTheme.typography.displayMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    if (run) "aktuelles Tempo" else "aktuelle Geschwindigkeit",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            StatGrid(
                listOf(
                    "Distanz" to km(state.distanceM),
                    "Zeit" to formatDuration(state.movingS),
                    (if (run) "Ø Tempo" else "Ø") to (if (run) avgPace(state.distanceM, state.movingS) else avgKmh(state.distanceM, state.movingS)),
                    (if (run) "Top-Tempo" else "max") to (if (run) pace(state.maxSpeed) else kmh(state.maxSpeed)),
                    "Anstieg" to "%.0f m".format(state.elevGain),
                    "GPS" to (state.accuracy?.let { "±%.0f m".format(it) } ?: "–"),
                )
            )

            if (permDenied) Text(
                "Ohne Standortberechtigung ist keine Aufzeichnung möglich.",
                color = MaterialTheme.colorScheme.error,
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val btn = Modifier.weight(1f).heightIn(min = 56.dp)
                when (state.status) {
                    TrackStatus.IDLE -> Button(onStart, btn) { Text(if (run) "Lauf starten" else "Radtour starten") }
                    TrackStatus.RECORDING -> {
                        OutlinedButton(onPause, btn) { Text("Pause") }
                        Button(onStop, btn) { Text("Beenden") }
                    }
                    TrackStatus.PAUSED -> {
                        Button(onResume, btn) { Text("Weiter") }
                        OutlinedButton(onStop, btn) { Text("Beenden") }
                    }
                }
            }
        }
    }
}

/** Reiter des Startbildschirms: Rad, Laufen (aufzeichnen) und Route (planen). selected = null → Route. */
@Composable
fun ModeTabs(selected: Sport?, onSelectSport: (Sport) -> Unit, onSelectRoute: () -> Unit) {
    val recordable = Sport.entries.filter { it.recordable }
    val n = recordable.size + 1
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        recordable.forEachIndexed { i, sp ->
            SegmentedButton(
                selected = sp == selected,
                onClick = { onSelectSport(sp) },
                shape = SegmentedButtonDefaults.itemShape(i, n),
                icon = { Icon(sp.icon, null) },
            ) { Text(sp.label, maxLines = 1) }
        }
        SegmentedButton(
            selected = selected == null,
            onClick = onSelectRoute,
            shape = SegmentedButtonDefaults.itemShape(n - 1, n),
            icon = { Icon(Icons.Filled.Route, null) },
        ) { Text("Route", maxLines = 1) }
    }
}

/** Navigationskarte über den Werten: nächste Abbiegung, Entfernung, Ziel; Ton an/aus, Führung beenden. */
@Composable
fun GuideCard(g: GuidedRoute, st: GuideState?, onToggleVoice: () -> Unit, onEnd: () -> Unit) {
    val warn = st?.offRoute == true
    val colors = if (warn) CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        else CardDefaults.cardColors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    Card(colors = colors, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when {
                    st == null || !st.started -> Icons.Filled.Route
                    st.arrived -> Icons.Filled.Flag
                    warn -> Icons.Filled.WrongLocation
                    else -> turnIcon(st.next?.cmd)
                }, null, Modifier.size(40.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val (big, small) = when {
                    st == null -> g.name to "Warte auf GPS …"
                    st.arrived -> "Ziel erreicht" to g.name
                    warn -> "Route verlassen" to "Zurück zur blauen Linie"
                    !st.started -> "Zum Start" to "${g.name} · ${RouteGuide.shown(g.route.distanceM)}"
                    st.next != null -> RouteGuide.shown(st.distToNext) to st.next.text
                    else -> RouteGuide.shown(st.remaining) to "bis zum Ziel"
                }
                Text(big, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(small, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (st != null && st.started && !st.arrived && !warn && st.next != null) Text(
                    "noch ${RouteGuide.shown(st.remaining)} · ${g.name}", style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            IconButton(onToggleVoice) {
                Icon(if (g.voice) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    if (g.voice) "Sprachansage aus" else "Sprachansage an")
            }
            IconButton(onEnd) { Icon(Icons.Filled.Close, "Route beenden") }
        }
    }
}

fun turnIcon(cmd: String?) = when (cmd) {
    "TL" -> Icons.Filled.TurnLeft
    "TR" -> Icons.Filled.TurnRight
    "TSLL" -> Icons.Filled.TurnSlightLeft
    "TSLR" -> Icons.Filled.TurnSlightRight
    "TSHL" -> Icons.Filled.TurnSharpLeft
    "TSHR" -> Icons.Filled.TurnSharpRight
    "KL", "EL" -> Icons.Filled.ForkLeft
    "KR", "ER" -> Icons.Filled.ForkRight
    "TU", "TLU", "TRU" -> Icons.Filled.UTurnLeft
    "RNDB", "RNLB" -> Icons.Filled.RoundaboutRight
    else -> Icons.Filled.Straight
}
