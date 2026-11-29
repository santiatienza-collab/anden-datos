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
    /** Pregunta hecha junto al nombre de una estación nueva («salidas de Sants»): se contesta en cuanto llega su tablero. */
    private var pending: VoiceRequest? = null
    private var topic: Topic? = null
    private var offset = 0
    private var hasMore = false
    private var lastText = ""
    private var idle = 0
    private var busyRetries = 0
    /** Avisos espontáneos de nuevos retrasos graves o cancelaciones de la estación abierta. */
    private var watch = true
    private var seen: Set<String> = emptySet()
    private var speaking = false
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
        station = null; board = null; topic = null; awaiting = false; pending = null; watch = true; seen = emptySet()
        val firstTimes = VoicePrefs.voiceSessions(context) < 3
        VoicePrefs.countVoiceSession(context)
        val hasHome = VoicePrefs.homeStation(context) != null
        val ask = when {
            hasHome -> "¿Qué estación? Puedes decir: mi estación."
            firstTimes -> "¿Qué estación? Puedes decir, por ejemplo: salidas de Atocha."
            else -> "¿Qué estación?"
        }
        if (continuous) say(ask) else say(ask) { VoiceControl.launcher?.invoke() }
    }

    fun stop() {
        active = false; listening = false; awaiting = false; pending = null
        ear?.cancel()
        Speaker.stop()
    }

    // ───────── Lo que dice la persona ─────────
    fun onHeard(phrases: List<String>) {
        listening = false
        idle = 0
        val req = parseRequest(phrases)
        val st = station
        val b = board

        // Órdenes de la conversación: valen siempre
        when (req.intent) {
            VoiceIntent.Exit -> { say("De acuerdo, hasta luego.") { stop() }; return }
            VoiceIntent.Stop -> { Speaker.stop(); listen(); return }
            VoiceIntent.Help -> { say(VOICE_HELP); return }
            VoiceIntent.WatchOn -> { watch = true; say("Vale, te aviso si se cancela o se retrasa mucho algún tren de esta estación. $VOICE_PROMPT"); return }
            VoiceIntent.WatchOff -> { watch = false; say("De acuerdo, no te avisaré. $VOICE_PROMPT"); return }
            VoiceIntent.OtherStation -> { station = null; board = null; topic = null; pending = null; say("¿Qué estación?"); return }
            VoiceIntent.Repeat -> { say(lastText.ifBlank { VOICE_PROMPT }); return }
            VoiceIntent.More -> {
                val t = topic
                if (t == null || !hasMore) say("No hay más. $VOICE_PROMPT") else { offset = t.next(offset); readPage() }
                return
            }
            else -> {}
        }

        val named = req.station?.let { matchStation(listOf(it), stations()) }

        // Guardar «mi estación»: la nombrada o, si no, la que está abierta
        if (req.intent == VoiceIntent.SetHome) {
            val target = named ?: st
            if (target == null) say("¿Qué estación quieres guardar? Dime su nombre, o ábrela y di: guardar como mi estación.")
            else {
                ctx?.let { VoicePrefs.setHomeStation(it, target.id) }
                say("Guardada ${target.name} como tu estación. Puedes decir: salidas de mi estación.")
            }
            return
        }
        // «Mi estación»
        val home = if (req.home) ctx?.let { c -> VoicePrefs.homeStation(c) }?.let { id -> stations().firstOrNull { it.id == id } } else null
        if (req.home && named == null && home == null) {
            say(if (stations().isEmpty()) "Los datos de las estaciones todavía se están cargando. Inténtalo de nuevo en unos segundos."
                else "Todavía no has guardado tu estación. Abre una y di: guardar como mi estación.")
            return
        }
        // ¿Nombra una estación? («salidas de Sants», «Atocha», «mi estación»…)
        val target = named ?: home
        if (target != null && target.id != st?.id) {
            pending = req.takeIf { it.isQuestion }
            openStation(target)
            return
        }
        // Pregunta sin estación («salidas a Valencia»): se usa la última consultada
        if (st == null && target == null && req.isQuestion && req.station == null) {
            val last = ctx?.let { c -> VoicePrefs.lastStation(c) }?.let { id -> stations().firstOrNull { it.id == id } }
            if (last != null) { pending = req; openStation(last); return }
        }
        // Pregunta sobre la estación abierta (o repite el resumen si solo dijo su nombre)
        if (st != null && b != null) {
            when {
                req.isQuestion -> answer(req, st, b, header = null)
                target != null -> say(briefText(st, b, alerts(), System.currentTimeMillis() / 1000) + " " + VOICE_PROMPT)
                else -> say("No te he entendido. $VOICE_PROMPT")
            }
            return
        }
        // Aún no hay estación
        val heard = phrases.firstOrNull().orEmpty()
        say(when {
            stations().isEmpty() -> "Los datos de las estaciones todavía se están cargando. Inténtalo de nuevo en unos segundos."
            heard.isBlank() -> "No te he entendido. ¿Qué estación?"
            req.station != null -> "No he encontrado la estación ${req.station}. Dime otra vez el nombre de la estación."
            req.isQuestion -> "¿De qué estación? Dime su nombre."
            else -> "No te he entendido. ¿Qué estación?"
        })
    }

    /** Contesta una pregunta sobre la estación [st]; [header] (p. ej. «Estación de Sants.») va delante si se acaba de abrir. */
    private fun answer(req: VoiceRequest, st: Station, b: StationBoard, header: String?) {
        val now = System.currentTimeMillis() / 1000
        val size = if (req.singular) 1 else 3
        val t = when (req.effective) {
            VoiceIntent.Departures -> departuresTopic(b, now, req.place, req.line, size)
            VoiceIntent.Arrivals -> arrivalsTopic(b, now, req.place, req.line, size)
            VoiceIntent.Delays -> delaysTopic(b, now, req.place, req.line)
            VoiceIntent.Accessibility -> accessibilityTopic(b)
            else -> alertsTopic(st, b, alerts())
        }
        readTopic(t, header)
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
        ctx?.let { VoicePrefs.setLastStation(it, s.id) }
        seen = problemKeys(b, System.currentTimeMillis() / 1000)
        topic = null; offset = 0; hasMore = false
        awaiting = false
        val req = pending
        pending = null
        if (req != null) answer(req, s, b, header = "Estación de ${s.name}.")
        else say(briefText(s, b, alerts(), System.currentTimeMillis() / 1000) + " " + VOICE_PROMPT)
    }

    /** Llega un tablero nuevo de la estación abierta (cada 30 s): si hay novedades graves y no se está hablando, se avisa. */
    fun onRefresh(s: Station, b: StationBoard) {
        if (!active || awaiting || !watch || station?.id != s.id || speaking || listening) return
        val now = System.currentTimeMillis() / 1000
        val fresh = newProblems(seen, b, now)
        board = b
        if (fresh.isEmpty()) { seen = problemKeys(b, now); return }
        seen = problemKeys(b, now)
        say("Novedad en ${s.name}. " + fresh.take(2).joinToString(" ") + if (fresh.size > 2) " Y ${fresh.size - 2} más; di retrasos para oírlos." else "")
    }

    private fun readTopic(t: Topic, header: String? = null) { topic = t; offset = 0; readPage(header) }

    private fun readPage(header: String? = null) {
        val t = topic ?: return
        val (text, more) = t.page(offset)
        hasMore = more
        say((if (header != null) "$header " else "") + text + if (more) " ¿Quieres más?" else " $VOICE_PROMPT")
        lastText = text
    }

    // ───────── Hablar y escuchar ─────────
    private fun say(text: String, then: (() -> Unit)? = null) {
        val c = ctx ?: return
        android.util.Log.i("AndenVoz", "dice: $text")
        listening = false
        speaking = true
        Speaker.speak(c, text) { speaking = false; if (then != null) then() else if (continuous && active) listen() }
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
            else -> {
                // Fallo puntual (red, audio, cliente…): se reintenta un par de veces antes de rendirse
                if (busyRetries++ < 2) main.postDelayed({ listen() }, 900)
                else say("El reconocimiento de voz no está disponible ahora (error ${code}). Pulsa el botón del micrófono para intentarlo de nuevo.") { stop() }
            }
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
