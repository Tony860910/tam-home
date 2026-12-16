package fr.tony.tammaison

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.data.gtfs.GtfsImporter
import fr.tony.tammaison.data.realtime.RealtimeSnapshot
import fr.tony.tammaison.data.realtime.StopRt
import fr.tony.tammaison.data.realtime.TripRt
import fr.tony.tammaison.routing.Planner
import fr.tony.tammaison.routing.RideLeg
import fr.tony.tammaison.routing.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Mini-réseau :
 *   Tram T1 : A → B → C  (08:00, 08:10 … 08:50 ; +3 min, +6 min)
 *   Bus  B2 : C → D → E  (08:10, 08:25, 08:40, 08:55 ; +4 min, +8 min)
 * A et E sont loin l'un de l'autre (pas de trajet à pied).
 */
class RoutingTest {

    companion object {
        val ZONE: ZoneId = ZoneId.of("Europe/Paris")
        val DATE: LocalDate = LocalDate.of(2026, 12, 4)
        lateinit var data: GtfsData

        fun t(h: Int, m: Int) = h * 3600 + m * 60
        fun hms(sec: Int) = "%02d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60)

        @BeforeClass @JvmStatic
        fun setUp() {
            val files = mutableMapOf<String, String>()
            files["agency.txt"] = "agency_id,agency_name,agency_url,agency_timezone\nTAM,TaM,https://x,Europe/Paris\n"
            files["stops.txt"] = buildString {
                append("stop_id,stop_name,stop_lat,stop_lon,location_type\n")
                append("A,Alpha,43.600,3.800,0\nB,Bravo,43.600,3.810,0\nC,\"Charlie, centre\",43.600,3.820,0\n")
                append("D,Delta,43.610,3.820,0\nE,Echo,43.620,3.820,0\n")
            }
            files["routes.txt"] = "route_id,route_short_name,route_long_name,route_type,route_color,route_text_color\n" +
                "T1,1,A - C,0,005CA9,FFFFFF\nB2,2,C - E,3,FBBA00,000000\n"
            val trips = StringBuilder("route_id,service_id,trip_id,trip_headsign,direction_id\n")
            val st = StringBuilder("trip_id,arrival_time,departure_time,stop_id,stop_sequence\n")
            for (i in 0 until 6) {
                val id = "100$i"; val d = t(8, 0) + i * 600
                trips.append("T1,S1,$id,Charlie,0\n")
                listOf("A" to 0, "B" to 180, "C" to 360).forEachIndexed { q, (s, off) ->
                    st.append("$id,${hms(d + off)},${hms(d + off)},$s,${q + 1}\n")
                }
            }
            for (i in 0 until 4) {
                val id = "200$i"; val d = t(8, 10) + i * 900
                trips.append("B2,S1,$id,Echo,0\n")
                listOf("C" to 0, "D" to 240, "E" to 480).forEachIndexed { q, (s, off) ->
                    st.append("$id,${hms(d + off)},${hms(d + off)},$s,${q + 1}\n")
                }
            }
            files["trips.txt"] = trips.toString()
            files["stop_times.txt"] = st.toString()
            files["calendar_dates.txt"] = "service_id,date,exception_type\nS1,20261204,1\n"

            val zip = File.createTempFile("mini-gtfs", ".zip").apply { deleteOnExit() }
            ZipOutputStream(zip.outputStream()).use { z ->
                files.forEach { (name, content) -> z.putNextEntry(ZipEntry(name)); z.write(content.toByteArray()); z.closeEntry() }
            }
            data = GtfsImporter.import(zip)
        }
    }

    private val a = 43.600 to 3.800
    private val e = 43.620 to 3.820

    @Test fun importsNetwork() {
        assertEquals(5, data.stopCount)
        assertEquals("Charlie, centre", data.stopNames[data.stopIndex["C"]!!])
        assertEquals(2, data.patternStops.size)
        assertEquals(10, data.tripIds.size)
    }

    @Test fun normalizesRealtimeTripIds() {
        assertEquals("1583552911", GtfsData.normalizeTripId("U_1583552911-14"))
        assertEquals(data.tripIds.indexOf("1002"), data.findTrip("U_1002-14"))
    }

