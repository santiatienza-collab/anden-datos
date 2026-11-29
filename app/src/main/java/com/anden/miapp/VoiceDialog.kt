package com.anden.miapp

/**
 * Lógica de la conversación por voz (sin Android: solo texto, así se puede probar con tests).
 * Tras abrir una estación, la persona puede preguntar: salidas, llegadas, retrasos, ascensores, avisos, más, repite, ayuda…
 * Las respuestas son cortas (3 trenes cada vez) y se continúa con «más».
 */
enum class VoiceIntent { Departures, Arrivals, Delays, Accessibility, Alerts, More, Repeat, Help, OtherStation, Stop, Exit, SetHome, WatchOn, WatchOff, Unknown }

private val STOP_WORDS = setOf("para", "calla", "callate", "silencio", "basta", "cancela", "cancelar", "detente", "alto")
private val MORE_WORDS = setOf("mas", "siguiente", "continua", "continuar", "sigue", "adelante", "venga")

/** Qué quiere la persona, según las alternativas del reconocedor (se usa la primera que se entienda). */
fun parseIntent(phrases: List<String>): VoiceIntent {
    for (ph in phrases) {
        val t = vnorm(ph)
        val w = t.split(' ').filter { it.isNotEmpty() }
        if (w.isEmpty()) continue
        fun has(vararg stems: String) = w.any { x -> stems.any { x.startsWith(it) } }
        fun phrase(p: String) = " $t ".contains(" $p ")
        val r = when {
            phrase("no me avises") || phrase("no avises") || phrase("deja de avisar") || phrase("sin avisos") || phrase("no quiero avisos") -> VoiceIntent.WatchOff
            has("avisame", "avisar", "avisa") && !has("aviso") -> VoiceIntent.WatchOn
            (has("guard", "record", "memoriz", "establec", "defin", "fij") || phrase("esta es") || phrase("pon")) &&
                (phrase("mi estacion") || phrase("favorita") || phrase("esta estacion")) -> VoiceIntent.SetHome
            w.any { it in setOf("adios", "salir", "terminar", "finalizar") } || phrase("hasta luego") || phrase("nada mas") -> VoiceIntent.Exit
            w.any { it in STOP_WORDS } -> VoiceIntent.Stop
            has("repit") || phrase("otra vez") || phrase("de nuevo") -> VoiceIntent.Repeat
            has("ayuda") || phrase("que puedo decir") || phrase("que puedo pedir") || phrase("que te puedo") -> VoiceIntent.Help
            phrase("otra estacion") || phrase("cambiar de estacion") || phrase("cambia de estacion") || phrase("otra parada") -> VoiceIntent.OtherStation
            has("retras", "cancelad", "problem") -> VoiceIntent.Delays
            has("ascensor", "escalera", "accesib", "minusval", "silla") -> VoiceIntent.Accessibility
            has("aviso", "huelga", "obra", "mantenim", "incidenc", "autobus") || w.contains("bus") -> VoiceIntent.Alerts
            has("llegada", "llega", "procedente") -> VoiceIntent.Arrivals
            has("salida", "sale", "salen", "proxim", "horario") || phrase("siguiente tren") || phrase("a que hora") -> VoiceIntent.Departures
            w.size <= 3 && w.any { it in MORE_WORDS } -> VoiceIntent.More
            else -> null
        }
        if (r != null) return r
    }
    return VoiceIntent.Unknown
}

/**
 * Una frase completa de la persona: qué pregunta (intención), de qué estación, y opcionalmente un destino/origen y una línea.
 * Ej.: «salidas de Atocha hacia Guadalajara», «el próximo tren a Alcalá», «retrasos en Sants», «línea C3», «llegadas desde Chamartín».
 */
