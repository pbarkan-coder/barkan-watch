package com.peretz.barkanwatch

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Red = Color(0xFFC62828)
private val zone: ZoneId get() = ZoneId.systemDefault()
private val dateFmt = DateTimeFormatter.ofPattern("dd/MM/yyyy")
private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
private val dayFmt = DateTimeFormatter.ofPattern("EEEE, d בMMMM", Locale("iw"))

private val genreNames = mapOf(
    "action" to "אקשן", "adventure" to "הרפתקאות", "animation" to "אנימציה", "anime" to "אנימה",
    "comedy" to "קומדיה", "crime" to "פשע", "documentary" to "תיעודי", "drama" to "דרמה",
    "family" to "משפחה", "fantasy" to "פנטזיה", "history" to "היסטוריה", "horror" to "אימה",
    "music" to "מוזיקה", "musical" to "מחזמר", "mystery" to "מסתורין", "romance" to "רומנטיקה",
    "science-fiction" to "מדע בדיוני", "thriller" to "מותחן", "war" to "מלחמה", "western" to "מערבון",
    "superhero" to "גיבורי על", "sports" to "ספורט", "reality" to "ריאליטי", "suspense" to "מתח",
    "mini-series" to "מיני סדרה", "soap" to "אופרת סבון", "talk-show" to "תוכנית אירוח",
    "game-show" to "שעשועון", "news" to "חדשות", "children" to "ילדים", "biography" to "ביוגרפיה",
    "short" to "סרט קצר", "holiday" to "חגים", "donghua" to "אנימציה סינית",
)

private fun genreName(g: String) = genreNames[g] ?: g

private fun openUrl(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun errorText(e: Throwable) = when (e) {
    is TraktException -> e.message ?: "שגיאה"
    is java.io.IOException -> "אין חיבור לאינטרנט, או ש-Trakt לא עונה."
    else -> "שגיאה: ${e.javaClass.simpleName}"
}

// ==================================================================== App

@Composable
fun App(trakt: Trakt, tmdb: Tmdb, onLoggedIn: () -> Unit) {
    var loggedIn by remember { mutableStateOf(trakt.loggedIn) }
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Red, onPrimary = Color.White,
            secondaryContainer = Color(0xFFFFDAD6), primaryContainer = Color(0xFFFFDAD6),
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF7F2F2)) {
            when {
                !trakt.configured -> Message(
                    "האפליקציה נבנתה בלי המפתחות של Trakt.\n" +
                        "צריך להוסיף ב-GitHub את הסוד TRAKT_CLIENT_ID ולבנות גרסה חדשה.",
                )
                !loggedIn -> LoginScreen(trakt) { loggedIn = true; onLoggedIn() }
                else -> MainScreen(trakt, tmdb) { trakt.logout(); loggedIn = false }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 17.sp)
    }
}

// ==================================================================== Sign in

/** The address Trakt opened after the user approved the sign-in (set by MainActivity). */
object AuthRedirect {
    var uri by mutableStateOf<Uri?>(null)
}

@Composable
private fun LoginScreen(trakt: Trakt, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val redirect = AuthRedirect.uri
    val scope = rememberCoroutineScope()

    // The sign-in runs in its own coroutine: clearing AuthRedirect.uri restarts this
    // effect, which must not cancel the token exchange that is under way.
    LaunchedEffect(redirect) {
        val r = redirect ?: return@LaunchedEffect
        working = true
        error = null
        scope.launch {
            try {
                trakt.finishLogin(r)
                onDone()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
            }
            working = false
        }
        AuthRedirect.uri = null
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Barkan Watch", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Red)
        Text("הסדרות והסרטים שלך ב-Trakt", fontSize = 17.sp)
        if (working) {
            CircularProgressIndicator()
            Text("מתחבר...")
        } else {
            Button(onClick = { error = null; openUrl(ctx, trakt.loginUrl()) }) { Text("התחבר ל-Trakt") }
            Text("ייפתח אתר Trakt. התחבר ואשר את הגישה, והדפדפן יחזיר אותך לאפליקציה.", fontSize = 15.sp, color = Color.Gray)
        }
        error?.let { Text(it, color = Red) }
    }
}

// ==================================================================== Main

/** Actions every screen can use: undoable messages, the title details, asking for a rating. */
private class Ui(
    val undoable: (String, suspend () -> Unit) -> Unit,
    val open: (Title) -> Unit,
    val askRate: (Title) -> Unit,
    val episodes: (Title) -> Unit,
    val search: () -> Unit,
)

private val LocalUi = staticCompositionLocalOf<Ui> { error("Ui not provided") }

private enum class Tab(val label: String, val icon: ImageVector) {
    UpNext("לראות עכשיו", Icons.Default.PlayArrow),
    Calendar("פרקים חדשים", Icons.Default.DateRange),
    History("ראיתי", Icons.Default.CheckCircle),
    Watchlist("רשימה", Icons.Default.List),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(trakt: Trakt, tmdb: Tmdb, onLogout: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.UpNext) }
    var refresh by remember { mutableIntStateOf(0) }
    // Coming back to the app after a while (an episode may have been watched elsewhere): reload, so the order is current
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var pausedAt = 0L
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> pausedAt = System.currentTimeMillis()
                androidx.lifecycle.Lifecycle.Event.ON_RESUME ->
                    if (pausedAt > 0 && System.currentTimeMillis() - pausedAt > 2 * 60_000L) refresh++
                else -> {}
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    var settings by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snack.showSnackbar(msg) } }
    var details by remember { mutableStateOf<Title?>(null) }
    var rateItem by remember { mutableStateOf<Title?>(null) }
    var episodesOf by remember { mutableStateOf<Title?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val ui = remember {
        Ui(
            undoable = { msg, undo ->
                scope.launch {
                    snack.currentSnackbarData?.dismiss()
                    val r = snack.showSnackbar(msg, actionLabel = "בטל", duration = SnackbarDuration.Long)
                    if (r == SnackbarResult.ActionPerformed) {
                        try {
                            undo()
                            refresh++
                            snack.showSnackbar("הסימון בוטל ב-Trakt")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            snack.showSnackbar(errorText(e))
                        }
                    }
                }
            },
            open = { details = it },
            askRate = { rateItem = it },
            episodes = { episodesOf = it },
            search = { searchOpen = true },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (searchOpen) "חיפוש" else tab.label) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Red, titleContentColor = Color.White, actionIconContentColor = Color.White),
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen }) { Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search, "חיפוש") }
                    IconButton(onClick = { refresh++ }) { Icon(Icons.Default.Refresh, "רענן") }
                    IconButton(onClick = { settings = true }) { Icon(Icons.Default.Settings, "הגדרות") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; searchOpen = false },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label, fontSize = 12.sp) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        CompositionLocalProvider(LocalUi provides ui) {
            Column(Modifier.padding(pad).fillMaxSize()) {
                UpdateBanner()
                if (searchOpen) SearchScreen(trakt, tmdb, toast, onClose = { searchOpen = false })
                else when (tab) {
                    Tab.UpNext -> UpNextScreen(trakt, tmdb, refresh, toast)
                    Tab.Calendar -> CalendarScreen(trakt, tmdb, refresh, toast)
                    Tab.History -> HistoryScreen(trakt, tmdb, refresh)
                    Tab.Watchlist -> WatchlistScreen(trakt, tmdb, refresh, toast)
                }
            }
        }
    }
    details?.let { t ->
        DetailsDialog(trakt, tmdb, t, onClose = { details = null }, onChanged = { refresh++ }, toast = toast,
            onRate = { details = null; rateItem = t },
            onEpisodes = if (t.isMovie) null else ({ details = null; episodesOf = t }))
    }
    episodesOf?.let { t ->
        EpisodesDialog(trakt, tmdb, t, onClose = { changed -> episodesOf = null; if (changed) refresh++ }, toast = toast)
    }
    rateItem?.let { t ->
        RateDialog(trakt, tmdb, t, onClose = { rateItem = null }, onSaved = { msg -> rateItem = null; toast(msg); if (tab == Tab.History) refresh++ })
    }
    if (settings) SettingsDialog(trakt, tmdb, onClose = { settings = false }, onLogout = { settings = false; onLogout() })
}

