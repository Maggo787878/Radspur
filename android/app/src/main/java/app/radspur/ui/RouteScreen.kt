package app.radspur.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.radspur.Prefs
import app.radspur.net.Api
import app.radspur.net.Place
import app.radspur.net.PlannedRoute
import app.radspur.net.RouteProfile
import app.radspur.net.defaultRouteProfiles
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

enum class RouteField { START, DEST }

/** Zustand der Schnellplanung – bleibt erhalten, solange die App läuft (auch beim Wechsel der Reiter). */
object RoutePlanner {
    const val MY_LOCATION = "Mein Standort"
    var start by mutableStateOf<Place?>(null)
    var dest by mutableStateOf<Place?>(null)
    var startText by mutableStateOf("")
    var destText by mutableStateOf("")
    var profiles by mutableStateOf(defaultRouteProfiles)
    var route by mutableStateOf<PlannedRoute?>(null)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var error by mutableStateOf(false)
    var hits by mutableStateOf<List<Place>>(emptyList())
    var hitsFor by mutableStateOf<RouteField?>(null)

    fun set(field: RouteField, p: Place) {
        if (field == RouteField.START) { start = p; startText = short(p.name) } else { dest = p; destText = short(p.name) }
        hits = emptyList(); hitsFor = null
    }

    /** Name für Speichern und Dateiname: „Salzburg – Hallein“ bzw. nur das Ziel ab dem eigenen Standort. */
    fun routeName(): String {
        val a = start?.let { short(it.name) }.orEmpty()
        val b = dest?.let { short(it.name) }.orEmpty()
        return if (a.isEmpty() || a == MY_LOCATION) "Nach $b" else "$a – $b"
    }

    fun short(name: String) = name.substringBefore(',').trim()
}