data class VoiceRequest(
    val intent: VoiceIntent,
    val station: String?,
    val place: String?,
    val line: String?,
    /** Pidió «el próximo» (uno solo), no «las salidas». */
    val singular: Boolean,
    /** Dijo «mi estación» (la guardada). */
    val home: Boolean = false,
) {
    /** Es una pregunta sobre trenes/avisos (hay que contestarla), no solo el nombre de una estación. */
    val isQuestion get() = intent in setOf(VoiceIntent.Departures, VoiceIntent.Arrivals, VoiceIntent.Delays, VoiceIntent.Accessibility, VoiceIntent.Alerts) || place != null || line != null
    /** Intención efectiva: si solo dijo un destino o una línea, se entiende que quiere las salidas. */
    val effective get() = if (intent == VoiceIntent.Unknown && (place != null || line != null)) VoiceIntent.Departures else intent
}

private val NOISE = setOf(
    "salida", "salidas", "sale", "salen", "llegada", "llegadas", "llega", "llegan", "retraso", "retrasos", "retrasado", "retrasados", "cancelado", "cancelados",
    "tren", "trenes", "proximo", "proximos", "proxima", "proximas", "siguiente", "siguientes", "primer", "cuando", "cuanto", "hay", "ascensor", "ascensores",
    "escalera", "escaleras", "aviso", "avisos", "huelga", "huelgas", "obra", "obras", "horario", "horarios", "informacion", "dime", "dame", "quiero", "saber",
    "ver", "consulta", "consultar", "ponme", "abre", "abrir", "estado", "como", "esta", "estan", "funcionan", "funciona", "que", "hora", "ahora", "me",
    "puedes", "decir", "decirme", "mi", "guarda", "guardar", "guardala", "recuerda", "recordar", "favorita", "casa", "es", "como", "esta", "pon", "linea", "problemas", "problema", "mecanicas", "mecanica", "accesibilidad", "incidencias", "incidencia", "autobuses", "autobus",
)
private val ARTICLES = setOf("de", "del", "la", "el", "los", "las", "en", "un", "una", "por", "favor", "al", "estacion", "para", "con")
private val PLACE_MARKERS = setOf("hacia", "destino", "desde", "procedente", "procedentes", "origen")
private val LINE_RX = Regex("""\b(?:linea )?((?:c|r|rg|ld|md|av|mi)) ?(\d{1,2}[a-z]?)\b""")

/** Descompone lo que ha dicho la persona (se usa la primera alternativa del reconocedor que aporte algo). */
fun parseRequest(phrases: List<String>): VoiceRequest {
    var fallback: VoiceRequest? = null
    for (ph in phrases) {
        val intent = parseIntent(listOf(ph))
        var t = " " + vnorm(ph) + " "
        // Línea («línea C3», «la c 3», «R2S»)
        var line: String? = null
        LINE_RX.find(t)?.let { m -> line = (m.groupValues[1] + m.groupValues[2]); t = t.replace(m.value, " ") }
        val singular = Regex(" (el )?(proximo|siguiente|primer) (tren|salida)").containsMatchIn(t) && !t.contains("proximos") && !t.contains("siguientes")
        val w = t.split(' ').filter { it.isNotEmpty() }
        // Destino/origen: lo que sigue a «a», «hacia», «destino», «desde», «procedente de»… (con «a» solo si no es «a qué hora» / «a las»)
        var cut = -1
        for (i in w.indices) {
            val x = w[i]
            val next = w.getOrNull(i + 1)
            if (x in PLACE_MARKERS || (x == "a" && next != null && next !in setOf("que", "las", "la", "los", "el", "ver", "saber"))) { cut = i; break }
        }
        val stationTokens = (if (cut >= 0) w.subList(0, cut) else w).filter { it !in NOISE && it !in ARTICLES }
        val placeTokens = if (cut >= 0) w.subList(cut + 1, w.size).filter { it !in NOISE && it !in ARTICLES && it !in PLACE_MARKERS } else emptyList()
        val home = " mi estacion " in t || " mi parada " in t || " de casa " in t || " mia " in t
        val req = VoiceRequest(
            intent = intent,
            home = home,
            station = stationTokens.joinToString(" ").ifBlank { null },
            place = placeTokens.joinToString(" ").ifBlank { null },
            line = line,
            singular = singular,
        )
        if (req.intent != VoiceIntent.Unknown || req.home || req.station != null || req.place != null || req.line != null) return req
        if (fallback == null) fallback = req
    }
    return fallback ?: VoiceRequest(VoiceIntent.Unknown, null, null, null, false)
}