/** Loads a list for a tab; reloads when the refresh button is pressed. */
@Composable
private fun <T> rememberLoad(refresh: Int, load: suspend () -> T): Triple<T?, String?, Boolean> {
    var data by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(refresh) {
        loading = true
        error = null
        try {
            data = load()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = errorText(e)
        }
        loading = false
    }
    return Triple(data, error, loading)
}

@Composable
private fun LoadState(loading: Boolean, error: String?, empty: Boolean, emptyText: String) {
    when {
        loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        error != null -> Text(error, Modifier.padding(16.dp), color = Red)
        empty -> Text(emptyText, Modifier.padding(16.dp), fontSize = 16.sp)
    }
}

// ==================================================================== Title card

@Composable
private fun TitleCard(
    item: Title,
    tmdb: Tmdb,
    lines: List<String>,
    extra: @Composable ColumnScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val ui = LocalUi.current
    var art by remember(item.key) { mutableStateOf(tmdb.cached(item)) }
    LaunchedEffect(item.key) { if (art == null) art = runCatching { tmdb.art(item) }.getOrNull() }
    val hebrew = art?.hebrew
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clickable { ui.open(item) },
        colors = CardDefaults.cardColors(containerColor = Color.White),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp, 84.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFE0E0E0)),
                contentAlignment = Alignment.Center,
            ) {
                val poster = art?.poster
                if (poster != null) {
                    AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text(if (item.isMovie) "🎬" else "📺", fontSize = 24.sp)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(hebrew ?: item.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (hebrew != null) Text(item.title, fontSize = 13.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                lines.filter { it.isNotBlank() }.forEach { Text(it, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                extra()
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) { Row(content = actions) }
        }
    }
}

private fun kindYear(t: Title) = (if (t.isMovie) "סרט" else "סדרה") + (t.year?.let { " · $it" } ?: "")

private fun episodeLine(e: Episode) = e.code + if (e.title.isNotBlank()) ": ${e.title}" else ""

// ==================================================================== Up next

@Composable
private fun UpNextScreen(trakt: Trakt, tmdb: Tmdb, refresh: Int, toast: (String) -> Unit) {
    val ui = LocalUi.current
    val (loaded, error, loading) = rememberLoad(refresh) { trakt.upNext() }
    var list by remember(loaded) { mutableStateOf(loaded?.next) }
    val waiting = loaded?.waiting.orEmpty()
    var busy by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column {
        LoadState(loading && list == null, error, false, "")
        val shows = list ?: return@Column
        LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
            item(key = "search") {
                OutlinedButton(onClick = ui.search, modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                    Icon(Icons.Default.Search, null)
                    Spacer(Modifier.width(6.dp))
                    Text("חפש סדרה כדי לסמן עונות ופרקים שראית")
                }
            }
            if (shows.isEmpty() && waiting.isEmpty()) item(key = "empty") {
                Text("אין סדרות שאתה באמצע שלהן. חפש סדרה למעלה וסמן את הפרקים שראית.", Modifier.padding(16.dp), fontSize = 16.sp)
            }
            items(shows, key = { it.show.key }) { u ->
                TitleCard(
                    u.show, tmdb,
                    lines = listOf("הבא: " + episodeLine(u.next), "ראית ${u.completed} מתוך ${u.aired} פרקים"),
                    extra = {
                        if (u.aired > 0) LinearProgressIndicator(
                            progress = { u.completed.toFloat() / u.aired },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    },
                    actions = {
                        Button(
                            enabled = busy == null,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            onClick = {
                                busy = u.show.key
                                scope.launch {
                                    try {
                                        trakt.markEpisode(u.next)
                                        val updated = runCatching { trakt.progress(u.show, Instant.now()) }.getOrNull()
                                        list = list?.let { l ->
                                            if (updated == null) l.filter { it.show.key != u.show.key }
                                            else listOf(updated) + l.filter { it.show.key != u.show.key }
                                        }
                                        val ep = u.next
                                        ui.undoable("סומן ב-Trakt: ${ep.code}") { trakt.undoEpisode(ep) }
                                        if (updated == null) ui.askRate(u.show)
                                    } catch (e: Exception) {
                                        toast(errorText(e))
                                    }
                                    busy = null
                                }
                            },
                        ) { Text(if (busy == u.show.key) "..." else "ראיתי") }
                    },
                )
            }
            if (waiting.isNotEmpty()) {
                item(key = "waiting") {
                    Text(
                        "ראית הכל, מחכות לפרקים חדשים", Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 2.dp),
                        fontWeight = FontWeight.Bold, color = Color.DarkGray, fontSize = 16.sp,
                    )
                }
                items(waiting, key = { "w" + it.show.key }) { w ->
                    val next = w.next
                    // TVmaze often knows new episodes (Israeli shows especially) before Trakt does
                    val ctx = LocalContext.current
                    var tv by remember(w.show.key) { mutableStateOf<TvMaze.Schedule?>(null) }
                    LaunchedEffect(w.show.key) { tv = runCatching { TvMaze(ctx).schedule(w.show) }.getOrNull() }
                    val now = Instant.now()
                    val tvNext = tv?.next
                    val tvPrev = tv?.previous?.takeIf { it.airs != null && it.airs.isAfter(now.minusSeconds(30L * 86400)) }
                    TitleCard(
                        w.show, tmdb,
                        lines = listOfNotNull(
                            when {
                                next != null && w.airs != null -> "הבא: ${next.code}, ייצא ב-" + w.airs.atZone(zone).format(dateFmt)
                                next != null -> "הבא: ${next.code}, תאריך עוד לא ידוע"
                                tvNext != null -> null
                                else -> "עונה חדשה עוד לא הוכרזה"
                            },
                            tvPrev?.let { "לפי TVmaze יצא: עונה ${it.season}, פרק ${it.number}, ב-" + it.airs!!.atZone(zone).format(dateFmt) },
                            tvNext?.takeIf { next == null || w.airs == null }?.let {
                                "לפי TVmaze הבא: עונה ${it.season}, פרק ${it.number}" +
                                    (it.airs?.let { a -> ", ייצא ב-" + a.atZone(zone).format(dateFmt) } ?: "")
                            },
                            "ראית ${w.completed} פרקים",
                        ),
                    )
                }
            }
        }
    }
}

// ==================================================================== Search

/**
 * Search in Hebrew goes through TMDB (Trakt knows English names), otherwise straight to Trakt.
 * TVmaze is searched too: it knows Israeli shows by their names on TheTVDB (and a TheTVDB link or
 * "tvdb 12345" finds a show by its id). Its matches come first: they are exact name matches.
 */
private suspend fun findTitles(ctx: android.content.Context, trakt: Trakt, tmdb: Tmdb, q: String): List<Title> = coroutineScope {
    val tvdbId = Regex("""(?:thetvdb\.com/series/|tvdb\s*:?\s*)(\d+)""", RegexOption.IGNORE_CASE).find(q)?.groupValues?.get(1)?.toIntOrNull()
    if (tvdbId != null) return@coroutineScope listOfNotNull(runCatching { trakt.showByIds(tvdbId, null) }.getOrNull())
    // An IMDb link or id (tt1234567), or a trakt.tv link
    Regex("""tt\d{5,}""").find(q)?.value?.let { imdb ->
        return@coroutineScope listOfNotNull(runCatching { trakt.showByIds(null, imdb) }.getOrNull())
    }
    Regex("""trakt\.tv/(shows|movies)/([^/?#\s]+)""").find(q)?.let { m ->
        return@coroutineScope listOfNotNull(trakt.bySlug(m.groupValues[2], m.groupValues[1] == "movies"))
    }
    val main = async {
        if (Tmdb.hasHebrew(q) && tmdb.enabled) {
            tmdb.search(q).map { (id, movie) -> async { runCatching { trakt.byTmdb(id, movie) }.getOrNull() } }
                .awaitAll().filterNotNull()
        } else trakt.search(q)
    }
    val maze = async {
        runCatching {
            TvMaze(ctx).searchShows(q).filter { (name, _, _) -> name.equals(q, true) || name.contains(q, true) }
                .map { (_, tvdb, imdb) -> async { runCatching { trakt.showByIds(tvdb, imdb) }.getOrNull() } }
                .awaitAll().filterNotNull()
        }.getOrDefault(emptyList())
    }
    (maze.await() + main.await()).distinctBy { it.key }
}

@Composable
private fun SearchScreen(trakt: Trakt, tmdb: Tmdb, toast: (String) -> Unit, onClose: () -> Unit) {
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Title>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var service by rememberSaveable { mutableStateOf<String?>(null) }
    var movies by rememberSaveable { mutableStateOf(false) }
    var serviceNote by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var providerIds by remember { mutableStateOf<List<Int>>(emptyList()) }
    val ctx = LocalContext.current
    androidx.activity.compose.BackHandler(onBack = onClose)

    /** Popular titles on a streaming service in Israel (TMDB/JustWatch data), shown as Trakt titles. */
    fun browse(name: String, more: Boolean = false) {
        searching = true
        scope.launch {
            try {
                if (!more) {
                    val words = SERVICES.first { it.first == name }.second
                    val found = tmdb.providers(!movies).filter { (_, n) -> words.any { w -> n.lowercase().contains(w) } }
                    providerIds = found.map { it.first }
                    page = 1
                    // Titles marked by hand as airing on this service come first
                    val mine = PlacesStore(ctx).all().filter { (t, p) ->
                        t.isMovie == movies && when (name) {
                            "yes" -> p.yes
                            "קשת 12" -> p.keshet
                            "Netflix" -> p.netflix
                            "כאן 11" -> p.kan
                            else -> words.any { w -> p.other.lowercase().contains(w) }
                        }
                    }.map { it.first }
                    serviceNote = (if (mine.isNotEmpty()) "${mine.size} שסימנת ידנית קודם. " else "") +
                        if (found.isEmpty()) "TMDB לא מכיר את $name כשירות צפייה בישראל."
                        else "אחר כך לפי TMDB (מידע של JustWatch): " + found.joinToString(", ") { it.second } + ", הפופולריים קודם."
                    results = mine
                } else page++
                val ids = tmdb.onServices(providerIds, !movies, page)
                val gate = kotlinx.coroutines.sync.Semaphore(6)
                val titles = coroutineScope {
                    ids.map { id -> async { gate.acquire(); try { runCatching { trakt.byTmdb(id, movies) }.getOrNull() } finally { gate.release() } } }
                        .awaitAll().filterNotNull()
                }
                results = (results.orEmpty() + titles).distinctBy { it.key }
            } catch (e: Exception) {
                if (isCancel(e)) throw e
                toast(errorText(e))
            }
            searching = false
        }
    }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        service = null; serviceNote = null
        searching = true
        scope.launch {
            results = try {
                findTitles(ctx, trakt, tmdb, q)
            } catch (e: Exception) {
                if (isCancel(e)) throw e
                toast(errorText(e))
                null
            }
            searching = false
        }
    }

    Column {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            singleLine = true,
            placeholder = { Text(if (tmdb.enabled) "שם בעברית או באנגלית, או קישור IMDb / TheTVDB / Trakt" else "שם של סדרה או סרט באנגלית") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; results = null }) { Icon(Icons.Default.Clear, "נקה") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
        )
        if (tmdb.enabled) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SERVICES.forEach { (name, _) ->
                    FilterChip(selected = service == name, onClick = {
                        if (service == name) { service = null; serviceNote = null; results = null }
                        else { service = name; query = ""; browse(name) }
                    }, label = { Text(name) })
                }
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = !movies, onClick = { movies = false; service?.let { browse(it) } }, label = { Text("סדרות") })
                FilterChip(selected = movies, onClick = { movies = true; service?.let { browse(it) } }, label = { Text("סרטים") })
            }
        }
        serviceNote?.let { Text(it, Modifier.padding(horizontal = 14.dp, vertical = 2.dp), fontSize = 12.sp, color = Color.Gray) }
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        val found = results
        if (found == null) {
            Text("בסדרה: \"עונות ופרקים\" פותח את כל הפרקים, ושם מסמנים מה ראית, פרק אחד או עונה שלמה.",
                Modifier.padding(16.dp), color = Color.Gray)
            return@Column
        }
        if (found.isEmpty() && !searching) Text("לא נמצאו תוצאות.", Modifier.padding(16.dp))
        LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
            items(found, key = { "f" + it.key }) { t ->
                TitleCard(
                    t, tmdb,
                    lines = listOf(kindYear(t), t.overview.take(120)),
                    actions = {
                        if (!t.isMovie) {
                            Button(contentPadding = PaddingValues(horizontal = 10.dp), onClick = { ui.episodes(t) }) { Text("עונות ופרקים", fontSize = 13.sp) }
                        } else {
                            Button(enabled = busy == null, contentPadding = PaddingValues(horizontal = 10.dp), onClick = {
                                busy = t.key
                                scope.launch {
                                    try {
                                        trakt.markMovie(t)
                                        ui.undoable("סומן כנצפה ב-Trakt") { trakt.undoMovie(t) }
                                        ui.askRate(t)
                                    } catch (e: Exception) {
                                        if (isCancel(e)) throw e
                                        toast(errorText(e))
                                    }
                                    busy = null
                                }
                            }) { Text(if (busy == t.key) "..." else "ראיתי") }
                        }
                    },
                )
            }
            if (service != null && providerIds.isNotEmpty() && found.isNotEmpty()) item(key = "more") {
                TextButton(enabled = !searching, onClick = { service?.let { browse(it, more = true) } },
                    modifier = Modifier.fillMaxWidth()) { Text(if (searching) "טוען..." else "עוד") }
            }
        }
    }
}

