package com.peretz.barkanwatch

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Copies the watched episodes from Trakt to TVmaze, in the background. */
class TvMazeSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val tv = TvMaze(applicationContext)
        val trakt = Trakt(applicationContext)
        if (!tv.connected || !tv.syncOn || !trakt.loggedIn) return Result.success()
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))
        return try {
            tv.status = "$time: " + tv.sync(trakt.watchedEpisodes())
            Result.success()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            tv.status = "$time: " + ((e as? TvMazeException)?.message ?: e.message ?: "הסנכרון נכשל")
            if (e is TvMazeException) Result.success() else Result.retry()
        }
    }

    companion object {
        private const val WORK = "tvmaze-sync"

        /** Sync in [delaySeconds] (marks made one after another are synced together). */
        fun soon(ctx: Context, delaySeconds: Long = 30) {
            val tv = TvMaze(ctx)
            if (!tv.connected || !tv.syncOn) return
            val req = OneTimeWorkRequestBuilder<TvMazeSyncWorker>()
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
