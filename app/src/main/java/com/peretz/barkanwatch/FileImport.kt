package com.peretz.barkanwatch

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Import of watched episodes from a file (made from the TVmaze account pages, without Premium).
 * First every show is checked against TVmaze and Trakt and a summary is shown; only after the user
 * approves are the missing episodes marked on Trakt. The plan is saved after each show, so the work
 * goes on from the same place when Android stops it.
 */
class ImportPlan(ctx: Context) {
    private val file = File(ctx.filesDir, "import_plan.json")

    fun load(): JSONObject? = synchronized(lock) { runCatching { JSONObject(file.readText()) }.getOrNull() }

    fun save(o: JSONObject) = synchronized(lock) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        Unit
    }

    fun clear() = synchronized(lock) { file.delete(); Unit }

    companion object {
        private val lock = Any()
        const val CHECKING = "checking"
        const val READY = "ready"
        const val IMPORTING = "importing"
        const val DONE = "done"
        const val FAILED = "failed" // stopped with a message; "resume" holds the phase to go back to

        /** The plan for a picked file. Throws with a message for the user when it isn't an import file. */
        fun fromFile(text: String): JSONObject {
            val src = runCatching { JSONObject(text) }.getOrNull()
            val shows = src?.takeIf { it.optString("format") == "barkan-watch-import" }?.optJSONArray("shows")
                ?: throw IllegalArgumentException("זה לא קובץ ייבוא של Barkan Watch.")
            LocalDate.parse(src.getString("asOf"))
            if (shows.length() == 0) throw IllegalArgumentException("הקובץ ריק.")
            return JSONObject().put("phase", CHECKING).put("asOf", src.getString("asOf")).put("shows", shows)
        }
    }
}

