package com.anden.miapp

/**
 * Lógica de la conversación por voz (sin Android: solo texto, así se puede probar con tests).
 * Tras abrir una estación, la persona puede preguntar: salidas, llegadas, retrasos, ascensores, avisos, más, repite, ayuda…
 * Las respuestas son cortas (3 trenes cada vez) y se continúa con «más».
 */
enum class VoiceIntent { Departures, Arrivals, Delays, Accessibility, Alerts, More, Repeat, Help, OtherStation, Stop, Exit, Unknown }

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

fun departuresTopic(board: StationBoard, now: Long) = Topic(
    "Próximas salidas.", upcoming(board.departures, now).map { rowSentence(it, false) },
    if (board.scheduleReady) "No hay salidas publicadas para esta estación ahora mismo." else "Los horarios de esta estación se están cargando.",
)

fun arrivalsTopic(board: StationBoard, now: Long) = Topic(
    "Próximas llegadas.", upcoming(board.arrivals, now).map { rowSentence(it, true) },
    if (board.scheduleReady) "No hay llegadas publicadas para esta estación ahora mismo." else "Los horarios de esta estación se están cargando.",
)

fun delaysTopic(board: StationBoard, now: Long): Topic {
    val next = upcoming(board.departures, now).take(10)
    val bad = next.filter { it.status == BoardStatus.Cancelled || (it.delayMin ?: 0) >= 5 }
    val none = when {
        next.isEmpty() -> "No hay salidas publicadas ahora mismo, así que no puedo decirte los retrasos."
        else -> "Las próximas ${next.size} salidas no tienen retrasos importantes."
    }
    return Topic("De las próximas ${next.size} salidas, ${plural(bad.size, "tiene problemas", "tienen problemas")}.", bad.map { rowSentence(it, false) }, none)
}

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
    "Ascensores. Avisos, para huelgas, obras y autobuses. Más, para seguir con la lista. Repite. Otra estación. Y salir, para terminar."
