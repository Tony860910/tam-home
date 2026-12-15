package fr.tony.tammaison.session

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat

/** Réveille l'appli ~30 min avant l'heure de départ calculée pour un trajet « arriver à ». */
object DepartureAlarm {

    private fun pending(context: Context, request: SessionRequest?): PendingIntent {
        val intent = Intent(context, DepartureAlarmReceiver::class.java)
        request?.writeTo(intent)
        return PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun schedule(context: Context, request: SessionRequest, atEpochSec: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pending(context, request)
        val at = atEpochSec * 1000
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, null))
    }
}

class DepartureAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val request = SessionRequest.fromIntent(intent) ?: return
        ContextCompat.startForegroundService(
            context,
            request.writeTo(Intent(context, TripSessionService::class.java)),
        )
    }
}
