package com.curbalert.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object Notifier {
    const val CH_CLEANING = "cleaning"
    const val CH_CLOSURES = "closures"
    const val CH_PARKED = "parked"

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_CLEANING, "Street cleaning", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Day-before reminders to move your car" },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CLOSURES, "Closures & permits", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "New street closures, film shoots and events near your car" },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_PARKED, "Parking auto-detected", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Your spot was saved automatically (Bluetooth or driving detection)" },
        )
    }

    fun show(ctx: Context, channel: String, id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }
}