    @Test fun departAtWithTransfer() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val j = Planner(tt, marginSec = 60).departAt(a.first, a.second, e.first, e.second, t(7, 58)).first()
        val rides = j.rides
        assertEquals(2, rides.size)
        assertEquals(t(8, 0), rides[0].startSec)
        assertEquals(t(8, 10), rides[1].startSec)
        assertEquals(t(8, 18), j.arriveSec)
        assertEquals("Il faut être à l'arrêt 1 min avant", t(7, 59), j.leaveSec)
    }

    @Test fun arriveByLeavesAsLateAsPossible() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val j = Planner(tt, marginSec = 60).arriveBy(a.first, a.second, e.first, e.second, t(8, 35))
        assertNotNull(j)
        assertEquals(t(8, 33), j!!.arriveSec)
        assertEquals(t(8, 10), j.rides[0].startSec)
        assertEquals(t(8, 9), j.leaveSec)
    }

    @Test fun realtimeDelayShiftsTrip() {
        val rt = RealtimeSnapshot(0, 0, mapOf("U_1000-14" to TripRt(false, listOf(StopRt(-1, "A", 240, null, false)))), 3600)
        val tt = Timetable.build(data, DATE, ZONE, rt)
        val j = Planner(tt, marginSec = 60).departAt(a.first, a.second, e.first, e.second, t(7, 58)).first()
        val first = j.firstRide as RideLeg
        assertTrue(first.realtime)
        assertEquals(t(8, 4), first.startSec)
        assertEquals(t(8, 0), first.scheduledStartSec)
        // Arrivée à C à 08:10 → correspondance ratée (1 min de changement) → bus de 08:25.
        assertEquals(t(8, 33), j.arriveSec)
    }

    @Test fun hybridSnapshotOnlyAdjustsCoveredTrips() {
        // Snapshot ne couvrant que le tram T1 : le bus B2 reste à l'horaire théorique (fallback hybride).
        val rt = RealtimeSnapshot(0, 0, mapOf("U_1000-14" to TripRt(false, listOf(StopRt(-1, "A", 240, null, false)))), 3600)
        val tt = Timetable.build(data, DATE, ZONE, rt)
        val j = Planner(tt, marginSec = 60).departAt(a.first, a.second, e.first, e.second, t(7, 58)).first()
        assertEquals(2, j.rides.size)
        val t1 = j.rides[0]
        val b2 = j.rides[1]
        assertTrue(t1.realtime)
        assertEquals(t(8, 4), t1.startSec)
        assertFalse(b2.realtime)
        assertEquals(t(8, 25), b2.startSec)
        assertEquals(t(8, 25), b2.scheduledStartSec)
        // Critère par ligne de « Durée · théorique » : au moins une course sans temps réel.
        val v = fr.tony.tammaison.routing.JourneyViews.build(tt, j, t(7, 58), true, "Maison", null)
        assertEquals(listOf(true, false), v.badges.map { it.realtime })
    }

    @Test fun transitAlwaysFirstWalkAsOption() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val planner = Planner(tt, marginSec = 60)
        fun walk(min: Int) = fr.tony.tammaison.routing.Journey(
            listOf(fr.tony.tammaison.routing.WalkLeg(-1, -1, t(7, 58), t(7, 58) + min * 60)), tt.midnightEpoch,
        )
        val transit = planner.departAt(a.first, a.second, e.first, e.second, t(7, 58)).first() // arrivée 08:18
        // Même 5 min à pied (bien plus rapide), le tram reste la proposition principale.
        assertTrue(!planner.rank(listOf(walk(5), transit)).first().isWalkOnly)
        // Tram qui fait marcher plus que le trajet à pied → la marche passe devant.
        val longWalkTransit = fr.tony.tammaison.routing.Journey(
            listOf(fr.tony.tammaison.routing.WalkLeg(-1, data.stopIndex["A"]!!, t(7, 50), t(7, 59))) + transit.legs.drop(1),
            tt.midnightEpoch,
        )
        assertTrue(planner.rank(listOf(walk(5), longWalkTransit)).first().isWalkOnly)
        // Sans tram ni bus, on propose la marche.
        assertTrue(planner.rank(listOf(walk(5))).first().isWalkOnly)
        val v = fr.tony.tammaison.routing.JourneyViews.build(tt, transit, t(7, 56), true, "Maison", null, walk(5))
        assertEquals("Option à pied : 5 min, tu arrives chez toi pour 08:03", v.walkOption)
        // Marche plus lente que le tram : pas d'option affichée.
        assertEquals(null, fr.tony.tammaison.routing.JourneyViews.build(tt, transit, t(7, 56), true, "Maison", null, walk(30)).walkOption)
    }

    @Test fun journeyViewTexts() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val planner = Planner(tt, marginSec = 60)
        val j = planner.departAt(a.first, a.second, e.first, e.second, t(7, 56)).first()
        val next = planner.departAt(a.first, a.second, e.first, e.second, j.leaveSec + 60)
            .first { it.firstRide?.trip != j.firstRide?.trip }
        val v = fr.tony.tammaison.routing.JourneyViews.build(tt, j, t(7, 56), home = true, destLabel = "Maison", fallback = next)
        assertEquals("Pars dans", v.bigLabel)
        assertEquals("3 min", v.big)
        assertEquals("Tu pars à 07:59, tu arrives chez toi pour 08:18.", v.sentence)
        assertEquals("Si tu le rates : tram 1 à 08:10 → tu seras chez toi pour 08:33", v.fallback)
        assertEquals("Pars dans 3 min · 07:59", v.notifTitle)
        // A est déjà un arrêt : pas de marche avant le tram ; la seule marche est l'arrivée (0 min) → pas de cible.
        assertEquals(null, v.walkTo)
        assertEquals(listOf("08:00", "08:06", "08:10", "08:18"), v.timeline.map { it.time })
        assertEquals("4 min d'attente", v.timeline[1].title)
        assertEquals("correspondance à Charlie, centre", v.timeline[1].subtitle)
        assertEquals("Monte à Alpha · 2 arrêts\nDescends à Charlie, centre", v.timeline[0].subtitle)
    }

    @Test fun enRouteTexts() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val planner = Planner(tt, marginSec = 60)
        val j = planner.departAt(a.first, a.second, e.first, e.second, t(7, 56)).first()
        val JV = fr.tony.tammaison.routing.JourneyViews
        val base = JV.build(tt, j, t(7, 56), home = true, destLabel = "Maison", fallback = null)
        // Tram à 08:00, 2 min de marche restantes à 07:56 → 2 min d'avance.
        val ok = JV.enRoute(tt, j, t(7, 56), walkSec = 120, home = true, destLabel = "Maison", base = base)
        assertEquals(true, ok.enRoute)
        assertEquals("Tram 1 dans", ok.bigLabel)
        assertEquals("4 min", ok.big)
        assertTrue(ok.sentence, ok.sentence.startsWith("En route vers ") && ok.sentence.endsWith("tu auras 2 min d'avance."))
        assertEquals("En route · Tram 1 dans 4 min", ok.notifTitle)
        // 5 min de marche pour un tram dans 4 min : il faut se presser.
        val late = JV.enRoute(tt, j, t(7, 56), walkSec = 300, home = true, destLabel = "Maison", base = base)
        assertTrue(late.sentence, late.sentence.startsWith("Presse le pas"))
        // Déjà à l'arrêt.
        val at = JV.enRoute(tt, j, t(7, 58), walkSec = 0, home = true, destLabel = "Maison", base = base)
        assertTrue(at.sentence, at.sentence.startsWith("Tu es à l'arrêt"))
    }

    @Test fun canceledTripIsSkipped() {
        val rt = RealtimeSnapshot(0, 0, mapOf("U_1000-14" to TripRt(true, emptyList())), 3600)
        val tt = Timetable.build(data, DATE, ZONE, rt)
        val j = Planner(tt, marginSec = 60).departAt(a.first, a.second, e.first, e.second, t(7, 58)).first()
        assertEquals(t(8, 10), j.firstRide!!.startSec)
    }

    // --- Suivi « à bord » (tram T1 de 08:00 : A 08:00 → B 08:03 → C 08:06) -------------------------

    private fun t1Ride(tt: Timetable): RideLeg {
        val j = Planner(tt, marginSec = 60).departAt(a.first, a.second, e.first, e.second, t(7, 58)).first()
        return j.firstRide!!
    }
    private fun stop(id: String) = data.stopIndex[id]!!
    private fun vehicleAt(lat: Double, lon: Double) = fr.tony.tammaison.data.realtime.VehicleRt(lat, lon, null, 0)

    @Test fun detectsBoarding() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val ride = t1Ride(tt)
        val b = stop("B")
        val OB = fr.tony.tammaison.routing.OnBoard
        // Collé au véhicule après l'heure de départ → à bord
        assertTrue(OB.looksOnBoard(tt, ride, 43.6001, 3.8051, t(8, 1), vehicleAt(43.6, 3.805)))
        // Véhicule loin → pas à bord
        assertTrue(!OB.looksOnBoard(tt, ride, 43.6, 3.800, t(8, 1), vehicleAt(43.6, 3.815)))
        // Trop tôt
        assertTrue(!OB.looksOnBoard(tt, ride, 43.6, 3.800, t(7, 50), vehicleAt(43.6, 3.800)))
        // Sans position du véhicule : à l'arrêt B au moment où la course y passe
        assertTrue(OB.looksOnBoard(tt, ride, data.stopLat[b], data.stopLon[b], t(8, 3), null))
        assertTrue(!OB.looksOnBoard(tt, ride, data.stopLat[b], data.stopLon[b], t(8, 12), null))
    }

    @Test fun tracksRideAndAlighting() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val ride = t1Ride(tt)
        val c = stop("C")
        val OB = fr.tony.tammaison.routing.OnBoard
        val st = OB.status(tt, ride, t(8, 2))
        assertEquals(stop("B"), st.nextStop)
        assertEquals(2, st.stopsLeft)
        assertEquals(t(8, 6), st.alightEtaSec)
        assertEquals(1, OB.status(tt, ride, t(8, 4)).stopsLeft)
        // Toujours dans le tram entre B et C
        assertEquals(fr.tony.tammaison.routing.AlightState.RIDING,
            OB.alightState(tt, st, 43.6, 3.815, t(8, 4), vehicleAt(43.6, 3.815)))
        // À C, le tram repart (300 m plus loin) → descendu
        assertEquals(fr.tony.tammaison.routing.AlightState.ALIGHTED,
            OB.alightState(tt, st, data.stopLat[c], data.stopLon[c], t(8, 7), vehicleAt(43.6, 3.824)))
        // Bien après l'heure, loin de C → arrêt dépassé
        assertEquals(fr.tony.tammaison.routing.AlightState.MISSED_STOP,
            OB.alightState(tt, st, 43.6, 3.840, t(8, 12), null))
    }

    @Test fun onBoardTexts() {
        val tt = Timetable.build(data, DATE, ZONE, null)
        val j = Planner(tt, marginSec = 60).departAt(a.first, a.second, e.first, e.second, t(7, 58)).first()
        val remaining = fr.tony.tammaison.routing.Journey(j.legs.dropWhile { it !is RideLeg }, tt.midnightEpoch)
        val st = fr.tony.tammaison.routing.OnBoard.status(tt, j.firstRide!!, t(8, 2))
        val v = fr.tony.tammaison.routing.OnBoardViews.build(tt, remaining, st, t(8, 2), true, "Maison")
        assertEquals("4 min", v.big)
        assertEquals("Tu es dans le tram 1 vers Charlie.", v.sentence)
        assertEquals("Prochain arrêt : Bravo", v.nextStop)
        assertEquals("Descends à Charlie, centre (2 arrêts)", v.alight)
        assertEquals("Arrivée chez toi vers 08:18", v.arrival)
        assertEquals("Descends à Charlie, centre dans 4 min", v.notifTitle)
    }
}
