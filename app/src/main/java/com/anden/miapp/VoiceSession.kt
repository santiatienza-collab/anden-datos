package com.anden.miapp

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Micrófono propio (SpeechRecognizer de Android). Requiere el permiso RECORD_AUDIO. Una escucha cada vez. */
private class Ear(private val ctx: Context) {
    private var rec: SpeechRecognizer? = null

    fun listen(onText: (List<String>) -> Unit, onFail: (Int) -> Unit) {
        cancel()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) { android.util.Log.i("AndenVoz", "resultados: ${results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)}"); onText(results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()) }
            override fun onError(error: Int) { onFail(error) }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        }
        r.startListening(intent)
    }

    fun cancel() {
        rec?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        rec = null
    }
}

/**
 * Conversación por voz para personas invidentes: abre una estación y responde a preguntas (salidas, llegadas, retrasos,
 * ascensores, avisos…), escuchando solo después de cada respuesta, con un pitido que avisa de que puede hablar.
 *
 *  · continuo = true: micrófono propio (permiso RECORD_AUDIO) y conversación fluida.
 *  · continuo = false: sin permiso, una sola pregunta con el diálogo de voz del sistema.
 */
object VoiceSession {
    /** Conversación abierta (el botón del micrófono la cierra). */
    var active by mutableStateOf(false)
        private set
    /** El micrófono está escuchando ahora mismo. */
    var listening by mutableStateOf(false)
        private set

    private var ctx: Context? = null
    private var ear: Ear? = null
    private var continuous = false
    private var debug = false // pruebas con adb: no se abre el micrófono

    private var stations: () -> List<Station> = { emptyList() }
    private var alerts: () -> List<AlertItem> = { emptyList() }
    private var open: (Station) -> Unit = {}

    private var station: Station? = null
    private var board: StationBoard? = null
    /** Se ha pedido una estación y se espera su tablero para leerlo. */
    var awaiting by mutableStateOf(false)
        private set
    private var awaitingId: String? = null
    private var topic: Topic? = null
    private var offset = 0
    private var hasMore = false
    private var lastText = ""
    private var idle = 0
    private var busyRetries = 0
    private val main = Handler(Looper.getMainLooper())

    /** La pantalla principal indica cómo obtener estaciones y avisos y cómo abrir una estación en el mapa. */
    fun bind(stations: () -> List<Station>, alerts: () -> List<AlertItem>, open: (Station) -> Unit) {
        this.stations = stations; this.alerts = alerts; this.open = open
    }

    /** ¿Debe MapScreen entregar el tablero de la estación abierta a la conversación (y no leer el resumen largo)? */
    fun wantsBoard() = active || awaiting

    /** Mientras se espera una estación concreta, solo vale el tablero de esa (no el de la que aún estuviera abierta). */
    fun acceptsBoard(s: Station) = !awaiting || s.id == awaitingId

    fun start(context: Context, continuous: Boolean) {
        ctx = context.applicationContext
        this.continuous = continuous
        active = continuous
        idle = 0; busyRetries = 0
        station = null; board = null; topic = null; awaiting = false
        if (continuous) say("Dime el nombre de la estación.") else say("Di el nombre de la estación.") { VoiceControl.launcher?.invoke() }
    }

    fun stop() {
        active = false; listening = false; awaiting = false
        ear?.cancel()
        Speaker.stop()
    }

    // ───────── Lo que dice la persona ─────────
    fun onHeard(phrases: List<String>) {
        listening = false
        idle = 0
        val st = station
        val b = board
        if (st == null || b == null) { heardStation(phrases); return }
        val now = System.currentTimeMillis() / 1000
        when (parseIntent(phrases)) {
            VoiceIntent.Departures -> readTopic(departuresTopic(b, now))
            VoiceIntent.Arrivals -> readTopic(arrivalsTopic(b, now))
            VoiceIntent.Delays -> readTopic(delaysTopic(b, now))
            VoiceIntent.Accessibility -> readTopic(accessibilityTopic(b))
            VoiceIntent.Alerts -> readTopic(alertsTopic(st, b, alerts()))
            VoiceIntent.More -> {
                val t = topic
                if (t == null || !hasMore) say("No hay más. $VOICE_PROMPT")
                else { offset = t.next(offset); readPage() }
            }
            VoiceIntent.Repeat -> say(lastText.ifBlank { VOICE_PROMPT })
            VoiceIntent.Help -> say(VOICE_HELP)
            VoiceIntent.OtherStation -> { station = null; board = null; topic = null; say("Dime el nombre de la estación.") }
            VoiceIntent.Stop -> { Speaker.stop(); listen() }
            VoiceIntent.Exit -> say("De acuerdo, hasta luego.") { stop() }
            VoiceIntent.Unknown -> {
                // ¿Es el nombre de otra estación?
                val other = matchStation(phrases, stations())
                if (other != null && other.id != st.id) openStation(other) else say("No te he entendido. $VOICE_PROMPT")
            }
        }
    }

