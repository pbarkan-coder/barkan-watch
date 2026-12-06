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
                        "צריך להוסיף ב-GitHub את הסודות TRAKT_CLIENT_ID ו-TRAKT_CLIENT_SECRET ולבנות גרסה חדשה.",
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

@Composable
private fun LoginScreen(trakt: Trakt, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf<DeviceCode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        if (attempt == 0) return@LaunchedEffect
        error = null
        try {
            val c = trakt.deviceCode()
            code = c
            val until = System.currentTimeMillis() + c.expiresIn * 1000L
            var wait = c.interval.coerceAtLeast(1) * 1000L
            while (System.currentTimeMillis() < until) {
                delay(wait)
                if (trakt.pollToken(c)) { onDone(); return@LaunchedEffect }
                wait = c.interval.coerceAtLeast(1) * 1000L
            }
            code = null
            error = "תוקף הקוד פג. לחץ שוב \"התחבר\"."
        } catch (e: Exception) {
            code = null
            error = errorText(e)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Barkan Watch", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Red)
        Text("הסדרות והסרטים שלך ב-Trakt", fontSize = 17.sp)
        val c = code
        if (c == null) {
            Button(onClick = { attempt++ }) { Text("התחבר ל-Trakt") }
        } else {
            Text("1. לחץ \"פתח את Trakt\" והתחבר לחשבון.", fontSize = 16.sp)
            Text("2. הקלד שם את הקוד:", fontSize = 16.sp)
            Text(c.userCode, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newPlainText("Trakt", c.userCode))
                }) { Text("העתק קוד") }
                Button(onClick = { openUrl(ctx, c.url) }) { Text("פתח את Trakt") }
            }
            Text("3. אשר את הגישה וחזור לכאן. האפליקציה תמשיך לבד.", fontSize = 16.sp)
            CircularProgressIndicator()
        }
        error?.let { Text(it, color = Red) }
    }
}

// ==================================================================== Main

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
    var settings by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast: (String) -> Unit = { msg -> scope.launch { snack.showSnackbar(msg) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tab.label) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Red, titleContentColor = Color.White, actionIconContentColor = Color.White),
                actions = {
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
                        onClick = { tab = t },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label, fontSize = 12.sp) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            UpdateBanner()
            when (tab) {
                Tab.UpNext -> UpNextScreen(trakt, tmdb, refresh, toast)
                Tab.Calendar -> CalendarScreen(trakt, tmdb, refresh, toast)
                Tab.History -> HistoryScreen(trakt, tmdb, refresh)
                Tab.Watchlist -> WatchlistScreen(trakt, tmdb, refresh, toast)
            }
        }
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
    val ctx = LocalContext.current
    var art by remember(item.key) { mutableStateOf(tmdb.cached(item)) }
    LaunchedEffect(item.key) { if (art == null) art = runCatching { tmdb.art(item) }.getOrNull() }
    val hebrew = art?.hebrew
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clickable { openUrl(ctx, item.traktUrl) },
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
    val (loaded, error, loading) = rememberLoad(refresh) { trakt.upNext() }
    var list by remember(loaded) { mutableStateOf(loaded) }
    var busy by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column {
        LoadState(loading && list == null, error, list?.isEmpty() == true, "אין סדרות שאתה באמצע שלהן.")
        val shows = list ?: return@Column
        LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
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
                                        toast("סומן ב-Trakt: ${u.next.code}")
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
        }
    }
}

// ==================================================================== Calendar

@Composable
private fun CalendarScreen(trakt: Trakt, tmdb: Tmdb, refresh: Int, toast: (String) -> Unit) {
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
                                                toast("סומן ב-Trakt: ${e.episode.code}")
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

    fun act(item: Title, what: suspend () -> Unit, done: String, after: () -> Unit) {
        busy = item.key
        scope.launch {
            try {
                what()
                after()
                toast(done)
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
                                        act(t, { trakt.markMovie(t) }, "סומן כנצפה ב-Trakt") {
                                            list = list?.filter { it.item.key != t.key }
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
                                    act(t, { trakt.markMovie(t); runCatching { trakt.removeFromWatchlist(t) } }, "סומן כנצפה והוסר מהרשימה") {
                                        list = list?.filter { it.item.key != t.key }
                                    }
                                }) { Text(if (busy == t.key) "..." else "ראיתי") }
                            }
                            IconButton(enabled = busy == null, onClick = {
                                act(t, { trakt.removeFromWatchlist(t) }, "הוסר מהרשימה") {
                                    list = list?.filter { it.item.key != t.key }
                                }
                            }) { Icon(Icons.Default.Delete, "הסר מהרשימה", tint = Color.Gray) }
                        }
                    },
                )
            }
        }
    }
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
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