/** Una respuesta con varias frases que se leen por páginas («más» lee la siguiente). */
class Topic(val intro: String, val items: List<String>, val none: String, private val pageSize: Int = 3) {
    /** Texto de la página que empieza en [offset] (la introducción solo va en la primera) y si quedan más frases. */
    fun page(offset: Int): Pair<String, Boolean> {
        if (items.isEmpty()) return none to false
        val end = minOf(offset + pageSize, items.size)
        val text = (if (offset == 0 && intro.isNotBlank()) "$intro " else "") + items.subList(offset, end).joinToString(" ")
        return text to (end < items.size)
    }
    fun next(offset: Int) = minOf(offset + pageSize, items.size)
}

private fun upcoming(rows: List<BoardRow>, now: Long) = rows.filter { it.expectedEpoch == 0L || it.expectedEpoch >= now - 120 }

private fun rowSentence(r: BoardRow, arrival: Boolean): String {
    val line = r.line?.let { "línea $it" } ?: "tren"
    val place = r.otherEnd?.let { if (arrival) ", procedente de $it" else " con destino $it" } ?: ""
    val state = when {
        r.status == BoardStatus.Cancelled -> ", cancelado"
        (r.delayMin ?: 0) >= 5 -> ", con ${plural(r.delayMin ?: 0, "minuto", "minutos")} de retraso"
        else -> ", a su hora"
    }
    return "A las ${r.expectedTime}, $line$place$state."
}

/** Clave de una línea para comparar: «C 3», «c3» y «C3» son la misma. */
fun lineKey(l: String) = vnorm(l).replace(" ", "")

/** ¿El nombre de un destino u origen encaja con lo que dijo la persona? «Alcalá» encaja con «Alcalá de Henares». */
fun placeMatches(query: String, name: String): Boolean {
    val q = vnorm(query).split(' ').filter { it.isNotEmpty() && it !in setOf("de", "la", "el", "los", "las", "del", "estacion") }
    val n = vnorm(name).split(' ').filter { it.isNotEmpty() }
    if (q.isEmpty() || n.isEmpty()) return false
    return q.all { w -> n.any { it == w || (w.length >= 4 && it.startsWith(w)) || levenshtein(w, it) <= maxOf(1, w.length / 4) } }
}

private fun filtered(rows: List<BoardRow>, now: Long, place: String?, line: String?): List<BoardRow> {
    var r = upcoming(rows, now)
    if (line != null) r = r.filter { it.line?.let { l -> lineKey(l) == lineKey(line) } == true }
    if (place != null) r = r.filter { it.otherEnd?.let { e -> placeMatches(place, e) } == true }
    return r
}

private fun filterLabel(place: String?, line: String?, arrival: Boolean): String {
    val bits = ArrayList<String>()
    if (line != null) bits += "de la línea ${line.uppercase()}"
    if (place != null) bits += (if (arrival) "procedentes de " else "a ") + place.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    return bits.joinToString(" ")
}

fun departuresTopic(board: StationBoard, now: Long, place: String? = null, line: String? = null, pageSize: Int = 3): Topic {
    val label = filterLabel(place, line, false)
    return Topic(
        "Próximas salidas" + (if (label.isNotEmpty()) " $label" else "") + ".", filtered(board.departures, now, place, line).map { rowSentence(it, false) },
        if (label.isNotEmpty()) "No hay salidas $label en las próximas horas."
        else if (board.scheduleReady) "No hay salidas publicadas para esta estación ahora mismo." else "Los horarios de esta estación se están cargando.",
        pageSize,
    )
}

fun arrivalsTopic(board: StationBoard, now: Long, place: String? = null, line: String? = null, pageSize: Int = 3): Topic {
    val label = filterLabel(place, line, true)
    return Topic(
        "Próximas llegadas" + (if (label.isNotEmpty()) " $label" else "") + ".", filtered(board.arrivals, now, place, line).map { rowSentence(it, true) },
        if (label.isNotEmpty()) "No hay llegadas $label en las próximas horas."
        else if (board.scheduleReady) "No hay llegadas publicadas para esta estación ahora mismo." else "Los horarios de esta estación se están cargando.",
        pageSize,
    )
}