    private fun heardStation(phrases: List<String>) {
        val list = stations()
        val st = matchStation(phrases, list)
        if (st != null) { openStation(st); return }
        val heard = phrases.firstOrNull().orEmpty()
        say(when {
            list.isEmpty() -> "Los datos de las estaciones todavía se están cargando. Inténtalo de nuevo en unos segundos."
            heard.isBlank() -> "No te he entendido. Dime el nombre de la estación."
            else -> "No he encontrado la estación $heard. Dime otra vez el nombre de la estación."
        })
    }

    private fun openStation(s: Station) {
        station = s; board = null; topic = null; awaiting = true; awaitingId = s.id
        listening = false
        // La estación se abre en el mapa; cuando llega su tablero, MapScreen llama a onBoard
        open(s)
    }

    // ───────── Cuando llega el tablero de la estación abierta ─────────
    fun onBoard(s: Station, b: StationBoard) {
        station = s; board = b
        topic = null; offset = 0; hasMore = false
        awaiting = false
        say(briefText(s, b, alerts(), System.currentTimeMillis() / 1000) + " " + VOICE_PROMPT)
    }

    private fun readTopic(t: Topic) { topic = t; offset = 0; readPage() }

    private fun readPage() {
        val t = topic ?: return
        val (text, more) = t.page(offset)
        hasMore = more
        say(text + if (more) " ¿Quieres más?" else " $VOICE_PROMPT")
        lastText = text
    }

    // ───────── Hablar y escuchar ─────────
    private fun say(text: String, then: (() -> Unit)? = null) {
        val c = ctx ?: return
        android.util.Log.i("AndenVoz", "dice: $text")
        listening = false
        Speaker.speak(c, text) { if (then != null) then() else if (continuous && active) listen() }
    }

    private fun listen() {
        val c = ctx ?: return
        android.util.Log.i("AndenVoz", "listen(): active=$active debug=$debug")
        if (!active || debug) return
        // Pitido corto: ya puedes hablar. Se espera un instante para que el micrófono no lo recoja.
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
        main.postDelayed({
            if (!active) return@postDelayed
            val e = ear ?: Ear(c).also { ear = it }
            listening = true
            android.util.Log.i("AndenVoz", "escuchando…")
            e.listen(
                onText = { phrases -> main.post { busyRetries = 0; onHeard(phrases) } },
                onFail = { code -> main.post { onFail(code) } },
            )
        }, 260)
    }

    private fun onFail(code: Int) {
        listening = false
        android.util.Log.w("AndenVoz", "error del reconocedor: $code")
        when (code) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                idle++
                if (idle >= 2) say("No te oigo. Pulsa el botón del micrófono cuando quieras seguir.") { stop() }
                else say("¿Sigues ahí? Puedes decir ayuda, o salir.")
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                if (busyRetries++ < 2) main.postDelayed({ listen() }, 600) else say("El reconocimiento de voz está ocupado. Inténtalo de nuevo en unos segundos.") { stop() }
            }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                say("Andén necesita permiso para usar el micrófono. Actívalo en los ajustes del móvil.") { stop() }
            else ->
                say("El reconocimiento de voz no está disponible ahora. Comprueba tu conexión e inténtalo de nuevo.") { stop() }
        }
    }

    /** Solo para pruebas en el móvil con adb (versión de depuración): simula que la persona ha dicho [text]. */
    fun debugSay(context: Context, text: String) {
        ctx = context.applicationContext
        debug = true; continuous = false; active = true
        android.util.Log.i("AndenVoz", "oye: $text")
        onHeard(listOf(text))
    }
}
