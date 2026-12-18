package fr.tony.tammaison

import fr.tony.tammaison.RoutingTest.Companion.DATE
import fr.tony.tammaison.RoutingTest.Companion.ZONE
import fr.tony.tammaison.RoutingTest.Companion.t
import fr.tony.tammaison.data.realtime.RealtimeSnapshot
import fr.tony.tammaison.data.realtime.TripRt
import fr.tony.tammaison.data.realtime.VehicleRt
import fr.tony.tammaison.data.realtime.VehicleSnapshot
import fr.tony.tammaison.routing.OnBoard
import fr.tony.tammaison.routing.Approach
import fr.tony.tammaison.routing.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tram T1 de 08:00 : A 08:00 → B 08:03 → C 08:06 ; on monte à C. */
class ApproachTest {

    private fun setup(): Triple<Timetable, Int, Int> {
        RoutingTest.setUp()
        val data = RoutingTest.data
        val tt = Timetable.build(data, DATE, ZONE, null)
        return Triple(tt, data.findTrip("U_1000-14"), data.stopIds.indexOf("C"))
    }

    @Test fun beforeDepartureTheTramWaitsAtTerminus() {
        val (tt, trip, c) = setup()
        val a = Approach.compute(tt, trip, c, t(8, 6), t(7, 58), null)!!
        assertTrue(a.notStarted)
        assertEquals(2, a.stopsAway)
        assertEquals(a.path[0], a.vehicle)
        assertFalse(a.live)
        assertEquals("Le tram n'est pas encore parti du terminus", Approach.sentence(a))
    }

    @Test fun positionIsInterpolatedBetweenStops() {
        val (tt, trip, c) = setup()
        val a = Approach.compute(tt, trip, c, t(8, 6), t(8, 1) + 30, null)!!
        assertEquals(1, a.nextIndex)
        assertEquals(1, a.stopsAway)
        assertEquals((a.path[0].lat + a.path[1].lat) / 2, a.vehicle.lat, 1e-9)
        assertEquals((a.path[0].lon + a.path[1].lon) / 2, a.vehicle.lon, 1e-9)
        assertEquals(t(8, 6), a.boardSec)
        assertEquals("Le tram est à 1 arrêt de Charlie, centre", Approach.sentence(a))
    }

    @Test fun arrivingThenPassed() {
        val (tt, trip, c) = setup()
        val arriving = Approach.compute(tt, trip, c, t(8, 6), t(8, 5), null)!!
        assertEquals(0, arriving.stopsAway)
        assertEquals("Le tram arrive à Charlie, centre", Approach.sentence(arriving))
        val passed = Approach.compute(tt, trip, c, t(8, 6), t(8, 8), null)!!
        assertTrue(passed.passed)
        assertEquals(passed.path[2], passed.vehicle)
    }

    @Test fun liveVehiclePositionWins() {
        val (tt, trip, c) = setup()
        val a = Approach.compute(tt, trip, c, t(8, 6), t(8, 2), VehicleRt(43.61, 3.87, null, 0))!!
        assertTrue(a.live)
        assertEquals(43.61, a.vehicle.lat, 0.0)
        assertEquals(3.87, a.vehicle.lon, 0.0)
    }

    @Test fun vehicleFoundByVehicleIdWhenTripIdDiffers() {
        RoutingTest.setUp()
        val data = RoutingTest.data
        val rt = RealtimeSnapshot(0, 0, mapOf("U_1000-14" to TripRt(false, listOf(fr.tony.tammaison.data.realtime.StopRt(-1, "A", 60, null, false)), "2123")), 3600)
        val tt = Timetable.build(data, DATE, ZONE, rt)
        val trip = data.findTrip("U_1000-14")
        val pos = VehicleRt(43.6, 3.88, null, 0)
        // Le flux des positions publie le véhicule sous un autre trip_id (course ajoutée).
        val vehicles = VehicleSnapshot(0, mapOf("U_14-1-T150-0-213100-14" to pos), mapOf("2123" to pos))
        assertEquals(pos, OnBoard.vehicleFor(tt, vehicles, trip, rt))
        assertEquals(null, OnBoard.vehicleFor(tt, vehicles, trip, null))
        val a = Approach.compute(tt, trip, data.stopIds.indexOf("C"), t(8, 6), t(8, 1), null)!!
        assertTrue(a.realtimeTimes)
    }
}
