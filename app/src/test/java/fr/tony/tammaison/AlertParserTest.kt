package fr.tony.tammaison

import com.google.transit.realtime.GtfsRealtime
import fr.tony.tammaison.data.realtime.AlertMatch
import fr.tony.tammaison.data.realtime.RealtimeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertParserTest {

    private fun text(fr: String) = GtfsRealtime.TranslatedString.newBuilder()
        .addTranslation(GtfsRealtime.TranslatedString.Translation.newBuilder().setText("EN text").setLanguage("en"))
        .addTranslation(GtfsRealtime.TranslatedString.Translation.newBuilder().setText(fr).setLanguage("fr"))
        .build()

    private fun feed(vararg alerts: GtfsRealtime.FeedEntity): ByteArray = GtfsRealtime.FeedMessage.newBuilder()
        .setHeader(GtfsRealtime.FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0").setTimestamp(1000))
        .addAllEntity(alerts.toList())
        .build().toByteArray()

    private fun alert(id: String, vararg routes: String, start: Long = 0, end: Long = 0) = GtfsRealtime.FeedEntity.newBuilder()
        .setId(id)
        .setAlert(
            GtfsRealtime.Alert.newBuilder()
                .setHeaderText(text("Travaux $id"))
                .setDescriptionText(text("Arrêt Bravo non desservi"))
                .addAllInformedEntity(routes.map { GtfsRealtime.EntitySelector.newBuilder().setRouteId(it).build() })
                .apply { if (start > 0 || end > 0) addActivePeriod(GtfsRealtime.TimeRange.newBuilder().setStart(start).setEnd(end)) },
        ).build()

    @Test fun parsesFrenchTextRoutesAndPeriods() {
        val snap = RealtimeParser.parseAlerts(feed(alert("a1", "T1", start = 100, end = 200)), 1000)
        val a = snap.alerts.single()
        assertEquals("Travaux a1", a.header)
        assertEquals("Arrêt Bravo non desservi", a.description)
        assertEquals(setOf("T1"), a.routeIds)
        assertTrue(a.activeAt(150))
        assertTrue(!a.activeAt(250))
    }

    @Test fun matchesGtfsLinesAndSkipsInactiveOrUnknown() {
        RoutingTest.setUp()
        val snap = RealtimeParser.parseAlerts(
            feed(
                alert("a1", "U_T1-14", "B2"),
                alert("old", "T1", start = 10, end = 20),
                alert("unknown", "ZZ"),
            ),
            1000,
        )
        val d = AlertMatch.disruptions(RoutingTest.data, snap, now = 1000)
        assertEquals(listOf("a1"), d.map { it.id })
        assertEquals(listOf("1", "2"), d.single().lines)
    }

    @Test fun normalizesRouteIds() {
        assertEquals("4", AlertMatch.normalizeRouteId("U_4-14"))
        assertEquals("4", AlertMatch.normalizeRouteId("4"))
    }

    @Test fun emptyFeed() {
        assertTrue(RealtimeParser.parseAlerts(feed(), 1000).alerts.isEmpty())
    }
}
