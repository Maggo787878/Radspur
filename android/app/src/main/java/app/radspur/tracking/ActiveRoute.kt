package app.radspur.tracking

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.radspur.net.PlannedRoute
import app.radspur.net.RouteTurn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Route, der die laufende Aufzeichnung folgt. */
data class GuidedRoute(val name: String, val route: PlannedRoute, val voice: Boolean)

/**
 * Die gerade geführte Route (eine pro App). Wird in einer Datei gesichert, damit die Führung
 * weiterläuft, wenn Android die App im Hintergrund neu startet.
 */
object ActiveRoute {
    private val _route = MutableStateFlow<GuidedRoute?>(null)
    val route: StateFlow<GuidedRoute?> = _route
    private val _guide = MutableStateFlow<GuideState?>(null)
    val guide: StateFlow<GuideState?> = _guide

    private fun file(ctx: Context) = File(ctx.filesDir, "active_route.json")

    fun start(ctx: Context, g: GuidedRoute) {
        _route.value = g; _guide.value = null
        runCatching { file(ctx).writeText(toJson(g)) }
    }

    fun clear(ctx: Context) {
        _route.value = null; _guide.value = null
        file(ctx).delete()
    }

    fun setVoice(ctx: Context, on: Boolean) {
        val g = _route.value ?: return
        start(ctx, g.copy(voice = on))
    }

    internal fun publish(s: GuideState?) { _guide.value = s }

    /** Nach einem Neustart des Prozesses die gesicherte Route laden. */
    fun restore(ctx: Context): GuidedRoute? {
        _route.value?.let { return it }
        val f = file(ctx)
        if (!f.exists()) return null
        return runCatching { fromJson(f.readText()) }.getOrNull()?.also { _route.value = it }
    }

    fun toJson(g: GuidedRoute): String = JSONObject().apply {
        put("name", g.name); put("voice", g.voice)
        put("distanceM", g.route.distanceM); put("ascendM", g.route.ascendM); put("descendM", g.route.descendM); put("timeS", g.route.timeS)
        put("track", JSONArray().apply { g.route.track.forEach { put(JSONArray().put(it.first).put(it.second)) } })
        put("turns", JSONArray().apply { g.route.turns.forEach { put(JSONObject().put("i", it.index).put("cmd", it.cmd).put("text", it.text)) } })
    }.toString()

    fun fromJson(s: String): GuidedRoute {
        val o = JSONObject(s)
        return GuidedRoute(o.getString("name"), PlannedRoute.parse(s), o.optBoolean("voice", true))
    }
}

/** Sprachausgabe für die Führung: Deutsch, als Navigationsansage (Musik wird kurz leiser). */
class Speaker(ctx: Context) : TextToSpeech.OnInitListener {
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = if (Build.VERSION.SDK_INT >= 26)
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build() else null
    private var ready = false
    private val pending = mutableListOf<String>()
    private var n = 0
    private val tts = TextToSpeech(ctx.applicationContext, this)

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        tts.language = Locale.GERMAN
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (!tts.isSpeaking) release() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { release() }
        })
        ready = true
        pending.forEach { say(it) }; pending.clear()
    }

    fun say(text: String) {
        if (!ready) { pending += text; return }
        if (Build.VERSION.SDK_INT >= 26) focus?.let { am.requestAudioFocus(it) }
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "radspur-${n++}")
    }

    private fun release() { if (Build.VERSION.SDK_INT >= 26) focus?.let { am.abandonAudioFocusRequest(it) } }

    fun shutdown() { release(); tts.shutdown() }
}
