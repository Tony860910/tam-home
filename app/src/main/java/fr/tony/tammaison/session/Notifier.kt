package fr.tony.tammaison.session

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import fr.tony.tammaison.settings.AlertPrefs
import fr.tony.tammaison.settings.AlertSound
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import fr.tony.tammaison.R
import fr.tony.tammaison.ui.MainActivity

object Notifier {
    const val CHANNEL_SESSION = "session"
    /** Ancien canal unique (son + vibreur) : remplacé par un canal par mode, le son d'un canal étant figé. */
    private const val CHANNEL_ALERT_OLD = "alerts"
    private const val CH_SOUND = "alerts_sound"
    private const val CH_VIBRATE = "alerts_vibrate"
    private const val CH_SILENT = "alerts_silent"

    /** Préférences d'alerte en cours (mises à jour par le service à chaque calcul). */
    @Volatile var prefs: AlertPrefs = AlertPrefs()

    private fun alertChannel(now: Boolean = false) = when (prefs.sound(now)) {
        AlertSound.SOUND -> CH_SOUND
        AlertSound.VIBRATE -> CH_VIBRATE
        AlertSound.SILENT -> CH_SILENT
    }
    const val SESSION_ID = 1
    private const val ALERT_ID = 2
    private const val INFO_ID = 3

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SESSION, "Trajet en cours", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Itinéraire mis à jour en continu"
            },
        )
        nm.deleteNotificationChannel(CHANNEL_ALERT_OLD)
        val pattern = longArrayOf(0, 300, 150, 300)
        nm.createNotificationChannel(
            NotificationChannel(CH_SOUND, "Alertes de départ · sonnerie", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Pars dans… / pars maintenant, avec sonnerie et vibreur"
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                enableVibration(true); vibrationPattern = pattern
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_VIBRATE, "Alertes de départ · vibreur", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Pars dans… / pars maintenant, vibreur seul"
                setSound(null, null)
                enableVibration(true); vibrationPattern = pattern
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SILENT, "Alertes de départ · silencieuses", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Pars dans… / pars maintenant, sans son ni vibreur"
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopAction(context: Context): PendingIntent = PendingIntent.getService(
        context, 1,
        Intent(context, TripSessionService::class.java).setAction(TripSessionService.ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Notification unique du suivi. Avec [alert] = true, elle est republiée sur le canal prioritaire
     * (vibration, bandeau) ; la mise à jour suivante la repasse en silencieux.
     */
    fun session(context: Context, title: String, text: String, alert: Boolean = false, now: Boolean = false): Notification =
        NotificationCompat.Builder(context, if (alert) alertChannel(now) else CHANNEL_SESSION)
            .setSmallIcon(R.drawable.ic_stat_tram)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(!alert)
            .setPriority(if (alert) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setCategory(if (alert) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(openApp(context))
            .addAction(0, "Arrêter", stopAction(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    /** [now] : alerte « pars maintenant » (réglages dédiés), sinon réglages « avant le départ ». */
    fun updateSession(context: Context, title: String, text: String, alert: Boolean = false, now: Boolean = false) {
        notify(context, SESSION_ID, session(context, title, text, alert, now))
        if (alert) wake(context, now)
    }

    fun alert(context: Context, title: String, text: String, now: Boolean = false) {
        notifyAlert(context, title, text, now)
        wake(context, now)
    }

    /** Notification one-shot silencieuse (canal session) : n'écrase pas le suivi en cours, ni son ni wake. */
    fun info(context: Context, title: String, text: String) = notify(
        context, INFO_ID,
        NotificationCompat.Builder(context, CHANNEL_SESSION)
            .setSmallIcon(R.drawable.ic_stat_tram)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build(),
    )

    /** Sortie de veille : allume l'écran quelques secondes pour montrer l'alerte. */
    @Suppress("DEPRECATION")
    private fun wake(context: Context, now: Boolean) {
        if (!prefs.wake(now)) return
        val pm = context.getSystemService(PowerManager::class.java) ?: return
        if (pm.isInteractive) return
        runCatching {
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "tammaison:alert",
            ).acquire(5_000)
        }
    }

    private fun notifyAlert(context: Context, title: String, text: String, now: Boolean) = notify(
        context, ALERT_ID,
        NotificationCompat.Builder(context, alertChannel(now))
            .setSmallIcon(R.drawable.ic_stat_tram)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build(),
    )

    private fun notify(context: Context, id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        NotificationManagerCompat.from(context).notify(id, n)
    }
}