/** Streaming services for browsing, with the words that find them in TMDB's list of Israeli services. */
private val SERVICES = listOf(
    "yes" to listOf("yes"),
    "כאן 11" to listOf("kan", "כאן"),
    "קשת 12" to listOf("keshet", "קשת", "mako"),
    "HOT" to listOf("hot"),
    "Netflix" to listOf("netflix"),
    "Disney+" to listOf("disney"),
    "Apple TV+" to listOf("apple tv"),
    "Prime Video" to listOf("prime video", "amazon"),
    "Max" to listOf("max"),
)

// ==================================================================== Seasons and episodes

@Composable
private fun EpisodesDialog(trakt: Trakt, tmdb: Tmdb, show: Title, onClose: (Boolean) -> Unit, toast: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var seasons by remember { mutableStateOf<List<Trakt.Season>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf(setOf<Int>()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf(false) }
    val name = tmdb.cached(show)?.hebrew ?: show.title
    val now = Instant.now()

    suspend fun reload() {
        val s = trakt.seasons(show)
        seasons = s
        if (open.isEmpty()) {
            // Open the first season that still has an aired, unwatched episode
            s.firstOrNull { se -> se.episodes.any { !it.watched && (it.airs?.isBefore(now) == true) } }?.let { open = setOf(it.number) }
        }
    }

    LaunchedEffect(show.key) {
        try { reload() } catch (e: Exception) { if (isCancel(e)) throw e; error = errorText(e) }
    }

    fun doAct(key: String, what: suspend () -> Unit, after: (() -> Unit)? = null) {
        busy = key
        scope.launch {
            try {
                what()
                changed = true
                after?.invoke()
            } catch (e: Exception) {
                if (isCancel(e)) throw e
                toast(errorText(e))
            }
            busy = null
        }
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = { onClose(changed) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF7F2F2)) {
            Column {
                Row(Modifier.fillMaxWidth().background(Red).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f).padding(horizontal = 8.dp), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { onClose(changed) }) { Icon(Icons.Default.Close, "סגור", tint = Color.White) }
                }
                if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                val list = seasons
                when {
                    error != null -> Text(error!!, Modifier.padding(16.dp), color = Red)
                    list == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    list.isEmpty() -> Text("אין מידע על עונות ופרקים.", Modifier.padding(16.dp))
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                        list.forEach { season ->
                            val aired = season.episodes.filter { it.airs?.isBefore(now) == true }
                            val seen = season.episodes.count { it.watched }
                            val allSeen = aired.isNotEmpty() && aired.all { it.watched }
                            val expanded = season.number in open
                            item(key = "s${season.number}") {
                                Card(
                                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)
                                        .clickable { open = if (expanded) open - season.number else open + season.number },
                                    colors = CardDefaults.cardColors(containerColor = if (allSeen) Color(0xFFE8F5E9) else Color.White),
                                ) {
                                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
                                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                            Text("עונה ${season.number}", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                            Text("ראית $seen מתוך ${season.episodes.size} פרקים", fontSize = 13.sp, color = Color.Gray)
                                        }
                                        val key = "season${season.number}"
                                        if (allSeen) {
                                            TextButton(enabled = busy == null, onClick = {
                                                doAct(key, { trakt.unmarkSeason(show, season.number) }) { scope.launch { runCatching { reload() } } }
                                            }) { Text("בטל סימון", color = Red) }
                                        } else if (aired.isNotEmpty()) {
                                            Button(enabled = busy == null, contentPadding = PaddingValues(horizontal = 10.dp), onClick = {
                                                doAct(key, { trakt.markSeason(show, season.number) }) {
                                                    scope.launch { runCatching { reload() } }
                                                    toast("עונה ${season.number} סומנה ב-Trakt")
                                                }
                                            }) { Text("ראיתי את כל העונה", fontSize = 13.sp) }
                                        }
                                    }
                                }
                            }
                            if (expanded) {
                                items(season.episodes, key = { "e${it.episode.trakt}" }) { row ->
                                    val ep = row.episode
                                    val hasAired = row.airs?.isBefore(now) == true
                                    val toggle = {
                                        doAct("e${ep.trakt}", {
                                            if (row.watched) trakt.unmarkEpisode(ep) else trakt.markEpisode(ep)
                                        }) {
                                            seasons = seasons?.map { s ->
                                                if (s.number != season.number) s
                                                else s.copy(episodes = s.episodes.map { if (it.episode.trakt == ep.trakt) it.copy(watched = !row.watched) else it })
                                            }
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().padding(start = 24.dp, end = 10.dp)
                                            .clickable(enabled = hasAired && busy == null) { toggle() },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = row.watched, enabled = hasAired && busy == null, onCheckedChange = { toggle() })
                                        Column(Modifier.weight(1f)) {
                                            Text("פרק ${ep.number}" + if (ep.title.isNotBlank()) ": ${ep.title}" else "", fontSize = 15.sp,
                                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            val date = row.airs?.atZone(zone)?.format(dateFmt)
                                            Text(
                                                when {
                                                    date == null -> "תאריך לא ידוע"
                                                    hasAired -> date
                                                    else -> "ייצא ב-$date"
                                                },
                                                fontSize = 12.sp, color = Color.Gray,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================================================================== Calendar

@Composable
private fun CalendarScreen(trakt: Trakt, tmdb: Tmdb, refresh: Int, toast: (String) -> Unit) {
    val ui = LocalUi.current
    val today = LocalDate.now(zone)
    val (entries, error, loading) = rememberLoad(refresh) { trakt.calendar(today.minusDays(7), 22) }
    var done by remember { mutableStateOf(setOf<Int>()) }
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState()

    // Rows: a date header followed by that day's episodes
    val rows: List<Any> = remember(entries) {
        entries.orEmpty().groupBy { it.airs.atZone(zone).toLocalDate() }.toSortedMap()
            .flatMap { (day, list) -> listOf<Any>(day) + list }
    }
    LaunchedEffect(rows) {
        val i = rows.indexOfFirst { it is LocalDate && !it.isBefore(today) }
        if (i > 0) state.scrollToItem(i)
    }

    Column {
        LoadState(loading && entries == null, error, entries?.isEmpty() == true,
            "אין פרקים בשבוע האחרון ובשבועיים הקרובים בסדרות שאתה עוקב אחריהן.")
        if (entries == null) return@Column
        LazyColumn(state = state, contentPadding = PaddingValues(vertical = 6.dp)) {
            items(rows, key = { r -> if (r is LocalDate) "d$r" else (r as CalendarEntry).let { "e${it.episode.trakt}" } }) { r ->
                if (r is LocalDate) {
                    val label = when (r) {
                        today -> "היום"
                        today.plusDays(1) -> "מחר"
                        today.minusDays(1) -> "אתמול"
                        else -> r.format(dayFmt)
                    }
                    Text(
                        label, Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp),
                        fontWeight = FontWeight.Bold, color = if (r == today) Red else Color.DarkGray, fontSize = 16.sp,
                    )
                } else {
                    val e = r as CalendarEntry
                    val aired = !e.airs.isAfter(Instant.now())
                    TitleCard(
                        e.show, tmdb,
                        lines = listOf(episodeLine(e.episode), (if (aired) "יצא ב-" else "ייצא ב-") + e.airs.atZone(zone).format(timeFmt)),
                        actions = {
                            if (aired) {
                                val marked = e.episode.trakt in done
                                OutlinedButton(
                                    enabled = !marked,
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    onClick = {
                                        scope.launch {
                                            try {
                                                trakt.markEpisode(e.episode)
                                                done = done + e.episode.trakt
                                                val ep = e.episode
                                                ui.undoable("סומן ב-Trakt: ${ep.code}") {
                                                    trakt.undoEpisode(ep)
                                                    done = done - ep.trakt
                                                }
                                            } catch (ex: Exception) {
                                                toast(errorText(ex))
                                            }
                                        }
                                    },
                                ) { Text(if (marked) "✓" else "ראיתי") }
                            }
                        },
                    )
                }
            }
        }
    }
}

// ==================================================================== History

@Composable
private fun <T> FilterMenu(label: String, options: List<Pair<String, T?>>, selected: T?, onSelect: (T?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(options.firstOrNull { it.second == selected && selected != null }?.first ?: label) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("הכל") }, onClick = { onSelect(null); open = false })
            options.forEach { (name, value) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { onSelect(value); open = false })
            }
        }
    }
}

@Composable
private fun HistoryScreen(trakt: Trakt, tmdb: Tmdb, refresh: Int) {
    val (all, error, loading) = rememberLoad(refresh) { trakt.watched() }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var minRating by rememberSaveable { mutableStateOf<Int?>(null) }

    val list = all.orEmpty()
    val years = remember(all) { list.mapNotNull { it.item.year }.distinct().sortedDescending() }
    val genres = remember(all) { list.flatMap { it.item.genres }.distinct().sortedBy { genreName(it) } }
    val q = query.trim().lowercase()
    val shown = list.filter { w ->
        (kind == null || w.item.type == kind) &&
            (year == null || w.item.year == year) &&
            (genre == null || genre in w.item.genres) &&
            (minRating == null || (w.rating ?: 0) >= minRating!!) &&
            (q.isEmpty() || w.item.title.lowercase().contains(q) ||
                tmdb.cached(w.item)?.hebrew?.lowercase()?.contains(q) == true)
    }

    Column {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            singleLine = true, placeholder = { Text("חיפוש בשם") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "נקה") } },
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterMenu("סוג", listOf("סרטים" to "movie", "סדרות" to "show"), kind) { kind = it }
            FilterMenu("שנה", years.map { it.toString() to it }, year) { year = it }
            FilterMenu("ז'אנר", genres.map { genreName(it) to it }, genre) { genre = it }
            FilterMenu("ציון", (10 downTo 5).map { (if (it == 10) "10" else "$it ומעלה") to it }, minRating) { minRating = it }
        }
        LoadState(loading && all == null, error, all?.isEmpty() == true, "עוד לא סימנת ב-Trakt סרטים או סדרות שראית.")
        if (all == null) return@Column
        Text(
            "${shown.size} כותרים" + if (shown.size != list.size) " מתוך ${list.size}" else "",
            Modifier.padding(horizontal = 14.dp, vertical = 2.dp), color = Color.Gray, fontSize = 13.sp,
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 6.dp)) {
            items(shown, key = { it.item.key }) { w ->
                val seen = w.lastWatched?.atZone(zone)?.format(dateFmt)?.let { "צפייה אחרונה: $it" } ?: ""
                val plays = when {
                    w.item.isMovie && w.plays > 1 -> " · ${w.plays} צפיות"
                    !w.item.isMovie && w.plays > 0 -> " · ${w.plays} פרקים"
                    else -> ""
                }
                TitleCard(
                    w.item, tmdb,
                    lines = listOf(
                        kindYear(w.item) + (w.item.genres.take(3).takeIf { it.isNotEmpty() }?.joinToString(", ", " · ") { genreName(it) } ?: ""),
                        seen + plays,
                        w.rating?.let { "★ $it/10" } ?: "",
                    ),
                )
            }
        }
    }
}

