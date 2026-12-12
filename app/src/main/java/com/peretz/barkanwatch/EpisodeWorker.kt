package com.peretz.barkanwatch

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
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Every few hours: asks Trakt for the episodes of the followed shows that came out
 * since the last check, and shows a notification for each new one.
 */
class EpisodeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val trakt = Trakt(ctx)
        // Every few hours also copy to TVmaze what was marked on Trakt elsewhere (the website, other apps)
        TvMazeSyncWorker.soon(ctx, 0)
        val prefs = ctx.getSharedPreferences("notify", Context.MODE_PRIVATE)
        if (!trakt.loggedIn || !prefs.getBoolean("enabled", true)) return Result.success()
        val now = Instant.now()
        val since = Instant.ofEpochMilli(prefs.getLong("last", now.minusSeconds(6 * 3600).toEpochMilli()))
        val entries = try {
            trakt.calendar(LocalDate.now(ZoneId.systemDefault()).minusDays(1), 2)
        } catch (e: Exception) {
            return Result.retry()
        }
        val fresh = entries.filter { it.airs > since && it.airs <= now }
        prefs.edit().putLong("last", now.toEpochMilli()).apply()
        if (fresh.isEmpty()) return Result.success()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return Result.success()

        channel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val tmdb = Tmdb(ctx)
        val nm = NotificationManagerCompat.from(ctx)
        fresh.take(10).forEach { e ->
            val name = runCatching { tmdb.art(e.show)?.hebrew }.getOrNull() ?: e.show.title
            val text = e.episode.code + (if (e.episode.title.isNotBlank()) ": ${e.episode.title}" else "")
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("פרק חדש: $name")
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                nm.notify(e.episode.trakt, n)
            } catch (_: SecurityException) {
            }
        }
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "episodes"
        private const val WORK = "new-episodes"

        private fun channel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "פרקים חדשים", NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<EpisodeWorker>(4, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun setEnabled(ctx: Context, on: Boolean) =
            ctx.getSharedPreferences("notify", Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()

        fun isEnabled(ctx: Context) =
            ctx.getSharedPreferences("notify", Context.MODE_PRIVATE).getBoolean("enabled", true)
    }
}
