package fr.tony.tammaison

import fr.tony.tammaison.RoutingTest.Companion.DATE
import fr.tony.tammaison.RoutingTest.Companion.ZONE
import fr.tony.tammaison.RoutingTest.Companion.t
import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.data.gtfs.GtfsImporter
import fr.tony.tammaison.data.realtime.RealtimeSnapshot
import fr.tony.tammaison.data.realtime.StopRt
import fr.tony.tammaison.data.realtime.TripRt
import fr.tony.tammaison.routing.StopBoard
import fr.tony.tammaison.routing.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class StopBoardTest {

    private fun mini(): GtfsData {
        RoutingTest.setUp()
        return RoutingTest.data
    }

    @Test fun nextPassagesAtIntermediateStop() {
        val data = mini()
        val tt = Timetable.build(data, DATE, ZONE, null)
        val board = StopBoard.departures(tt, StopBoard.stopsNamed(data, "Bravo"), t(8, 4))
        assertEquals(1, board.size)
        val l = board.single()
        assertEquals("1", l.line)
        assertEquals("Charlie", l.headsign)
        assertTrue(l.isTram)
        assertEquals(listOf(t(8, 13), t(8, 23), t(8, 33)), l.passages.map { it.sec })
    }

    @Test fun terminusArrivalsAreIgnored() {
        val data = mini()
        val tt = Timetable.build(data, DATE, ZONE, null)
        // Charlie : terminus du tram 1, départ du bus 2 → seul le bus apparaît.
        val board = StopBoard.departures(tt, StopBoard.stopsNamed(data, "Charlie, centre"), t(8, 4))
        assertEquals(listOf("2"), board.map { it.line })
        assertEquals(listOf(t(8, 10), t(8, 25), t(8, 40)), board.single().passages.map { it.sec })
        assertFalse(board.single().passages.first().realtime)
    }

    @Test fun realtimeDelayIsApplied() {
        val data = mini()
        val rt = RealtimeSnapshot(0, 0, mapOf("U_2000-14" to TripRt(false, listOf(StopRt(-1, "C", 120, null, false)))), 3600)
        val tt = Timetable.build(data, DATE, ZONE, rt)
        val first = StopBoard.departures(tt, StopBoard.stopsNamed(data, "Charlie, centre"), t(8, 4)).single().passages.first()
        assertEquals(t(8, 12), first.sec)
        assertTrue(first.realtime)
    }

    @Test fun nearbyGroupsByNameAndSortsByDistance() {
        val data = mini()
        val near = StopBoard.nearby(data, 43.600, 3.801, radiusM = 1000.0)
        assertEquals(listOf("Alpha", "Bravo"), near.map { it.name })
        assertTrue(near[0].distM < near[1].distM)
    }

    @Test fun waitLabels() {
        assertEquals("à quai", StopBoard.waitLabel(t(8, 0), t(8, 0)))
        assertEquals("4 min", StopBoard.waitLabel(t(8, 4), t(8, 0)))
        assertEquals("09:30", StopBoard.waitLabel(t(9, 30), t(8, 0)))
    }

    @Test fun realNetworkComedie() {
        val zip = File("../data/GTFS.zip")
        assumeTrue("data/GTFS.zip absent", zip.exists())
        val data = GtfsImporter.import(zip)
        // Premier jour de semaine couvert par le GTFS, 12:00.
        var date = LocalDate.now(ZONE)
        while (date.dayOfWeek.value > 5) date = date.plusDays(1)
        val tt = Timetable.build(data, date, ZONE, null)
        val board = StopBoard.departures(tt, StopBoard.stopsNamed(data, "Comédie"), t(12, 0))
        val lines = board.map { it.line }.toSet()
        assertTrue("lignes à Comédie : $lines", lines.containsAll(listOf("1", "2")))
        assertTrue(board.first().isTram)
        assertTrue(board.all { it.passages.isNotEmpty() && it.passages.size <= 3 })
    }
}