// ==================================================================== Watchlist

@Composable
private fun WatchlistScreen(trakt: Trakt, tmdb: Tmdb, refresh: Int, toast: (String) -> Unit) {
    val ui = LocalUi.current
    val (loaded, error, loading) = rememberLoad(refresh) { trakt.watchlist() }
    var list by remember(loaded) { mutableStateOf(loaded) }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Title>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listed = list.orEmpty().map { it.item.key }.toSet()

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        searching = true
        scope.launch {
            results = try {
                if (Tmdb.hasHebrew(q) && tmdb.enabled) {
                    coroutineScope {
                        tmdb.search(q).map { (id, movie) -> async { runCatching { trakt.byTmdb(id, movie) }.getOrNull() } }
                            .awaitAll().filterNotNull()
                    }
                } else {
                    trakt.search(q)
                }
            } catch (e: Exception) {
                toast(errorText(e))
                null
            }
            searching = false
        }
    }

    fun act(item: Title, what: suspend () -> Unit, done: String?, after: () -> Unit) {
        busy = item.key
        scope.launch {
            try {
                what()
                after()
                done?.let(toast)
            } catch (e: Exception) {
                toast(errorText(e))
            }
            busy = null
        }
    }

    Column {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            singleLine = true,
            placeholder = { Text(if (tmdb.enabled) "חיפוש סרט או סדרה להוספה" else "חיפוש סרט או סדרה (באנגלית)") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (results != null || query.isNotEmpty()) IconButton(onClick = { query = ""; results = null }) { Icon(Icons.Default.Clear, "נקה") }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
        )
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())

        val found = results
        if (found != null) {
            Text(
                if (found.isEmpty()) "לא נמצאו תוצאות." else "תוצאות החיפוש",
                Modifier.padding(horizontal = 14.dp, vertical = 4.dp), fontWeight = FontWeight.Bold,
            )
            LazyColumn {
                items(found, key = { "s" + it.key }) { t ->
                    TitleCard(
                        t, tmdb,
                        lines = listOf(kindYear(t), t.overview.take(120)),
                        actions = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (t.key in listed) {
                                    Text("ברשימה ✓", color = Red, fontSize = 13.sp)
                                } else {
                                    Button(enabled = busy == null, contentPadding = PaddingValues(horizontal = 10.dp), onClick = {
                                        act(t, { trakt.addToWatchlist(t) }, "נוסף לרשימה") {
                                            list = listOf(Listed(t, Instant.now())) + list.orEmpty()
                                        }
                                    }) { Text("+ לרשימה") }
                                }
                                if (t.isMovie) {
                                    TextButton(enabled = busy == null, onClick = {
                                        act(t, { trakt.markMovie(t) }, null) {
                                            list = list?.filter { it.item.key != t.key }
                                            ui.undoable("סומן כנצפה ב-Trakt") { trakt.undoMovie(t) }
                                            ui.askRate(t)
                                        }
                                    }) { Text("ראיתי") }
                                }
                            }
                        },
                    )
                }
            }
            return@Column
        }

        LoadState(loading && list == null, error, list?.isEmpty() == true, "הרשימה ריקה. חפש למעלה סרט או סדרה כדי להוסיף.")
        val saved = list ?: return@Column
        LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
            items(saved, key = { it.item.key }) { l ->
                val t = l.item
                TitleCard(
                    t, tmdb,
                    lines = listOf(
                        kindYear(t) + (t.genres.take(3).takeIf { it.isNotEmpty() }?.joinToString(", ", " · ") { genreName(it) } ?: ""),
                        l.listedAt?.atZone(zone)?.format(dateFmt)?.let { "נוסף: $it" } ?: "",
                    ),
                    actions = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (t.isMovie) {
                                Button(enabled = busy == null, contentPadding = PaddingValues(horizontal = 10.dp), onClick = {
                                    act(t, { trakt.markMovie(t); runCatching { trakt.removeFromWatchlist(t) } }, null) {
                                        list = list?.filter { it.item.key != t.key }
                                        ui.undoable("סומן כנצפה והוסר מהרשימה") {
                                            trakt.undoMovie(t)
                                            trakt.addToWatchlist(t)
                                        }
                                        ui.askRate(t)
                                    }
                                }) { Text(if (busy == t.key) "..." else "ראיתי") }
                            }
                            IconButton(enabled = busy == null, onClick = {
                                act(t, { trakt.removeFromWatchlist(t) }, null) {
                                    list = list?.filter { it.item.key != t.key }
                                    ui.undoable("הוסר מהרשימה") { trakt.addToWatchlist(t) }
                                }
                            }) { Icon(Icons.Default.Delete, "הסר מהרשימה", tint = Color.Gray) }
                        }
                    },
                )
            }
        }
    }
}

