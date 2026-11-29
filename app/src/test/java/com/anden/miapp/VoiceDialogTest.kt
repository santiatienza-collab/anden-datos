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
}
