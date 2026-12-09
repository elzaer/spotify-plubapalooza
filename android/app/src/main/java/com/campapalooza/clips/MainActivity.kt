package com.campapalooza.clips

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.compose.material3.TabRow
import androidx.compose.material3.Tab

private val Fire = Color(0xFFFF8A3D)
private val Ember = Color(0xFFFFB15C)
private val Night = Color(0xFF14110F)
private val CardBg = Color(0xFF1F1A17)
private val Muted = Color(0xFFA89B8D)

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)
    private var tab by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Spotify.init(this)
        handleSpotifyRedirect(intent)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Fire, secondary = Ember, background = Night, surface = CardBg,
                    onPrimary = Color(0xFF1A0F05), onBackground = Color(0xFFF3ECE4), onSurface = Color(0xFFF3ECE4),
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Night) {
                    App(resumeTick, tab) { tab = it }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSpotifyRedirect(intent)
    }

    /** Spotify sign-in comes back as campapalooza://callback?code=… */
    private fun handleSpotifyRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "campapalooza" && data.host == "callback") {
            tab = 1
            MixState.handleRedirect(data)
            intent.data = null
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++ // re-check permissions after coming back from Settings
    }
}

// ---------- Permission helpers ----------

private fun hasNotificationAccess(ctx: Context) =
    NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

private fun canPostNotifications(ctx: Context) =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun batteryUnrestricted(ctx: Context) =
    ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

private fun spotifyInstalled(ctx: Context) = runCatching {
    ctx.packageManager.getPackageInfo(PartyService.SPOTIFY, 0); true
}.getOrDefault(false)

private fun fmtMinute(m: Int): String = "%02d:%02d".format((m / 60) % 24, m % 60)

// ---------- Screen ----------

