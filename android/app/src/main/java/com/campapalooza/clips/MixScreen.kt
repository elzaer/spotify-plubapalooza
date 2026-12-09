package com.campapalooza.clips

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MixMuted = Color(0xFFA89B8D)
private val MixEmber = Color(0xFFFFB15C)
private val MixError = Color(0xFFFF6B6B)

private fun fmtDuration(ms: Long): String {
    val h = ms / 3_600_000
    val m = Math.round((ms % 3_600_000) / 60_000.0)
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

/** The Mix tab: the web mixer, on the phone. Needs internet; everything at camp stays offline. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MixScreen(section: @Composable (String, @Composable () -> Unit) -> Unit) {
    val ctx = LocalContext.current
    val ui by MixState.ui.collectAsState()
    val lib by Store.library.collectAsState()
    LaunchedEffect(Unit) { MixState.start() }

    Text("Merge the mates' playlists, remove duplicates, shuffle properly, and play each song once. Needs internet.", color = MixMuted)

    ui.busy?.let {
        Column(Modifier.fillMaxWidth()) {
            Text(it, color = MixEmber, fontSize = 14.sp)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
    ui.error?.let {
        Row(verticalAlignment = Alignment.Top) {
            Text("⚠️ $it", color = MixError, fontSize = 14.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { MixState.clearError() }) { Text("OK") }
        }
    }

    // ---- 1. Spotify ----
    section(if (ui.signedInAs != null) "Spotify ✅" else "1 · Spotify") {
        if (ui.signedInAs != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Signed in as ${ui.signedInAs}", Modifier.weight(1f))
                TextButton(onClick = { MixState.signOut() }) { Text("Sign out") }
            }
        } else {
            var cid by remember { mutableStateOf(Spotify.clientId) }
            OutlinedTextField(
                cid, { cid = it; Spotify.clientId = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Spotify Client ID") },
            )
            Text(
                "From developer.spotify.com/dashboard → your app. In its Settings, add this Redirect URI: ${Spotify.REDIRECT_URI}",
                color = MixMuted, fontSize = 12.sp,
            )
            Button(onClick = { MixState.signIn(ctx) }, enabled = cid.isNotBlank() && ui.busy == null) { Text("Sign in with Spotify") }
        }
    }
    if (ui.signedInAs == null) return

    // ---- 2. Playlists ----
    val revealNames = Reveal.namesAvailable(lib.clips)
    section("2 · Pick the playlists (${ui.selected.size} ticked)") {
        Text(
            "Tick each mate's playlist and set whose picks they are." +
                if (revealNames.isNotEmpty()) " Use the same names as the reveal: ${revealNames.joinToString(", ")}." else "",
            color = MixMuted, fontSize = 12.sp,
        )
        var filter by remember { mutableStateOf("") }
        var link by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(link, { link = it }, Modifier.weight(1f), singleLine = true, label = { Text("Paste a playlist link") })
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { MixState.addByLink(link); link = "" }, enabled = link.isNotBlank()) { Text("Add") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(filter, { filter = it }, Modifier.weight(1f), singleLine = true, label = { Text("Filter") })
            TextButton(onClick = { MixState.refreshPlaylists() }) { Text("↻") }
        }
        val shown = ui.playlists.filter {
            it.id in ui.selected || filter.isBlank() || it.name.contains(filter, true) || it.owner.contains(filter, true)
        }.sortedByDescending { it.id in ui.selected }
        shown.forEach { p ->
            val ticked = p.id in ui.selected
            HorizontalDivider(color = Color(0xFF3A312B))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = ticked, onCheckedChange = { MixState.toggle(p.id) })
                Column(Modifier.weight(1f)) {
                    Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "by ${p.owner}" + (if (p.collaborative) " · collaborative" else "") + (p.count?.let { " · $it songs" } ?: ""),
                        color = MixMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (ticked) {
                val mate = ui.selected[p.id].orEmpty()
                OutlinedTextField(
                    mate, { MixState.setMate(p.id, it) }, Modifier.fillMaxWidth().padding(start = 48.dp), singleLine = true,
                    label = { Text("Mate's name") },
                    isError = mate.isBlank(),
                )
                if (revealNames.isNotEmpty()) {
                    FlowRow(Modifier.padding(start = 48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        revealNames.forEach { n -> AssistChip(onClick = { MixState.setMate(p.id, n) }, label = { Text(n) }) }
                    }
                }
            }
        }
    }

    // ---- 3. Mix ----
    val namesOk = ui.selected.isNotEmpty() && ui.selected.values.none { it.isBlank() }
    section("3 · Mix") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("No repeat artist within", Modifier.weight(1f), fontSize = 14.sp)
            TextButton(onClick = { MixState.setArtistGap(ui.artistGap - 1) }) { Text("−") }
            Text("${ui.artistGap} songs", fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { MixState.setArtistGap(ui.artistGap + 1) }) { Text("+") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Spread each mate's picks evenly", Modifier.weight(1f), fontSize = 14.sp)
            Switch(checked = ui.spreadMates, onCheckedChange = { MixState.setSpread(it) })
        }
        Button(onClick = { MixState.mix() }, enabled = namesOk && ui.busy == null) { Text("Load & mix") }
        if (!namesOk) Text("Tick at least one playlist and give each a mate's name.", color = MixMuted, fontSize = 12.sp)
    }

    val merged = ui.merged ?: return
    val order = ui.order
    if (order.isEmpty()) return

    // ---- 4. Result ----
    section("4 · Check it & send to Spotify") {
        val a = Mixer.analyse(order, ui.artistGap)
        val favs = merged.tracks.count { it.pickedBy.size > 1 }
        Text(
            "${merged.inputCount} songs in · ${merged.duplicatesRemoved} duplicates removed · ${order.size} in the mix · ${fmtDuration(a.durationMs)}",
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "★ $favs crowd favourites · ${a.artistClashes} artist repeats within ${ui.artistGap} songs" +
                if (ui.skipped > 0) " · ${ui.skipped} local files/podcasts skipped" else "",
            color = MixMuted, fontSize = 13.sp,
        )
        val perMate = merged.tracks.flatMap { it.pickedBy }.groupingBy { it }.eachCount()
        Text("Picks: " + perMate.entries.joinToString(" · ") { "${it.key} ${it.value}" }, color = MixMuted, fontSize = 13.sp)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { MixState.reroll() }, enabled = ui.busy == null) { Text("🎲 Re-roll") }
            OutlinedButton(onClick = { MixState.usePicks(); Party.log("Loaded picks for ${order.size} songs") }, enabled = ui.busy == null) {
                Text("Use for reveal only")
            }
        }
        OutlinedTextField(ui.playlistName, { MixState.setPlaylistName(it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Playlist name") })
        Button(onClick = { MixState.create() }, enabled = ui.busy == null) { Text("Create playlist in Spotify") }

        ui.created?.let {
            Spacer(Modifier.height(4.dp))
            Text(
                "✅ Created, and its picks are loaded for the reveal. Open it in Spotify, download it, and play with shuffle OFF.",
                color = Color(0xFF1ED760), fontSize = 14.sp,
            )
            Button(onClick = { MixState.openInSpotify(ctx) }) { Text("Open in Spotify") }
        }

        Spacer(Modifier.height(6.dp))
        Text("Order", fontWeight = FontWeight.SemiBold)
        val shownCount = 40
        order.take(shownCount).forEachIndexed { i, t ->
            val fav = t.pickedBy.size > 1
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${i + 1}", Modifier.width(32.dp), color = MixMuted, fontSize = 12.sp)
                Column(Modifier.weight(1f)) {
                    Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    Text(
                        t.artists.joinToString(", ") { it.name } + " · " + (if (fav) "★ " else "") + t.pickedBy.joinToString(", "),
                        color = if (fav) MixEmber else MixMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (order.size > shownCount) Text("…and ${order.size - shownCount} more", color = MixMuted, fontSize = 12.sp)
    }
}
