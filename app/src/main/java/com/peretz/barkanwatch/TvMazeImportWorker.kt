package com.peretz.barkanwatch

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay

/**
 * One-time import from a TVmaze account to Trakt: episodes marked as watched on TVmaze are marked on
 * Trakt (only those not watched there yet, so no extra plays), and followed shows with nothing watched
 * go to the Trakt watchlist.
 */
class TvMazeImportWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val tv = TvMaze(applicationContext)
        val trakt = Trakt(applicationContext)
        if (!tv.connected || !trakt.loggedIn) {
            tv.importStatus = "צריך להיות מחובר גם ל-Trakt וגם ל-TVmaze."
            return Result.success()
        }
        try {
            val (shows, unknown) = tv.readAccount { tv.importStatus = it }
            var episodes = 0; var watchlisted = 0; var done = 0
            val notFound = ArrayList<String>()
            val failed = ArrayList<String>()
            shows.forEachIndexed { i, s ->
                tv.importStatus = "מייבא ${i + 1} מתוך ${shows.size}: ${s.name}"
                val show = runCatching { trakt.showByIds(s.tvdb, s.imdb) }.getOrNull()
                if (show == null) { notFound += s.name; return@forEachIndexed }
                if (s.watched.isNotEmpty()) {
                    val seen = runCatching { trakt.watchedIn(show) }.getOrDefault(emptySet())
                    val missing = s.watched.filter { (it.first to it.second) !in seen }
                    if (missing.isNotEmpty()) {
                        episodes += runCatching { trakt.importEpisodes(show, missing) }.getOrElse {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            failed += s.name; 0
                        }
                        delay(1100) // Trakt allows about one write a second
                    }
                } else if (s.followed) {
                    runCatching { trakt.importToWatchlist(show) }.onSuccess { watchlisted++ }
                    delay(1100)
                }
                done++
            }
            tv.importStatus = buildList {
                add("הייבוא הסתיים: $done סדרות, $episodes פרקים סומנו ב-Trakt")
                if (watchlisted > 0) add("$watchlisted סדרות בלי פרקים שנצפו נוספו לרשימת הצפייה")
                if (notFound.isNotEmpty()) add("לא נמצאו ב-Trakt: " + notFound.take(10).joinToString(", ") + if (notFound.size > 10) " ועוד ${notFound.size - 10}" else "")
                if (failed.isNotEmpty()) add("נכשלו (אפשר לייבא שוב): " + failed.take(10).joinToString(", "))
                if (unknown > 0) add("$unknown פרקים לא זוהו")
            }.joinToString(". ") + "."
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            tv.importStatus = "הייבוא נכשל: " + ((e as? TvMazeException)?.message ?: (e as? TraktException)?.message ?: e.message ?: "שגיאה")
        }
        return Result.success()
    }

    companion object {
        fun start(ctx: Context) {
            TvMaze(ctx).importStatus = "הייבוא מתחיל..."
            val req = OneTimeWorkRequestBuilder<TvMazeImportWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("tvmaze-import", ExistingWorkPolicy.KEEP, req)
        }
    }
}