// ==================================================================== Details and rating

private val ratingWords = mapOf(
    1 to "גרוע מאוד", 2 to "גרוע", 3 to "חלש", 4 to "לא משהו", 5 to "בינוני",
    6 to "סביר", 7 to "טוב", 8 to "טוב מאוד", 9 to "מצוין", 10 to "מושלם",
)

private fun isCancel(e: Throwable) = e is kotlinx.coroutines.CancellationException

@Composable
private fun DetailsDialog(
    trakt: Trakt, tmdb: Tmdb, item: Title,
    onClose: () -> Unit, onChanged: () -> Unit, toast: (String) -> Unit, onRate: () -> Unit,
    onEpisodes: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val art = tmdb.cached(item)
    var rating by remember { mutableStateOf<Int?>(null) }
    var play by remember { mutableStateOf<Trakt.Play?>(null) }
    var loading by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(item.key) {
        coroutineScope {
            val r = async { runCatching { trakt.myRating(item) }.getOrNull() }
            val p = async { runCatching { trakt.lastPlay(item) }.getOrNull() }
            rating = r.await()
            play = p.await()
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(art?.hebrew ?: item.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (art?.hebrew != null) Text(item.title, color = Color.Gray)
                Text(kindYear(item) + (item.genres.take(4).takeIf { it.isNotEmpty() }?.joinToString(", ", " · ") { genreName(it) } ?: ""))
                val about = art?.overview ?: item.overview
                if (about.isNotBlank()) Text(about.take(500), fontSize = 14.sp, color = Color.DarkGray)
                HorizontalDivider()
                WhereToWatch(tmdb, item, art?.hebrew)
                HorizontalDivider()
                if (loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Text(rating?.let { "הציון שלך: ★ $it/10 (${ratingWords[it]})" } ?: "עוד לא נתת ציון.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onRate) { Text(if (rating == null) "תן ציון" else "שנה ציון") }
                        if (onEpisodes != null) OutlinedButton(onClick = onEpisodes) { Text("עונות ופרקים") }
                    }
                    val p = play
                    if (p != null) {
                        val whenText = p.watchedAt?.atZone(zone)?.format(dateFmt) ?: ""
                        val what = p.episode?.let { episodeLine(it) } ?: "הסרט"
                        Text("צפייה אחרונה שסומנה: $what" + if (whenText.isNotEmpty()) ", $whenText" else "", fontSize = 14.sp)
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                if (!confirm) { confirm = true; return@OutlinedButton }
                                busy = true
                                scope.launch {
                                    try {
                                        trakt.removePlay(p)
                                        toast("הצפייה בוטלה ב-Trakt: $what")
                                        onChanged()
                                        onClose()
                                    } catch (e: Exception) {
                                        if (isCancel(e)) throw e
                                        toast(errorText(e))
                                        busy = false
                                    }
                                }
                            },
                        ) {
                            Text(
                                when {
                                    busy -> "מבטל..."
                                    confirm -> "לחץ שוב לאישור הביטול"
                                    p.episode != null -> "בטל את הסימון של ${p.episode.code}"
                                    else -> "בטל את סימון הצפייה"
                                },
                                color = Red,
                            )
                        }
                    } else {
                        Text("אין צפיות מסומנות.", fontSize = 14.sp, color = Color.Gray)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("סגור") } },
        dismissButton = { TextButton(onClick = { openUrl(ctx, item.traktUrl) }) { Text("פתח ב-Trakt") } },
    )
}

