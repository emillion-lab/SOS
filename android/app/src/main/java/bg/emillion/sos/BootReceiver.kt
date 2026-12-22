package bg.emillion.sos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * След рестарт или обновяване Android не позволява услуга с локация да тръгне сама от фон.
 * Затова напомняме: едно докосване отваря приложението и SOS се включва.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Prefs.on(c) && !SosService.running) remind(c)
    }

    companion object {
        private const val ID = 4
        fun remind(c: Context) {
            Lang.load(c)
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel("off", tr("SOS е изключен", "SOS is off"), NotificationManager.IMPORTANCE_HIGH))
            nm.notify(ID, Notification.Builder(c, "off")
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFFE5121F.toInt())
                .setContentTitle(tr("SOS е изключен", "SOS is off"))
                .setContentText(tr("Докосни, за да го включиш пак", "Tap to turn it on again"))
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build())
        }
        fun clear(c: Context) = (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
    }
}
