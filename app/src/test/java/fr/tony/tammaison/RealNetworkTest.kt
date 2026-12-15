package fr.tony.tammaison

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.data.gtfs.GtfsImporter
import fr.tony.tammaison.data.realtime.RealtimeParser
import fr.tony.tammaison.routing.JourneyText
import fr.tony.tammaison.routing.Planner
import fr.tony.tammaison.routing.Timetable
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId

/** Tests sur le vrai GTFS TaM (data/GTFS.zip à la racine du projet). Ignorés si absent. */
class RealNetworkTest {

    private val zone = ZoneId.of("Europe/Paris")
    private val zip = File("../data/GTFS.zip")

    private fun stop(data: GtfsData, name: String): Int =
        data.stopNames.indexOfFirst { it.equals(name, ignoreCase = true) }.also { assertTrue("Arrêt $name introuvable", it >= 0) }

    private fun firstServiceDate(data: GtfsData): LocalDate {
        val today = LocalDate.now(zone)
        return (0L..14L).map { today.plusDays(it) }.first { d -> data.activeServices(d).any { it } }
    }

    @Test fun mossonToComedie() {
        assumeTrue("data/GTFS.zip absent", zip.exists())
        val t0 = System.currentTimeMillis()
        val data = GtfsImporter.import(zip)
        println("Import : ${System.currentTimeMillis() - t0} ms, ${data.stopCount} arrêts, ${data.tripIds.size} courses, ${data.patternStops.size} patterns")

        // Aller-retour de sérialisation
        val bytes = ByteArrayOutputStream().also { data.write(DataOutputStream(it)) }.toByteArray()
        val back = GtfsData.read(DataInputStream(ByteArrayInputStream(bytes)))
        println("Index binaire : ${bytes.size / 1024} Ko")
        assertTrue(back.tripIds.size == data.tripIds.size)

        val date = firstServiceDate(data)
        val t1 = System.currentTimeMillis()
        val tt = Timetable.build(data, date, zone, null)
        println("Timetable $date : ${System.currentTimeMillis() - t1} ms")

        val from = stop(data, "Mosson"); val to = stop(data, "Comédie")
        val t2 = System.currentTimeMillis()
        val journeys = Planner(tt, 60).departAt(
            data.stopLat[from], data.stopLon[from], data.stopLat[to], data.stopLon[to], 10 * 3600,
        )
        println("Recherche : ${System.currentTimeMillis() - t2} ms")
        val j = journeys.first()
        JourneyText.steps(tt, j, "Comédie").forEach(::println)
        assertTrue(j.rides.isNotEmpty())
        assertTrue("Trajet trop long", j.arriveSec - 10 * 3600 < 60 * 60)

        // Trajet moyen (~2 km, faisable à pied) : on doit proposer un tram/bus en premier.
        val a = stop(data, "Corum"); val b = stop(data, "Saint-Éloi")
        val mid = Planner(tt, 60).departAt(data.stopLat[a], data.stopLon[a], data.stopLat[b], data.stopLon[b], 10 * 3600)
        println("Corum → Saint-Éloi :")
        mid.forEach { println("  " + JourneyText.oneLine(tt, it)) }
        assertTrue("Le tram doit passer avant la marche", !mid.first().isWalkOnly)

        val t3 = System.currentTimeMillis()
        val ab = Planner(tt, 60).arriveBy(
            data.stopLat[from], data.stopLon[from], data.stopLat[to], data.stopLon[to], 18 * 3600,
        )
        println("Arriver avant 18:00 → partir à ${JourneyText.hhmm(ab!!.leaveSec)} (${System.currentTimeMillis() - t3} ms)")
        assertTrue(ab.arriveSec <= 18 * 3600)
    }

    @Test fun liveRealtimeMatchesGtfs() {
        assumeTrue("data/GTFS.zip absent", zip.exists())
        val bytes = try {
            URL("https://gtfsproxy.e-tam.fr/COMMON/TripUpdate.pb").readBytes()
        } catch (e: Exception) {
            null
        }
        assumeTrue("Pas de réseau", bytes != null)
        val snap = RealtimeParser.parse(bytes!!, System.currentTimeMillis() / 1000)
        val data = GtfsImporter.import(zip)
        val matched = snap.trips.keys.count { data.findTrip(it) >= 0 }
        println("Temps réel : ${snap.trips.size} courses, $matched reliées au GTFS")
        assertTrue(snap.trips.isEmpty() || matched > snap.trips.size / 2)

        val tt = Timetable.build(data, LocalDate.now(zone), zone, snap)
        val rtSlots = tt.patRealtime.sumOf { a -> a.count { it } }
        println("Courses avec horaires temps réel aujourd'hui : $rtSlots")
    }
}