/** Netflix, yes, Kan 11, Keshet 12 and the other services in Israel that have the title. */
@Composable
private fun WhereToWatch(tmdb: Tmdb, item: Title, hebrew: String?) {
    val ctx = LocalContext.current
    val store = remember { PlacesStore(ctx.applicationContext) }
    var manual by remember(item.key) { mutableStateOf(store.get(item)) }
    var editing by remember { mutableStateOf(false) }
    var where by remember { mutableStateOf<Tmdb.Where?>(null) }
    var loading by remember { mutableStateOf(tmdb.enabled) }
    LaunchedEffect(item.key) {
        if (tmdb.enabled) where = runCatching { tmdb.whereToWatch(item) }.getOrNull()
        loading = false
    }

    // What JustWatch says, split into the three services and the rest
    val w = where
    val auto: Places? = w?.let {
        fun has(vararg words: String) = it.all.filter { n -> words.any { k -> n.lowercase().contains(k) } }
        val netflix = has("netflix")
        val yesAll = has("yes", "sting")
        val keshet = has("keshet", "קשת", "mako")
        val kan = has("kan", "כאן")
        val known = (netflix + yesAll + kan + keshet).toSet()
        Places(netflix.isNotEmpty(), yesAll.isNotEmpty(), false, it.all.filter { n -> n !in known }.joinToString(", "), kan.isNotEmpty(), keshet.isNotEmpty())
    }
    val shown = manual ?: auto

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("איפה אפשר לראות", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        TextButton(onClick = { editing = true }) { Text("עדכן ידנית") }
    }
    when {
        manual == null && loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        shown == null -> Text(
            if (tmdb.enabled) "המידע לא זמין כרגע." else "אין מידע אוטומטי. אפשר לעדכן ידנית או לחפש:",
            fontSize = 14.sp, color = Color.Gray,
        )
        else -> {
            listOf("Netflix" to shown.netflix, "yes" to shown.yes, "כאן 11" to shown.kan, "קשת 12" to shown.keshet).forEach { (label, yes) ->
                Text("$label: " + if (yes) "✓ כן" else "לא", fontSize = 15.sp, color = if (yes) Color(0xFF2E7D32) else Color.Gray)
            }
            Text(
                "אחר: " + shown.other.ifBlank { "לא נמצא" },
                fontSize = 15.sp, color = if (shown.other.isBlank()) Color.Gray else Color.Black,
            )
            if (manual != null) {
                Text("עודכן ידנית בטלפון הזה.", fontSize = 12.sp, color = Color.Gray)
            } else {
                if (w != null && w.all.isNotEmpty() && w.stream.isEmpty()) Text("להשכרה או לקנייה בלבד.", fontSize = 13.sp, color = Color.Gray)
                Text("המידע מ-JustWatch, ולא תמיד מעודכן. yes וכאן חסרים בו לעתים קרובות: אפשר לבדוק באתרים שלהם ולעדכן ידנית.", fontSize = 12.sp, color = Color.Gray)
            }
        }
    }
    val q = Net.enc(item.title)
    val name = hebrew ?: item.title
    // The official sites (searched through Google: neither site has a search link the app can rely on)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { openUrl(ctx, "https://www.google.com/search?q=" + Net.enc("\"$name\" site:yes.co.il")) },
            contentPadding = PaddingValues(horizontal = 10.dp)) { Text("בדוק ב-yes", fontSize = 13.sp) }
        OutlinedButton(onClick = { openUrl(ctx, "https://www.google.com/search?q=" + Net.enc("\"$name\" site:kan.org.il")) },
            contentPadding = PaddingValues(horizontal = 10.dp)) { Text("בדוק בכאן 11", fontSize = 13.sp) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { openUrl(ctx, "https://www.justwatch.com/il/search?q=$q") }, contentPadding = PaddingValues(horizontal = 10.dp)) {
            Text("JustWatch", fontSize = 13.sp)
        }
        OutlinedButton(onClick = {
            openUrl(ctx, "https://www.google.com/search?q=" + Net.enc((hebrew ?: item.title) + " לצפייה ישירה נטפליקס yes"))
        }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("חיפוש בגוגל", fontSize = 13.sp) }
    }

    if (editing) {
        val start = shown ?: Places(false, false, false, "")
        var netflix by remember { mutableStateOf(start.netflix) }
        var yesPlus by remember { mutableStateOf(start.yes) }
        var keshet by remember { mutableStateOf(start.keshet) }
        var other by remember { mutableStateOf(start.other) }
        var kan by remember { mutableStateOf(start.kan) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("איפה משודר: ${hebrew ?: item.title}") },
            text = {
                Column {
                    listOf(
                        Triple("Netflix", netflix) { v: Boolean -> netflix = v },
                        Triple("yes", yesPlus) { v: Boolean -> yesPlus = v },
                        Triple("כאן 11 / כאן BOX", kan) { v: Boolean -> kan = v },
                        Triple("קשת 12 (mako)", keshet) { v: Boolean -> keshet = v },
                    ).forEach { (label, checked, set) ->
                        Row(Modifier.fillMaxWidth().clickable { set(!checked) }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = checked, onCheckedChange = set)
                            Text(label, fontSize = 16.sp)
                        }
                    }
                    OutlinedTextField(
                        value = other, onValueChange = { other = it },
                        label = { Text("אחר (למשל HOT, סלקום, Disney+)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val p = Places(netflix, yesPlus, false, other.trim(), kan, keshet)
                    store.set(item, p)
                    manual = p
                    editing = false
                }) { Text("שמור") }
            },
            dismissButton = {
                Row {
                    if (manual != null) TextButton(onClick = { store.clear(item); manual = null; editing = false }) {
                        Text("חזור למידע האוטומטי", color = Red)
                    }
                    TextButton(onClick = { editing = false }) { Text("ביטול") }
                }
            },
        )
    }
}

