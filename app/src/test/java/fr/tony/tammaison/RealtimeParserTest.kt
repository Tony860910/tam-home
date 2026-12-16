package fr.tony.tammaison

import com.google.transit.realtime.GtfsRealtime
import fr.tony.tammaison.data.realtime.RealtimeParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** validUntil du snapshot : l'heure récupérée la plus lointaine du flux, ou fetchedAt + 1 h sans heure absolue. */
class RealtimeParserTest {

    private fun feed(vararg times: Long?): GtfsRealtime.FeedMessage {
        val tu = GtfsRealtime.TripUpdate.newBuilder()
            .setTrip(GtfsRealtime.TripDescriptor.newBuilder().setTripId("X1"))
        times.forEachIndexed { i, tm ->
            val ev = GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setDelay(60)
            if (tm != null) ev.setTime(tm)
            tu.addStopTimeUpdate(
                GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                    .setStopSequence(i + 1)
                    .setStopId("S$i")
                    .setDeparture(ev),
            )
        }
        return GtfsRealtime.FeedMessage.newBuilder()
            .setHeader(GtfsRealtime.FeedHeader.newBuilder().setGtfsRealtimeVersion("FULL_DATASET"))
            .addEntity(GtfsRealtime.FeedEntity.newBuilder().setId("E1").setTripUpdate(tu))
            .build()
    }

    @Test fun validUntilIsFurthestTime() {
        val snap = RealtimeParser.parse(feed(1000L, 2500L, 1800L).toByteArray(), 900L)
        assertEquals(2500L, snap.validUntil)
    }

    @Test fun validUntilFallsBackToOneHourWhenNoTimes() {
        val snap = RealtimeParser.parse(feed(null, null).toByteArray(), 900L)
        assertEquals(900L + 3600, snap.validUntil)
    }

    @Test fun pastFeedExpiresImmediately() {
        val snap = RealtimeParser.parse(feed(100L, 50L).toByteArray(), 900L)
        assertEquals(100L, snap.validUntil)
    }
}