fun delaysTopic(board: StationBoard, now: Long, place: String? = null, line: String? = null): Topic {
    val next = filtered(board.departures, now, place, line).take(10)
    val bad = next.filter { it.status == BoardStatus.Cancelled || (it.delayMin ?: 0) >= 5 }
    val label = filterLabel(place, line, false)
    val of = if (label.isNotEmpty()) " $label" else ""
    val none = when {
        next.isEmpty() -> "No hay salidas$of publicadas ahora mismo, así que no puedo decirte los retrasos."
        else -> "Las próximas ${next.size} salidas$of no tienen retrasos importantes."
    }
    return Topic("De las próximas ${next.size} salidas$of, ${plural(bad.size, "tiene problemas", "tienen problemas")}.", bad.map { rowSentence(it, false) }, none)
}

/** Salidas (de las próximas 10) canceladas o con 10 min o más de retraso, con una clave que cambia si cambia su estado. */
private fun problemRows(board: StationBoard, now: Long) =
    board.departures.filter { it.expectedEpoch >= now - 60 }.sortedBy { it.expectedEpoch }.take(10)
        .filter { it.status == BoardStatus.Cancelled || (it.delayMin ?: 0) >= 10 }

fun problemKeys(board: StationBoard, now: Long): Set<String> =
    problemRows(board, now).map { "${it.tripId}|${it.status}|${(it.delayMin ?: 0) / 5}" }.toSet()

/** Novedades desde [seen]: frases de los trenes que acaban de cancelarse o de retrasarse mucho. */
fun newProblems(seen: Set<String>, board: StationBoard, now: Long): List<String> =
    problemRows(board, now).filter { "${it.tripId}|${it.status}|${(it.delayMin ?: 0) / 5}" !in seen }.map { rowSentence(it, false) }

fun accessibilityTopic(board: StationBoard) = Topic("", accessibilitySentences(board), "No constan avisos de ascensores o escaleras averiados.")

fun alertsTopic(station: Station, board: StationBoard, alerts: List<AlertItem>): Topic {
    val items = alertSentences(station, board, alerts)
    return Topic(
        plural(items.size, "aviso que puede afectar a esta estación.", "avisos que pueden afectar a esta estación."), items,
        "No hay otros avisos de huelgas, obras, autobuses o incidencias para esta estación.", pageSize = 2,
    )
}

/** Lo que se dice al abrir una estación por voz: corto, con lo más importante y lo que se puede preguntar a continuación. */
fun briefText(station: Station, board: StationBoard, alerts: List<AlertItem>, now: Long): String {
    val parts = ArrayList<String>()
    parts += "Estación de ${station.name}."
    val bits = accessibilityBits(board.accessibility)
    if (bits.isNotEmpty()) parts += "Atención: " + bits.joinToString(", ") + "."
    val n = alertSentences(station, board, alerts).size
    if (n > 0) parts += plural(n, "aviso puede afectar a la estación.", "avisos pueden afectar a la estación.")
    val first = upcoming(board.departures, now).firstOrNull()
    if (first != null) parts += "Próxima salida: " + rowSentence(first, false).removePrefix("A las ").let { "a las $it" }
    else if (!board.scheduleReady) parts += "Los horarios se están cargando."
    return parts.joinToString(" ")
}

const val VOICE_PROMPT = "Puedes decir: salidas, llegadas, retrasos, ascensores, avisos, o ayuda."
const val VOICE_HELP = "Puedes decir: salidas, para las próximas salidas. Llegadas. Retrasos, para ver solo los trenes con problemas. " +
    "Ascensores. Avisos, para huelgas, obras y autobuses. También puedes concretar: salidas a Alcalá, llegadas desde Guadalajara, o línea C3. " +
    "Avísame, para que te avise de nuevos retrasos graves mientras escuchas; no me avises, para dejar de hacerlo. " +
    "Guardar como mi estación, para guardar la estación abierta; después podrás decir: salidas de mi estación. Para cambiarla, abre otra y vuelve a decir guardar como mi estación. " +
    "Más, para seguir con la lista. Repite. Otra estación. Y salir, para terminar."
