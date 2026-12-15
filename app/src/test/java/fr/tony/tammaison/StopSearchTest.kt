package fr.tony.tammaison

import fr.tony.tammaison.data.gtfs.GtfsData
import fr.tony.tammaison.data.gtfs.GtfsImporter
import fr.tony.tammaison.geo.StopSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Tests de la recherche par nom d'arrêt (vrai GTFS TaM, data/GTFS.zip à la racine). Ignorés si absent. */
class StopSearchTest {

    private companion object {
        val zip by lazy { File("../data/GTFS.zip") }
        val data: GtfsData by lazy { GtfsImporter.import(zip) }
    }

    private fun gtfs(): GtfsData {
        assumeTrue("data/GTFS.zip absent", zip.exists())
        return data
    }

    @Test fun findsStopByName() {
        val place = StopSearch.matches(gtfs(), "mosson").first()
        assertEquals("Mosson", place.label)
        assertTrue(place.isStop)
    }

    @Test fun ignoresCaseAndAccents() {
        assertTrue(StopSearch.matches(gtfs(), "comedie").any { StopSearch.normalize(it.label) == "comedie" })
    }

    @Test fun prefixMatchesFirst() {
        val first = StopSearch.matches(gtfs(), "gare").first()
        assertTrue(StopSearch.normalize(first.label).startsWith("gare"))
    }

    @Test fun noMatchReturnsEmpty() {
        assertTrue(StopSearch.matches(gtfs(), "zzzqx").isEmpty())
    }

    @Test fun respectsLimit() {
        assertTrue(StopSearch.matches(gtfs(), "gare", limit = 2).size <= 2)
    }

    @Test fun proximityBreaksRankTies() {
        val d = gtfs()
        val target = d.stopNames.indexOfFirst { StopSearch.normalize(it) == "gare de baillargues" }
        assertTrue("Arrêt Gare de Baillargues introuvable", target >= 0)
        val nearest = StopSearch.matches(d, "gare", d.stopLat[target], d.stopLon[target]).first()
        assertEquals("Gare de Baillargues", nearest.label)
    }
}