package com.curbalert.app.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.curbalert.app.Notifier
import com.curbalert.app.data.AspCalendar
import com.curbalert.app.data.NycRepository
import com.curbalert.app.data.Prefs
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Runs every ~2 hours in the background (and once right after you park):
 *  - from 5 PM on, if tomorrow has street cleaning at the car -> one reminder
 *  - any closure / film permit / event near the car we haven't alerted on -> alert
 */
class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        val car = prefs.car ?: return Result.success()
        val report = try {
            NycRepository.report(car, prefs.radiusFeet)
        } catch (e: Exception) {
            prefs.lastCheckError = e.message
            return Result.retry()
        }
        prefs.lastCheckMillis = System.currentTimeMillis()
        prefs.lastCheckError = report.errors.firstOrNull()

        // --- Street cleaning: evening-before reminder ---
        val now = LocalDateTime.now()
        val tomorrow = LocalDate.now().plusDays(1)
        if (now.hour >= 17 && prefs.cleaningNotifiedFor != tomorrow.toString() &&
            !AspCalendar.isSuspended(tomorrow)
        ) {
            // Only the block the car is actually on (nearest broom sign), both sides.
            val carBlock = report.cleaning.minByOrNull { it.distanceMeters }?.street
            val rules = report.cleaning.filter { it.street == carBlock && tomorrow.dayOfWeek in it.days }
            if (rules.isNotEmpty()) {
                val r = rules.minBy { it.distanceMeters }
                val dayName = tomorrow.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
                val window = if (r.start != null && r.end != null)
                    "${r.start.format(TF)}–${r.end.format(TF)}" else r.signText
                Notifier.show(
                    applicationContext, Notifier.CH_CLEANING, 1001,
                    "Street cleaning tomorrow",
                    "Tomorrow ($dayName) $window on ${r.street}" +
                        rules.mapNotNull { it.side }.distinct().joinToString("/").let { if (it.isNotBlank()) ", $it side" else "" } +
                        ". Move your car tonight or early tomorrow.",
                )
                prefs.cleaningNotifiedFor = tomorrow.toString()
            }
        }

        // --- New temporary restrictions near the car ---
        val seen = prefs.seenIds.toMutableSet()
        report.restrictions.filter { it.id !in seen }.forEach { r ->
            val whenTxt = listOfNotNull(r.start?.format(DTF), r.end?.format(DTF)).joinToString(" → ")
            Notifier.show(
                applicationContext, Notifier.CH_CLOSURES, r.id.hashCode(),
                "${r.kind.label} near your car${if (r.approximate) " (nearby block)" else ""}",
                "${r.location}\n$whenTxt\n${r.title}".trim(),
            )
            seen += r.id
        }
        prefs.seenIds = seen
        return Result.success()
    }

    companion object {
        private val TF = DateTimeFormatter.ofPattern("h:mm a")
        private val DTF = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
        private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedulePeriodic(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<CheckWorker>(2, TimeUnit.HOURS)
                .setConstraints(net).build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("periodic-check", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runNow(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<CheckWorker>().setConstraints(net).build()
            WorkManager.getInstance(ctx)
                .enqueueUniqueWork("check-now", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