@Composable
private fun App(resumeTick: Int, tab: Int, onTab: (Int) -> Unit) {
    val ctx = LocalContext.current
    val lib by Store.library.collectAsState()
    val status by Party.status.collectAsState()

    // Read resumeTick so permission rows recompose after returning from Settings.
    val access = remember(resumeTick) { hasNotificationAccess(ctx) }
    val battery = remember(resumeTick) { batteryUnrestricted(ctx) }
    val spotify = remember(resumeTick) { spotifyInstalled(ctx) }
    var notifTick by remember { mutableIntStateOf(0) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifTick++ }
    val notifOk = remember(resumeTick, notifTick) { canPostNotifications(ctx) }

    val picksPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { Store.importPicks(ctx, uri) }
                .onSuccess { Party.log("Loaded picks for $it songs") }
                .onFailure { Party.log("Couldn't read picks file: ${it.message}") }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val n = Store.importClips(ctx, uris)
            Party.log("Added $n clip(s)")
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("🏕️ Campapalooza Clips", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        TabRow(selectedTabIndex = tab, containerColor = Night, contentColor = Fire) {
            Tab(selected = tab == 0, onClick = { onTab(0) }, text = { Text("🔥 Party") })
            Tab(selected = tab == 1, onClick = { onTab(1) }, text = { Text("🎛️ Mix") })
        }
        if (tab == 1) {
            MixScreen { title, content -> Section(title, content) }
            Spacer(Modifier.height(24.dp))
            return@Column
        }
        Text("Plays your clips between Spotify songs. Works offline.", color = Muted)

        // Setup
        val allGood = access && notifOk && battery && spotify
        Section(if (allGood) "Setup ✅" else "Setup") {
            CheckRow("Spotify installed", spotify, null) {}
            CheckRow("Notification access (to see what Spotify is playing)", access, "Open") {
                ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            CheckRow("Show the party notification", notifOk, "Allow") {
                if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            CheckRow("Battery: Unrestricted (so Samsung doesn't kill it)", battery, "Fix") {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                )
            }
        }

        // Party
        Section("Party mode") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!status.running) {
                    Button(onClick = { PartyService.start(ctx) }, enabled = access) { Text("▶  Start the party") }
                } else {
                    OutlinedButton(onClick = { PartyService.stop(ctx) }) { Text("■  Stop") }
                }
                Button(
                    onClick = { PartyService.playNow(ctx) },
                    enabled = lib.clips.any { it.enabled },
                    colors = ButtonDefaults.buttonColors(containerColor = Ember),
                ) { Text("🎲 Clip now") }
            }
            if (!access) Text("Turn on Notification access first.", color = Muted, fontSize = 13.sp)
            if (status.running) {
                Spacer(Modifier.height(8.dp))
                val line = when {
                    status.playingClip != null -> "🔊 Playing: ${status.playingClip}"
                    !status.spotifyConnected -> "Waiting for Spotify… open it and press play."
                    !status.inWindow -> "Outside clip hours (${fmtMinute(lib.rules.startMinute)}–${fmtMinute(lib.rules.endMinute)}). Music only."
                    else -> "Next clip in ${status.songsUntilClip} song(s)"
                }
                Text(line, color = Ember, fontWeight = FontWeight.SemiBold)
                status.nowPlaying?.let { Text("Now playing: $it", color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }

        // Who picked it?
        Section("Who picked it?") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("After every song, say who added it (all day)", Modifier.weight(1f), fontSize = 14.sp)
                Switch(checked = lib.rules.revealEnabled, onCheckedChange = { on ->
                    Store.update { it.copy(rules = it.rules.copy(revealEnabled = on)) }
                })
            }
            val names = Reveal.namesAvailable(lib.clips)
            val intros = Reveal.introCount(lib.clips)
            val mates = lib.picks.flatMap { it.pickedBy }.distinct()
            val missing = mates.filter { m -> names.none { it.equals(m, true) || it.equals(m.substringBefore(' '), true) } }
            Text(
                if (lib.picks.isEmpty()) "No picks file yet. In the mixer, use Download picks file, then load it here."
                else "Picks: ${lib.picks.size} songs" + (if (lib.picksPlaylist.isNotBlank()) " from ${lib.picksPlaylist}" else ""),
                color = Muted, fontSize = 13.sp,
            )
            Text(
                if (intros == 0 && names.isEmpty()) "No reveal audio yet. Add the \"Reveal - …\" files with Add audio files below."
                else "Reveal audio: $intros lead-in(s), names: ${names.joinToString(", ").ifEmpty { "none" }}",
                color = Muted, fontSize = 13.sp,
            )
            if (missing.isNotEmpty()) {
                Text("⚠️ No name recorded for: ${missing.joinToString(", ")}. Their songs won't be revealed.", color = Ember, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { picksPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }) {
                    Text(if (lib.picks.isEmpty()) "Load picks file" else "Replace picks file")
                }
                OutlinedButton(onClick = { PartyService.testReveal(ctx) }, enabled = lib.picks.isNotEmpty() && names.isNotEmpty()) {
                    Text("▶ Test")
                }
            }
        }

        // Rules
        Section("Rules") {
            val r = lib.rules
            fun set(t: (Rules) -> Rules) = Store.update { it.copy(rules = t(it.rules)) }
            Stepper("Clips from", fmtMinute(r.startMinute)) { d -> set { it.copy(startMinute = (it.startMinute + d * 30).mod(1440)) } }
            Stepper("Clips until", fmtMinute(r.endMinute)) { d -> set { it.copy(endMinute = (it.endMinute + d * 30).mod(1440)) } }
            Text(
                if (r.startMinute == r.endMinute) "Same start and end = clips any time." else "Wraps past midnight if 'until' is earlier.",
                color = Muted, fontSize = 12.sp,
            )
            Stepper("Min songs between clips", "${r.minSongs}") { d ->
                set { val v = (it.minSongs + d).coerceIn(1, 50); it.copy(minSongs = v, maxSongs = maxOf(v, it.maxSongs)) }
            }
            Stepper("Max songs between clips", "${r.maxSongs}") { d ->
                set { val v = (it.maxSongs + d).coerceIn(1, 50); it.copy(maxSongs = v, minSongs = minOf(v, it.minSongs)) }
            }
            Stepper("Clip volume boost", "+${r.boostDb} dB") { d -> set { it.copy(boostDb = (it.boostDb + d * 2).coerceIn(0, 20)) } }
        }

        // Categories
        Section("Categories") {
            Text("Each category can have a cooldown, e.g. Beer Run at most once every 60 min.", color = Muted, fontSize = 12.sp)
            lib.categories.filter { it.name != REVEAL_CATEGORY }.forEach { cat ->
                val count = lib.clips.count { it.category == cat.name && it.enabled }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(cat.name, fontWeight = FontWeight.SemiBold)
                        Text("$count clip(s) · cooldown ${cat.cooldownMin} min", color = Muted, fontSize = 12.sp)
                    }
                    SmallBtn("−") { updateCategory(cat.name) { it.copy(cooldownMin = (it.cooldownMin - 15).coerceAtLeast(0)) } }
                    SmallBtn("+") { updateCategory(cat.name) { it.copy(cooldownMin = (it.cooldownMin + 15).coerceAtMost(600)) } }
                    SmallBtn("▶", enabled = count > 0) { PartyService.playNow(ctx, category = cat.name) }
                    if (lib.clips.none { it.category == cat.name }) {
                        SmallBtn("✕") { Store.update { l -> l.copy(categories = l.categories.filterNot { it.name == cat.name }) } }
                    }
                }
            }
            var newCat by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newCat, { newCat = it }, Modifier.weight(1f), singleLine = true, label = { Text("New category") })
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    val n = newCat.trim()
                    if (n.isNotEmpty() && lib.categories.none { it.name.equals(n, true) }) {
                        Store.update { it.copy(categories = it.categories + Category(n)) }
                    }
                    newCat = ""
                }) { Text("Add") }
            }
        }

        // Clips
        Section("Clips (${lib.clips.size})") {
            Button(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("＋ Add audio files") }
            Text("Tip: put the category in the file name (e.g. \"beer run 1.m4a\") and it's sorted automatically.", color = Muted, fontSize = 12.sp)
            lib.clips.forEach { clip ->
                HorizontalDivider(color = Color(0xFF3A312B))
                ClipRow(clip, lib.categories.map { it.name }, ctx)
            }
        }

        // Log
        if (status.log.isNotEmpty()) {
            Section("What's happened") {
                status.log.take(15).forEach { Text(it, color = Muted, fontSize = 12.sp) }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun updateCategory(name: String, t: (Category) -> Category) =
    Store.update { l -> l.copy(categories = l.categories.map { if (it.name == name) t(it) else it }) }

@Composable
private fun ClipRow(clip: Clip, categories: List<String>, ctx: Context) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(clip.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box {
                TextButton(onClick = { menu = true }, contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Text("${clip.category} ▾", color = Ember, fontSize = 13.sp)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    categories.forEach { c ->
                        DropdownMenuItem(text = { Text(c) }, onClick = {
                            menu = false
                            Store.update { l -> l.copy(clips = l.clips.map { if (it.id == clip.id) it.copy(category = c) else it }) }
                        })
                    }
                }
            }
        }
        Switch(checked = clip.enabled, onCheckedChange = { on ->
            Store.update { l -> l.copy(clips = l.clips.map { if (it.id == clip.id) it.copy(enabled = on) else it }) }
        })
        SmallBtn("▶") { PartyService.playNow(ctx, clipId = clip.id) }
        SmallBtn("🗑") { Store.deleteClip(clip) }
    }
}

// ---------- Small building blocks ----------

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = Ember, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            content()
        }
    }
}

@Composable
private fun CheckRow(label: String, ok: Boolean, action: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✅" else "⚠️", modifier = Modifier.width(32.dp))
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        if (!ok && action != null) TextButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun Stepper(label: String, value: String, onStep: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        SmallBtn("−") { onStep(-1) }
        Text(value, Modifier.width(72.dp), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        SmallBtn("+") { onStep(1) }
    }
}

@Composable
private fun SmallBtn(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.width(44.dp), contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Text(label, fontSize = 16.sp)
    }
}