/** Was die Oberfläche zeigt (ohne Netz/Standort – so auch im Test darstellbar). */
data class RouteUi(
    val startText: String = "", val destText: String = "",
    val profile: String = "trekking", val profiles: List<RouteProfile> = defaultRouteProfiles,
    val route: PlannedRoute? = null, val busy: Boolean = false,
    val message: String? = null, val error: Boolean = false,
    val hits: List<Place> = emptyList(), val hitsFor: RouteField? = null,
    val configured: Boolean = true,
    val voice: Boolean = true,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RouteContent(
    ui: RouteUi,
    tabs: @Composable () -> Unit,
    map: @Composable (Modifier) -> Unit,
    onText: (RouteField, String) -> Unit = { _, _ -> },
    onSearch: (RouteField) -> Unit = {},
    onPick: (RouteField, Place) -> Unit = { _, _ -> },
    onMyLocation: () -> Unit = {},
    onSwap: () -> Unit = {},
    onProfile: (String) -> Unit = {},
    onSave: () -> Unit = {},
    onOsmand: () -> Unit = {},
    onShare: () -> Unit = {},
    onGo: () -> Unit = {},
    onVoice: (Boolean) -> Unit = {},
) {
    // Formular bekommt bis zu zwei Drittel der Höhe (scrollt bei Bedarf), die Karte den Rest – mindestens ein Drittel.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val formMax = maxHeight * 0.66f
    Column(Modifier.fillMaxSize()) {
        map(Modifier.weight(1f).fillMaxWidth())
        Column(
            Modifier.heightIn(max = formMax).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            tabs()
            if (!ui.configured) {
                Text("Für die Routenplanung zuerst in den Einstellungen mit dem Server verbinden.", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlaceField("Start", ui.startText, RouteField.START, ui, onText, onSearch, onPick) {
                        IconButton(onMyLocation) { Icon(Icons.Filled.MyLocation, "Mein Standort") }
                    }
                    PlaceField("Ziel", ui.destText, RouteField.DEST, ui, onText, onSearch, onPick) {
                        IconButton({ onSearch(RouteField.DEST) }) { Icon(Icons.Filled.Search, "Suchen") }
                    }
                }
                IconButton(onSwap) { Icon(Icons.Filled.SwapVert, "Start und Ziel tauschen") }
            }

            var open by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(open, { open = it }) {
                OutlinedTextField(
                    value = ui.profiles.firstOrNull { it.id == ui.profile }?.label ?: ui.profile,
                    onValueChange = {}, readOnly = true, singleLine = true, label = { Text("Profil") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                )
                ExposedDropdownMenu(open, { open = false }) {
                    ui.profiles.forEach { p ->
                        DropdownMenuItem({ Text(p.label) }, { open = false; onProfile(p.id) })
                    }
                }
            }

            if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            ui.message?.let {
                Text(it, color = if (ui.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }

            val r = ui.route
            if (r != null) {
                StatGrid(
                    listOf(
                        "Distanz" to kmShort(r.distanceM),
                        "Anstieg" to "↑ %.0f m".format(r.ascendM),
                        "Zeit (ca.)" to "%d:%02d h".format(r.timeS / 3600, r.timeS / 60 % 60),
                    )
                )
                Text(
                    "${r.cues.size} Abbiegehinweise. „Mit Route losfahren“ startet die Aufzeichnung, zeigt die Route und sagt die Abbiegungen an.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onGo, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Icon(Icons.Filled.Navigation, null); Spacer(Modifier.width(8.dp)); Text("Mit Route losfahren")
                }
                Row(Modifier.fillMaxWidth().clickable { onVoice(!ui.voice) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Sprachansage der Abbiegungen", Modifier.weight(1f))
                    Switch(ui.voice, onVoice)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onOsmand, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("In OsmAnd öffnen", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    OutlinedButton(onShare, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("GPX teilen", maxLines = 1) }
                }
                OutlinedButton(onSave, Modifier.fillMaxWidth()) { Text("Am Server speichern (Weboberfläche → Routen)") }
            } else if (!ui.busy && ui.message == null) Text(
                "Ziel suchen oder auf die Karte tippen. Start ist dein Standort.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    }
}

@Composable
private fun PlaceField(
    label: String, text: String, field: RouteField, ui: RouteUi,
    onText: (RouteField, String) -> Unit, onSearch: (RouteField) -> Unit, onPick: (RouteField, Place) -> Unit,
    trailing: @Composable () -> Unit,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = text, onValueChange = { onText(field, it) }, label = { Text(label) }, singleLine = true,
        trailingIcon = trailing, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); onSearch(field) }),
    )
    if (ui.hitsFor == field && ui.hits.isNotEmpty()) {
        Card {
            ui.hits.take(5).forEach { h ->
                Column(Modifier.fillMaxWidth().clickable { focus.clearFocus(); onPick(field, h) }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(RoutePlanner.short(h.name), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(h.name.substringAfter(',', "").trim(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Verdrahtet die Oberfläche mit Server, Standort und Teilen. */
@Composable
fun RoutePanel(tabs: @Composable () -> Unit, onGo: (app.radspur.data.Sport) -> Unit = {}) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val api = remember { Api(prefs) }
    val scope = rememberCoroutineScope()
    val p = RoutePlanner
    var profile by remember { mutableStateOf(prefs.routeProfile) }
    var noOsmand by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf(prefs.routeVoice) }

    fun fail(e: Exception) { p.message = e.message ?: "Fehler"; p.error = true }

    fun locate() = scope.launch {
        p.busy = true; p.message = "Standort wird bestimmt …"; p.error = false
        val loc = currentLocation(ctx)
        p.busy = false
        if (loc == null) { p.message = "Standort nicht verfügbar – GPS einschalten oder Start suchen."; p.error = true }
        else { p.message = null; p.set(RouteField.START, loc) }
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Perms.location(ctx)) locate() else { p.message = "Ohne Standortberechtigung den Start bitte suchen."; p.error = true }
    }
    fun myLocation() {
        if (Perms.location(ctx)) locate()
        else permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    LaunchedEffect(Unit) {
        if (!prefs.configured) return@LaunchedEffect
        runCatching { api.routeProfiles() }.onSuccess { if (it.isNotEmpty()) p.profiles = it }
        if (p.start == null && Perms.location(ctx)) locate()
    }
    // Neu berechnen, sobald Start, Ziel oder Profil sich ändern
    LaunchedEffect(p.start, p.dest, profile) {
        val a = p.start; val b = p.dest
        if (a == null || b == null || !prefs.configured) { p.route = null; return@LaunchedEffect }
        p.busy = true; p.message = null; p.error = false
        try { p.route = api.routeCalc(profile, listOf(a, b)) } catch (e: Exception) { p.route = null; fail(e) }
        p.busy = false
    }

    fun withGpx(format: String, then: (File) -> Unit) = scope.launch {
        val a = p.start ?: return@launch; val b = p.dest ?: return@launch
        p.busy = true
        try {
            val name = p.routeName()
            val gpx = api.routeGpx(name, profile, listOf(a, b), format)
            val dir = File(ctx.cacheDir, "gpx").apply { mkdirs() }
            val file = File(dir, fileName(name) + (if (format == "osmand") "_OsmAnd" else "") + ".gpx").apply { writeText(gpx) }
            then(file)
        } catch (e: Exception) { fail(e) }
        p.busy = false
    }

    RouteContent(
        ui = RouteUi(p.startText, p.destText, profile, p.profiles, p.route, p.busy, p.message, p.error, p.hits, p.hitsFor, prefs.configured, voice),
        tabs = tabs,
        map = { RouteMap(p.start, p.dest, p.route, it) { lat, lon ->
            val pt = Place("Punkt auf der Karte", lat, lon)
            p.set(if (p.start == null) RouteField.START else RouteField.DEST, pt)
        } },
        onText = { f, t ->
            if (f == RouteField.START) p.startText = t else p.destText = t
            if (p.hitsFor == f) p.hits = emptyList()
        },
        onSearch = { f ->
            val q = if (f == RouteField.START) p.startText else p.destText
            if (q.trim().length >= 2) scope.launch {
                p.busy = true; p.message = null; p.error = false
                try {
                    p.hits = api.geocode(q.trim()); p.hitsFor = f
                    if (p.hits.isEmpty()) p.message = "Nichts gefunden."
                } catch (e: Exception) { fail(e) }
                p.busy = false
            }
        },
        onPick = { f, pl -> p.set(f, pl) },
        onMyLocation = { myLocation() },
        onSwap = {
            val a = p.start; val at = p.startText
            p.start = p.dest; p.startText = p.destText; p.dest = a; p.destText = at
        },
        onProfile = { profile = it; prefs.routeProfile = it },
        onSave = {
            val a = p.start; val b = p.dest
            if (a != null && b != null) scope.launch {
                p.busy = true
                try { api.saveRoute(p.routeName(), profile, listOf(a, b)); p.message = "Gespeichert – in der Weboberfläche unter Routen."; p.error = false }
                catch (e: Exception) { fail(e) }
                p.busy = false
            }
        },
        onOsmand = { withGpx("osmand") { if (!openInOsmand(ctx, it)) noOsmand = true } },
        onShare = { withGpx("") { shareGpx(ctx, it) } },
        onVoice = { voice = it; prefs.routeVoice = it },
        onGo = {
            val r = p.route
            if (r != null) {
                app.radspur.tracking.ActiveRoute.start(ctx, app.radspur.tracking.GuidedRoute(p.routeName(), r, voice))
                onGo(if (profile == "hiking-mountain") app.radspur.data.Sport.RUN else app.radspur.data.Sport.BIKE)
            }
        },
    )

    if (noOsmand) AlertDialog(
        onDismissRequest = { noOsmand = false },
        title = { Text("OsmAnd ist nicht installiert") },
        text = { Text("OsmAnd ist eine kostenlose Navigations-App mit Sprachansage, die offline funktioniert. Nach der Installation hier nochmal „In OsmAnd öffnen“ tippen.") },
        confirmButton = {
            TextButton({
                noOsmand = false
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=net.osmand")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=net.osmand")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Text("Im Play Store öffnen") }
        },
        dismissButton = { TextButton({ noOsmand = false }) { Text("Abbrechen") } },
    )
}

private val osmandPackages = listOf("net.osmand.plus", "net.osmand")

/** Öffnet die GPX-Datei direkt in OsmAnd (kostenlos oder OsmAnd+). false = nicht installiert. */
private fun openInOsmand(ctx: Context, file: File): Boolean {
    val pkg = osmandPackages.firstOrNull { ctx.packageManager.getLaunchIntentForPackage(it) != null } ?: return false
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/gpx+xml").setPackage(pkg)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return try { ctx.startActivity(view); true } catch (_: ActivityNotFoundException) {
        val send = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri).setPackage(pkg)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(send) }.isSuccess
    }
}

private fun shareGpx(ctx: Context, file: File) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "GPX an Radcomputer-App senden").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun fileName(n: String) = n.replace(Regex("[^A-Za-z0-9ÄÖÜäöüß _-]"), "").replace(' ', '_').ifEmpty { "route" }

@SuppressLint("MissingPermission")
private suspend fun currentLocation(ctx: Context): Place? {
    if (!Perms.location(ctx)) return null
    val fused = LocationServices.getFusedLocationProviderClient(ctx)
    val req = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY)
        .setMaxUpdateAgeMillis(120_000).setDurationMillis(15_000).build()
    val l = runCatching { withTimeoutOrNull(16_000) { fused.getCurrentLocation(req, null).await() } ?: fused.lastLocation.await() }.getOrNull()
    return l?.let { Place(RoutePlanner.MY_LOCATION, it.latitude, it.longitude) }
}