private fun JSONArray.items(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

private fun ruleOf(o: JSONObject) = WatchedRule(
    count = o.optInt("n"),
    before = o.optString("before").takeIf { it.isNotBlank() }?.let { ImportRules.parseEpisode(it) },
    not = o.optString("not").takeIf { it.isNotBlank() }?.let { ImportRules.parseEpisodes(it) },
    only = o.optString("only").takeIf { it.isNotBlank() }?.let { ImportRules.parseEpisodes(it) },
)

class FileImportWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val store = ImportPlan(applicationContext)
        val plan = store.load() ?: return Result.success()
        val phase = plan.optString("phase")
        if (phase != ImportPlan.CHECKING && phase != ImportPlan.IMPORTING) return Result.success()
        val trakt = Trakt(applicationContext)
        fun stop(message: String): Result {
            store.save(plan.put("phase", ImportPlan.FAILED).put("resume", phase).put("message", message))
            return Result.success()
        }
        if (!trakt.loggedIn) return stop("צריך להתחבר ל-Trakt ואז להמשיך.")
        return try {
            val seen = trakt.watchedEpisodes().associate { (show, eps) -> show.trakt to eps }
            if (phase == ImportPlan.CHECKING) check(store, plan, trakt, seen) else mark(store, plan, trakt, seen)
            Result.success()
        } catch (e: CancellationException) {
            throw e // Android stopped the work: it is started again later and goes on from the saved plan
        } catch (e: Exception) {
            when {
                !trakt.loggedIn -> stop("החיבור ל-Trakt פג. התחבר מחדש ואז המשך.")
                runAttemptCount >= 6 -> stop((e as? TraktException)?.message ?: (e as? TvMazeException)?.message ?: "אין חיבור לאינטרנט.")
                else -> Result.retry()
            }
        }
    }

    private suspend fun check(store: ImportPlan, plan: JSONObject, trakt: Trakt, seen: Map<Int, Set<Pair<Int, Int>>>) {
        val tv = TvMaze(applicationContext)
        val asOf = LocalDate.parse(plan.getString("asOf"))
        for (o in plan.getJSONArray("shows").items()) {
            if (o.has("state")) continue
            val info = tv.showEpisodes(o.getInt("id"))
            val watched = info?.let { ImportRules.resolve(ruleOf(o), it.episodes, asOf) }
            if (info == null) {
                o.put("state", "problem").put("why", "לא נמצאה ב-TVmaze")
            } else if (watched == null) {
                o.put("state", "problem").put("why", "מספר הפרקים לא מתאים לרשימת הפרקים (${o.optInt("n")} סומנו)")
            } else {
                val show = trakt.showByIds(info.tvdb, info.imdb)
                if (show == null) {
                    o.put("state", "problem").put("why", "לא נמצאה ב-Trakt")
                } else {
                    val missing = (watched - seen[show.trakt].orEmpty()).sortedWith(compareBy({ it.first }, { it.second }))
                    o.put("state", "checked").put("trakt", show.trakt).put("watched", watched.size)
                        .put("missing", JSONArray(missing.map { "${it.first}x${it.second}" }))
                }
            }
            store.save(plan)
        }
        store.save(plan.put("phase", ImportPlan.READY))
    }

    private suspend fun mark(store: ImportPlan, plan: JSONObject, trakt: Trakt, seen: Map<Int, Set<Pair<Int, Int>>>) {
        for (o in plan.getJSONArray("shows").items()) {
            if (o.optString("state") != "checked") continue
            val id = o.getInt("trakt")
            val list = o.getJSONArray("missing")
            // "seen" was read when this run began: what an interrupted run already marked isn't marked twice
            val missing = (0 until list.length()).mapNotNull { ImportRules.parseEpisode(list.getString(it)) }
                .filter { it !in seen[id].orEmpty() }
            var added = list.length() - missing.size
            if (missing.isNotEmpty()) {
                added += trakt.importEpisodes(id, missing.map { Triple(it.first, it.second, null) })
                delay(1100) // Trakt allows about one write a second
            }
            store.save(plan.also { o.put("state", "done").put("added", added) })
        }
        store.save(plan.put("phase", ImportPlan.DONE))
    }

    companion object {
        fun start(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<FileImportWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("file-import", ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(ctx: Context) { WorkManager.getInstance(ctx).cancelUniqueWork("file-import") }
    }
}

/** What the settings screen shows about the plan. */
private data class ImportView(
    val phase: String, val total: Int, val handled: Int, val toMark: List<Pair<String, Int>>, val already: Int,
    val problems: List<String>, val added: Int, val short: List<String>, val message: String,
)

private fun viewOf(plan: JSONObject?): ImportView? {
    plan ?: return null
    val phase = plan.optString("phase")
    val working = if (phase == ImportPlan.FAILED) plan.optString("resume") else phase
    val shows = plan.optJSONArray("shows")?.items() ?: return null
    fun missing(o: JSONObject) = o.optJSONArray("missing")?.length() ?: 0
    val known = shows.filter { it.optString("state") == "checked" || it.optString("state") == "done" }
    val toMark = known.filter { missing(it) > 0 }
    return ImportView(
        phase = phase,
        total = if (working == ImportPlan.IMPORTING) toMark.size else shows.size,
        handled = if (working == ImportPlan.IMPORTING) toMark.count { it.optString("state") == "done" } else shows.count { it.has("state") },
        toMark = toMark.map { it.optString("name") to missing(it) },
        already = known.size - toMark.size,
        problems = shows.filter { it.optString("state") == "problem" }.map { it.optString("name") + ": " + it.optString("why") },
        added = known.sumOf { it.optInt("added") },
        short = known.filter { it.optString("state") == "done" && it.optInt("added") < missing(it) }
            .map { "${it.optString("name")}: ${missing(it) - it.optInt("added")} פרקים" },
        message = plan.optString("message"),
    )
}

@Composable
fun FileImportSettings() {
    val ctx = LocalContext.current
    val store = remember { ImportPlan(ctx) }
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<ImportView?>(null) }
    var error by remember { mutableStateOf("") }
    var showList by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val gray = Color.DarkGray

    suspend fun refresh() { view = withContext(Dispatchers.IO) { viewOf(store.load()) } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            error = ""
            try {
                withContext(Dispatchers.IO) {
                    val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalArgumentException("לא הצלחתי לפתוח את הקובץ.")
                    store.save(ImportPlan.fromFile(text))
                }
                FileImportWorker.start(ctx)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = (e as? IllegalArgumentException)?.message ?: "לא הצלחתי לקרוא את הקובץ."
            }
            refresh()
        }
    }
    // The work runs in the background: follow it while the settings are open
    LaunchedEffect(Unit) { while (true) { refresh(); delay(1500) } }

    fun setPhase(phase: String) {
        scope.launch {
            withContext(Dispatchers.IO) { store.load()?.let { store.save(it.put("phase", phase)) } }
            FileImportWorker.start(ctx)
            refresh()
        }
    }
    fun drop() {
        FileImportWorker.cancel(ctx)
        scope.launch { withContext(Dispatchers.IO) { store.clear() }; confirm = false; showList = false; refresh() }
    }

    Text("ייבוא צפיות מקובץ", fontWeight = FontWeight.Bold)
    val v = view
    when (v?.phase) {
        ImportPlan.CHECKING -> {
            Text("בודק ${v.handled} מתוך ${v.total} סדרות. עוד לא מסומן כלום. אפשר לסגור את המסך, הבדיקה ממשיכה ברקע.", fontSize = 13.sp, color = gray)
            TextButton(onClick = { drop() }) { Text("בטל") }
        }
        ImportPlan.READY -> {
            Text("הבדיקה הסתיימה. יסומנו ב-Trakt ${v.toMark.sumOf { it.second }} פרקים ב-${v.toMark.size} סדרות. " +
                "ב-${v.already} סדרות הכול כבר מסומן.", fontSize = 14.sp)
            if (v.problems.isNotEmpty()) Text("${v.problems.size} סדרות לא יסומנו:\n" + v.problems.joinToString("\n"), fontSize = 13.sp, color = gray)
            if (v.toMark.isNotEmpty()) {
                TextButton(onClick = { showList = !showList }) { Text(if (showList) "הסתר את הרשימה" else "הצג מה יסומן") }
                if (showList) Text(v.toMark.joinToString("\n") { "${it.first}: ${it.second}" }, fontSize = 13.sp, color = gray)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (v.toMark.isNotEmpty()) Button(onClick = {
                    if (confirm) { confirm = false; setPhase(ImportPlan.IMPORTING) } else confirm = true
                }) { Text(if (confirm) "לחץ שוב לאישור" else "סמן ב-Trakt") }
                TextButton(onClick = { drop() }) { Text(if (v.toMark.isEmpty()) "סיום" else "בטל") }
            }
        }
        ImportPlan.IMPORTING ->
            Text("מסמן ב-Trakt: ${v.handled} מתוך ${v.total} סדרות. אפשר לסגור את המסך, הסימון ממשיך ברקע.", fontSize = 13.sp, color = gray)
        ImportPlan.DONE -> {
            Text("הייבוא הסתיים: ${v.added} פרקים סומנו ב-Trakt.", fontSize = 14.sp)
            if (v.short.isNotEmpty()) Text("פרקים ש-Trakt לא מכיר:\n" + v.short.joinToString("\n"), fontSize = 13.sp, color = gray)
            if (v.problems.isNotEmpty()) Text("${v.problems.size} סדרות לא סומנו:\n" + v.problems.joinToString("\n"), fontSize = 13.sp, color = gray)
            TextButton(onClick = { drop() }) { Text("סיום") }
        }
        ImportPlan.FAILED -> {
            Text("נעצר אחרי ${v.handled} מתוך ${v.total} סדרות. ${v.message}", fontSize = 13.sp, color = Color(0xFFC62828))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { store.load()?.let { store.save(it.put("phase", it.optString("resume"))) } }
                        FileImportWorker.start(ctx)
                        refresh()
                    }
                }) { Text("המשך") }
                TextButton(onClick = { drop() }) { Text("בטל") }
            }
        }
        else -> {
            Text("בוחרים קובץ ייבוא, האפליקציה בודקת מה חסר ב-Trakt ומציגה סיכום. הסימון מתחיל רק אחרי אישור.", fontSize = 13.sp, color = gray)
            Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text("בחר קובץ") }
        }
    }
    if (error.isNotBlank()) Text(error, fontSize = 13.sp, color = Color(0xFFC62828))
}