@Composable
private fun RateDialog(trakt: Trakt, tmdb: Tmdb, item: Title, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<Int?>(null) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val name = tmdb.cached(item)?.hebrew ?: item.title

    LaunchedEffect(item.key) {
        current = runCatching { trakt.myRating(item) }.getOrNull()
        if (chosen == null) chosen = current
    }

    fun save(action: suspend () -> Unit, msg: String) {
        busy = true
        error = null
        scope.launch {
            try {
                action()
                onSaved(msg)
            } catch (e: Exception) {
                if (isCancel(e)) throw e
                error = errorText(e)
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("ציון ל$name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (item.isMovie) "כמה אהבת את הסרט?" else "כמה אהבת את הסדרה?")
                listOf(1..5, 6..10).forEach { range ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        range.forEach { n ->
                            FilterChip(
                                selected = chosen == n,
                                onClick = { chosen = n },
                                label = { Text("$n", fontWeight = FontWeight.Bold) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                Text(chosen?.let { "★ $it/10: ${ratingWords[it]}" } ?: " ", color = Red, fontWeight = FontWeight.Medium)
                error?.let { Text(it, color = Red, fontSize = 14.sp) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && chosen != null && chosen != current, onClick = {
                val n = chosen ?: return@Button
                save({ trakt.rate(item, n) }, "הציון $n/10 נשמר ב-Trakt")
            }) { Text(if (busy) "שומר..." else "שמור") }
        },
        dismissButton = {
            Row {
                if (current != null) TextButton(enabled = !busy, onClick = { save({ trakt.unrate(item) }, "הציון הוסר ב-Trakt") }) {
                    Text("הסר ציון", color = Red)
                }
                TextButton(onClick = onClose) { Text("לא עכשיו") }
            }
        },
    )
}

// ==================================================================== Settings

@Composable
private fun SettingsDialog(trakt: Trakt, tmdb: Tmdb, onClose: () -> Unit, onLogout: () -> Unit) {
    val ctx = LocalContext.current
    var notify by remember { mutableStateOf(EpisodeWorker.isEnabled(ctx)) }
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("הגדרות") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("מחובר ל-Trakt" + (trakt.userName.takeIf { it.isNotBlank() }?.let { " בתור $it" } ?: ""))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("התראה על פרק חדש", Modifier.weight(1f))
                    Switch(checked = notify, onCheckedChange = { notify = it; EpisodeWorker.setEnabled(ctx, it) })
                }
                Text(
                    if (tmdb.enabled) "שמות בעברית ותמונות: פעיל (TMDB)"
                    else "שמות בעברית ותמונות: כבוי. צריך להוסיף את הסוד TMDB_API_KEY ב-GitHub.",
                    fontSize = 14.sp,
                )
                HorizontalDivider()
                FileImportSettings()
                HorizontalDivider()
                TvMazeSettings()
                HorizontalDivider()
                Text("גרסה ${BuildConfig.VERSION_NAME}", color = Color.Gray, fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("סגור") } },
        dismissButton = {
            TextButton(onClick = { if (confirm) onLogout() else confirm = true }) {
                Text(if (confirm) "לחץ שוב להתנתקות" else "התנתק", color = Red)
            }
        },
    )
}

/** A TVmaze Premium account: import it to Trakt once, and optionally keep copying Trakt to it. */
@Composable
private fun TvMazeSettings() {
    val ctx = LocalContext.current
    val tv = remember { TvMaze(ctx) }
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(tv.connected) }
    var user by remember { mutableStateOf(tv.user) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var syncOn by remember { mutableStateOf(tv.syncOn) }
    var importStatus by remember { mutableStateOf(tv.importStatus) }
    var syncStatus by remember { mutableStateOf(tv.status) }
    var confirmImport by remember { mutableStateOf(false) }
    // The import and the sync run in the background: show their progress while the settings are open
    LaunchedEffect(Unit) {
        while (true) {
            importStatus = tv.importStatus
            syncStatus = tv.status
            kotlinx.coroutines.delay(1500)
        }
    }
    Text("TVmaze", fontWeight = FontWeight.Bold)
    if (connected) {
        Text("מחובר בתור ${tv.user}.", fontSize = 13.sp)
        Text("ייבוא חד-פעמי: הפרקים שסימנת כנצפים ב-TVmaze יסומנו ב-Trakt (רק מה שעוד לא מסומן שם), " +
            "וסדרות שבמעקב בלי פרקים שנצפו יתווספו לרשימת הצפייה.", fontSize = 13.sp, color = Color.DarkGray)
        Button(onClick = {
            if (confirmImport) { confirmImport = false; TvMazeImportWorker.start(ctx); importStatus = tv.importStatus } else confirmImport = true
        }) { Text(if (confirmImport) "לחץ שוב לאישור הייבוא" else "ייבא מ-TVmaze ל-Trakt") }
        if (importStatus.isNotBlank()) Text(importStatus, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("העתק אוטומטית כל סימון מ-Trakt ל-TVmaze", Modifier.weight(1f), fontSize = 14.sp)
            Switch(checked = syncOn, onCheckedChange = {
                syncOn = it; tv.syncOn = it
                if (it) TvMazeSyncWorker.soon(ctx, 0)
            })
        }
        if (syncOn) {
            Text("גם ביטול סימון ב-Trakt יבוטל ב-TVmaze. כדאי להפעיל רק אחרי שהייבוא הסתיים.", fontSize = 12.sp, color = Color.Gray)
            if (syncStatus.isNotBlank()) Text("סנכרון אחרון: $syncStatus", fontSize = 13.sp, color = Color.DarkGray)
        }
        TextButton(onClick = { tv.disconnect(); connected = false; syncOn = false; msg = "" }) { Text("נתק את TVmaze", color = Red) }
    } else {
        Text("דורש מנוי TVmaze Premium (יש ניסיון חינם). את המפתח מוצאים באתר TVmaze, בלוח הבקרה של החשבון (Dashboard), בחלק API.",
            fontSize = 13.sp, color = Color.DarkGray)
        OutlinedTextField(user, { user = it }, label = { Text("שם משתמש ב-TVmaze") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it.trim() }, label = { Text("מפתח API") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
        Button(enabled = !busy && user.isNotBlank() && key.isNotBlank(), onClick = {
            busy = true; msg = ""
            tv.user = user; tv.apiKey = key
            scope.launch {
                try {
                    tv.test()
                    connected = true; key = ""
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    tv.disconnect()
                    msg = (e as? TvMazeException)?.message ?: "אין חיבור ל-TVmaze."
                } finally {
                    busy = false
                }
            }
        }) { Text(if (busy) "בודק..." else "התחבר") }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = Red)
    }
}

// ==================================================================== Update banner

@Composable
private fun UpdateBanner() {
    val ctx = LocalContext.current
    var info by remember { mutableStateOf<Updater.Info?>(null) }

    // Check again every time the app comes back to the screen, not only on a cold start
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    var resumes by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumes++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumes) {
        info = withContext(Dispatchers.IO) { Updater.check() }
    }

    val u = info ?: return
    Card(Modifier.fillMaxWidth().padding(6.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3C4))) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("יש גרסה חדשה: ${u.versionName}", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Button(onClick = { Updater.open(ctx, u) }) { Text("עדכן") }
        }
    }
}
