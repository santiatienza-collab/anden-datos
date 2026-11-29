package com.anden.miapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDialogTest {
    private fun intent(vararg frases: String) = parseIntent(frases.toList())

    @Test fun `entiende lo que se puede pedir`() {
        assertEquals(VoiceIntent.Departures, intent("salidas"))
        assertEquals(VoiceIntent.Departures, intent("¿cuándo sale el próximo tren?"))
        assertEquals(VoiceIntent.Departures, intent("dime las salidas por favor"))
        assertEquals(VoiceIntent.Departures, intent("siguiente tren"))
        assertEquals(VoiceIntent.Arrivals, intent("llegadas"))
        assertEquals(VoiceIntent.Delays, intent("hay retrasos"))
        assertEquals(VoiceIntent.Delays, intent("algún tren cancelado"))
        assertEquals(VoiceIntent.Accessibility, intent("funcionan los ascensores"))
        assertEquals(VoiceIntent.Accessibility, intent("escaleras mecánicas"))
        assertEquals(VoiceIntent.Alerts, intent("avisos"))
        assertEquals(VoiceIntent.Alerts, intent("hay huelga"))
        assertEquals(VoiceIntent.Alerts, intent("obras en la estación"))
        assertEquals(VoiceIntent.Alerts, intent("autobuses"))
    }

    @Test fun `entiende los comandos de la conversación`() {
        assertEquals(VoiceIntent.More, intent("más"))
        assertEquals(VoiceIntent.More, intent("siguiente"))
        assertEquals(VoiceIntent.Repeat, intent("repite"))
        assertEquals(VoiceIntent.Repeat, intent("otra vez"))
        assertEquals(VoiceIntent.Help, intent("ayuda"))
        assertEquals(VoiceIntent.Help, intent("qué puedo decir"))
        assertEquals(VoiceIntent.OtherStation, intent("otra estación"))
        assertEquals(VoiceIntent.Stop, intent("para"))
        assertEquals(VoiceIntent.Stop, intent("cállate"))
        assertEquals(VoiceIntent.Exit, intent("salir"))
        assertEquals(VoiceIntent.Exit, intent("gracias, nada más"))
    }

    @Test fun `un nombre de estación no se confunde con una orden`() {
        assertEquals(VoiceIntent.Unknown, intent("Atocha"))
        assertEquals(VoiceIntent.Unknown, intent("Barcelona Sants"))
        assertEquals(VoiceIntent.Unknown, intent("la parada de Mataró")) // «parada» no es «para»
        assertEquals(VoiceIntent.Unknown, intent(""))
    }

    @Test fun `usa la siguiente alternativa del reconocedor si la primera no se entiende`() {
        assertEquals(VoiceIntent.Departures, intent("sal de das", "salidas"))
    }

    private val st = Station("1", "1", "Madrid-Atocha Cercanías", 40.0, -3.0, region = "madrid")
    private fun row(line: String, time: String, delay: Int?, status: BoardStatus, end: String = "Alcalá de Henares") =
        BoardRow("t$line$time", 2_000, line, end, "13:00", time, delay, status, Level.Amber)

    private fun board(deps: List<BoardRow>, arrs: List<BoardRow> = emptyList(), ready: Boolean = true) =
        StationBoard(st, ready, AccessibilitySummary(false, 0, 0, 0), emptyList(), deps, arrs)

    @Test fun `las salidas se leen de tres en tres y mas continua la lista`() {
        val deps = (1..5).map { row("C$it", "13:0$it", 0, BoardStatus.OnTime) }
        val t = departuresTopic(board(deps), now = 1_000)
        val (p1, more1) = t.page(0)
        assertTrue(p1, p1.startsWith("Próximas salidas. A las 13:01, línea C1 con destino Alcalá de Henares, a su hora."))
        assertTrue(p1, "C3" in p1 && "C4" !in p1)
        assertTrue(more1)
        val (p2, more2) = t.page(t.next(0))
        assertTrue(p2, "C4" in p2 && "C5" in p2 && "Próximas salidas" !in p2)
        assertFalse(more2)
    }

    @Test fun `los retrasos solo cuentan los trenes con problemas`() {
        val deps = listOf(
            row("C7", "13:32", 21, BoardStatus.Delayed), row("C2", "13:40", 0, BoardStatus.OnTime),
            row("C5", "13:45", null, BoardStatus.Cancelled), row("C3", "13:50", 2, BoardStatus.Delayed),
        )
        val (text, _) = delaysTopic(board(deps), 1_000).page(0)
        assertTrue(text, "De las próximas 4 salidas, 2 tienen problemas." in text)
        assertTrue(text, "21 minutos de retraso" in text && "cancelado" in text)
        assertTrue(text, "C2" !in text && "C3" !in text)
    }

    @Test fun `sin retrasos lo dice claramente`() {
        val deps = listOf(row("C2", "13:40", 0, BoardStatus.OnTime), row("C3", "13:50", 1, BoardStatus.OnTime))
        val (text, more) = delaysTopic(board(deps), 1_000).page(0)
        assertEquals("Las próximas 2 salidas no tienen retrasos importantes.", text)
        assertFalse(more)
    }

    @Test fun `llegadas indican de donde vienen`() {
        val (text, _) = arrivalsTopic(board(emptyList(), listOf(row("C1", "13:15", 6, BoardStatus.Delayed, "Guadalajara"))), 1_000).page(0)
        assertTrue(text, "A las 13:15, línea C1, procedente de Guadalajara, con 6 minutos de retraso." in text)
    }

    @Test fun `sin datos no inventa nada`() {
        assertTrue(departuresTopic(board(emptyList()), 1_000).page(0).first.contains("No hay salidas publicadas"))
        assertTrue(departuresTopic(board(emptyList(), ready = false), 1_000).page(0).first.contains("se están cargando"))
    }

    @Test fun `el resumen corto da lo esencial y no es largo`() {
        val b = StationBoard(st, true, AccessibilitySummary(false, 2, 0, 0), emptyList(), listOf(row("C7", "13:32", 21, BoardStatus.Delayed)), emptyList())
        val text = briefText(st, b, emptyList(), 1_000)
        assertTrue(text, text.startsWith("Estación de Madrid-Atocha Cercanías."))
        assertTrue(text, "2 ascensores fuera de servicio" in text)
        assertTrue(text, "Próxima salida: a las 13:32, línea C7" in text)
        assertTrue(text, text.length < 260)
    }

    @Test fun `los avisos no empiezan con guiones ni signos sueltos`() {
        val aviso = StationAlert("a", "- - Por causas operativas se suspende la circulación.", AlertCategory.Disruption, null, false)
        val b = StationBoard(st, true, AccessibilitySummary(false, 0, 0, 0), listOf(aviso), emptyList(), emptyList())
        val (text, _) = alertsTopic(st, b, emptyList()).page(0)
        assertTrue(text, "Incidencia: Por causas operativas se suspende la circulación." in text)
    }

    // ───────── Fase 2: frase completa, destino y línea ─────────
    private fun req(vararg frases: String) = parseRequest(frases.toList())

    @Test fun `una frase completa trae estacion, pregunta y destino`() {
        val r = req("salidas de Atocha hacia Guadalajara")
        assertEquals(VoiceIntent.Departures, r.intent)
        assertEquals("atocha", r.station)
        assertEquals("guadalajara", r.place)
    }

    @Test fun `el proximo tren a un destino`() {
        val r = req("el próximo tren a Alcalá de Henares")
        assertEquals(VoiceIntent.Departures, r.intent)
        assertEquals(null, r.station)
        assertEquals("alcala henares", r.place)
        assertTrue(r.singular)
    }

    @Test fun `retrasos en una estacion`() {
        val r = req("retrasos en Sants")
        assertEquals(VoiceIntent.Delays, r.intent)
        assertEquals("sants", r.station)
        assertEquals(null, r.place)
    }

    @Test fun `llegadas desde un origen`() {
        val r = req("llegadas desde Chamartín")
        assertEquals(VoiceIntent.Arrivals, r.intent)
        assertEquals("chamartin", r.place)
        assertEquals(null, r.station)
    }

    @Test fun `una linea sola se entiende como salidas de esa linea`() {
        listOf("línea C3", "la c 3", "C3").forEach { f ->
            val r = req(f)
            assertEquals(f, "c3", r.line)
            assertEquals(f, VoiceIntent.Departures, r.effective)
        }
        assertEquals("r2s", req("salidas de la R2S").line)
    }

    @Test fun `solo el nombre de una estacion no es una pregunta`() {
        val r = req("Atocha")
        assertEquals("atocha", r.station)
        assertFalse(r.isQuestion)
    }

    @Test fun `a que hora sale no se confunde con un destino`() {
        val r = req("a qué hora sale el tren")
        assertEquals(VoiceIntent.Departures, r.intent)
        assertEquals(null, r.place)
    }

    @Test fun `el destino encaja con el nombre largo de la estacion`() {
        assertTrue(placeMatches("alcala", "Alcalá de Henares"))
        assertTrue(placeMatches("chamartin", "Madrid-Chamartín-Clara Campoamor"))
        assertTrue(placeMatches("guadalajara", "Guadalajara"))
        assertFalse(placeMatches("alcala", "Guadalajara"))
        assertFalse(placeMatches("", "Guadalajara"))
    }

    private fun rows() = listOf(
        row("C7", "13:32", 21, BoardStatus.Delayed, "Alcalá de Henares"),
        row("C2", "13:40", 0, BoardStatus.OnTime, "Guadalajara"),
        row("C7", "13:50", 0, BoardStatus.OnTime, "Alcalá de Henares"),
        row("C3", "13:55", 3, BoardStatus.OnTime, "Aranjuez"),
    )

    @Test fun `las salidas se filtran por destino y por linea`() {
        val b = board(rows())
        val (porDestino, _) = departuresTopic(b, 1_000, place = "alcala").page(0)
        assertTrue(porDestino, porDestino.startsWith("Próximas salidas a Alcala."))
        assertTrue(porDestino, "13:32" in porDestino && "13:50" in porDestino && "Guadalajara" !in porDestino)
        val (porLinea, _) = departuresTopic(b, 1_000, line = "c3").page(0)
        assertTrue(porLinea, "Próximas salidas de la línea C3." in porLinea && "Aranjuez" in porLinea && "Alcalá" !in porLinea)
    }

    @Test fun `si no hay trenes a ese destino lo dice`() {
        val (t, more) = departuresTopic(board(rows()), 1_000, place = "valencia").page(0)
        assertEquals("No hay salidas a Valencia en las próximas horas.", t)
        assertFalse(more)
    }

    @Test fun `el proximo es uno solo y mas da el siguiente`() {
        val t = departuresTopic(board(rows()), 1_000, place = "alcala", pageSize = 1)
        val (p1, more1) = t.page(0)
        assertTrue(p1, "13:32" in p1 && "13:50" !in p1)
        assertTrue(more1)
        val (p2, _) = t.page(t.next(0))
        assertTrue(p2, "13:50" in p2)
    }

    @Test fun `los retrasos tambien se pueden filtrar por linea`() {
        val (t, _) = delaysTopic(board(rows()), 1_000, line = "c7").page(0)
        assertTrue(t, "13:32" in t && "21 minutos" in t && "13:50" !in t)
    }

    // ───────── Fase 3: mi estación ─────────
    @Test fun `salidas de mi estacion`() {
        val r = req("salidas de mi estación")
        assertTrue(r.home)
        assertEquals(VoiceIntent.Departures, r.intent)
        assertEquals(null, r.station)
    }

    @Test fun `solo mi estacion`() {
        val r = req("mi estación")
        assertTrue(r.home)
        assertEquals(null, r.station)
    }

    @Test fun `guardar la estacion abierta o una nombrada`() {
        listOf("guardar esta estación como mi estación", "esta es mi estación", "guarda como favorita").forEach {
            val r = req(it)
            assertEquals(it, VoiceIntent.SetHome, r.intent)
            assertEquals(it, null, r.station)
        }
        val n = req("guarda Atocha como mi estación")
        assertEquals(VoiceIntent.SetHome, n.intent)
        assertEquals("atocha", n.station)
    }

    @Test fun `retrasos sin estacion siguen siendo pregunta sin nombre`() {
        val r = req("salidas a Valencia")
        assertEquals(null, r.station)
        assertEquals("valencia", r.place)
        assertTrue(r.isQuestion)
    }

    // ───────── Fase 4: avisos espontáneos ─────────
    @Test fun `avisame y no me avises`() {
        assertEquals(VoiceIntent.WatchOn, parseIntent(listOf("avísame de los retrasos")))
        assertEquals(VoiceIntent.WatchOn, parseIntent(listOf("avísame")))
        assertEquals(VoiceIntent.WatchOff, parseIntent(listOf("no me avises")))
        assertEquals(VoiceIntent.Alerts, parseIntent(listOf("avisos")))
    }

    @Test fun `solo se avisa de lo nuevo y grave`() {
        val ok = row("C2", "13:40", 0, BoardStatus.OnTime, "Guadalajara")
        val b1 = board(listOf(ok, row("C7", "13:50", 3, BoardStatus.OnTime, "Alcalá de Henares")))
        val seen = problemKeys(b1, 1_000)
        assertTrue(seen.isEmpty())
        assertTrue(newProblems(seen, b1, 1_000).isEmpty())
        val b2 = board(listOf(ok, row("C7", "13:50", 21, BoardStatus.Delayed, "Alcalá de Henares")))
        val n = newProblems(seen, b2, 1_000)
        assertEquals(1, n.size)
        assertTrue(n[0], "21 minutos" in n[0])
        // ya avisado: no se repite
        assertTrue(newProblems(problemKeys(b2, 1_000), b2, 1_000).isEmpty())
    }
}
