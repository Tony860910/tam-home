package fr.tony.tammaison.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.tony.tammaison.routing.BoardLine
import fr.tony.tammaison.routing.StopBoard
import fr.tony.tammaison.settings.Place
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------------------
// Écran Arrêt : prochains passages par ligne et direction, mis à jour toutes les 30 s.
// ------------------------------------------------------------------------------------------------

@Composable
fun StopScreen(vm: MainViewModel, onBack: () -> Unit, onTripStarted: () -> Unit) {
    val name by vm.currentStop.collectAsState()
    val board by vm.stopBoard.collectAsState()
    val settings by vm.settings.collectAsState()
    val stopName = name ?: return
    val favorite = settings?.favoriteStops.orEmpty().contains(stopName)
    MessageDialog(vm)

    LaunchedEffect(stopName) {
        while (true) {
            vm.loadBoard(stopName)
            delay(30_000)
        }
    }

    Page(
        stopName,
        onBack = onBack,
        actions = {
            IconButton(onClick = { vm.toggleFavoriteStop(stopName) }) {
                Icon(
                    Icons.Filled.Star,
                    if (favorite) "Retirer des favoris" else "Ajouter aux favoris",
                    tint = if (favorite) TamColors.Warning else TamColors.OnCardLine,
                )
            }
        },
    ) {
        val b = board
        if (b == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Prochains passages…")
            }
            return@Page
        }
        Text(
            if (b.realtimeAt != null) "Temps réel · mis à jour toutes les 30 s" else "Horaires théoriques (temps réel indisponible)",
            style = MaterialTheme.typography.bodySmall,
            color = if (b.realtimeAt != null) TamColors.OnCardMuted else TamColors.Warning,
        )
        b.disruptions.forEach { DisruptionBanner(it) }
        if (b.lines.isEmpty()) {
            Text("Aucun passage dans les 2 prochaines heures.")
        }
        b.lines.forEach { BoardLineCard(it, b.nowSec) }
        Button(
            onClick = { vm.startGoto(Place(stopName, b.lat, b.lon, isStop = true)); onTripStarted() },
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) { Text("Y aller", style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun BoardLineCard(l: BoardLine, nowSec: Int) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = TamColors.CardDark, contentColor = Color.White),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            LineBadge(l.line, l.color, l.textColor)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("→ ${l.headsign}", fontWeight = FontWeight.Medium, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    l.passages.forEachIndexed { i, p ->
                        PassageLabel(StopBoard.waitLabel(p.sec, nowSec), p.realtime, big = i == 0)
                    }
                }
            }
        }
    }
}

/** Pastille de ligne (couleurs GTFS). */
@Composable
internal fun LineBadge(line: String, color: String, textColor: String) {
    Box(
        Modifier.widthIn(min = 30.dp)
            .border(1.dp, Color.White, RoundedCornerShape(6.dp))
            .background(hexColor(color), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(line, color = hexColor(textColor), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
    }
}

/** « 4 min », avec un point vert si l'horaire vient du temps réel. */
@Composable
internal fun PassageLabel(text: String, realtime: Boolean, big: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            fontWeight = if (big) FontWeight.Bold else FontWeight.Normal,
            color = if (big) Color.White else TamColors.OnCardMuted,
        )
        if (realtime) {
            Spacer(Modifier.width(4.dp))
            Box(Modifier.size(6.dp).background(Color(0xFF4CD964), CircleShape))
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Accueil : arrêts favoris et arrêts autour de toi
// ------------------------------------------------------------------------------------------------

/** Liste compacte d'arrêts pour l'accueil ; une touche ouvre l'écran Arrêt. */
@Composable
internal fun HomeStops(vm: MainViewModel, onOpen: (String) -> Unit) {
    val stops by vm.homeStops.collectAsState()
    val here by vm.here.collectAsState()
    val settings by vm.settings.collectAsState()
    LaunchedEffect(here, settings?.favoriteStops) {
        while (true) {
            vm.loadHomeStops()
            delay(30_000)
        }
    }
    if (stops.isEmpty()) return
    val (fav, near) = stops.partition { it.favorite }
    if (fav.isNotEmpty()) {
        Text("Arrêts favoris", style = MaterialTheme.typography.titleMedium)
        fav.forEach { StopRow(it, onOpen) }
    }
    if (near.isNotEmpty()) {
        Text("Autour de toi", style = MaterialTheme.typography.titleMedium)
        near.forEach { StopRow(it, onOpen) }
    }
}

@Composable
private fun StopRow(s: StopBoardUi, onOpen: (String) -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable { onOpen(s.name) },
        colors = CardDefaults.cardColors(containerColor = TamColors.CardDark, contentColor = Color.White),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (s.favorite) "★ ${s.name}" else s.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
                s.distM?.let { Text(formatDistance(it), style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted) }
            }
            if (s.lines.isEmpty()) {
                Text("Pas de passage prévu", style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted)
            }
            s.lines.take(4).forEach { l ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LineBadge(l.line, l.color, l.textColor)
                    Spacer(Modifier.width(10.dp))
                    Text(l.headsign, modifier = Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                    l.passages.firstOrNull()?.let { PassageLabel(StopBoard.waitLabel(it.sec, s.nowSec), it.realtime, big = true) }
                }
            }
            if (s.lines.size > 4) {
                Text("+ ${s.lines.size - 4} autres directions", style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted)
            }
        }
    }
}

/** Bandeau orange « perturbation » avec les lignes concernées ; le détail se déplie au toucher. */
@Composable
internal fun DisruptionBanner(d: fr.tony.tammaison.data.realtime.Disruption) {
    var open by remember(d.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .background(Color(0xFF5A3A00), RoundedCornerShape(14.dp))
            .border(1.dp, TamColors.Warning, RoundedCornerShape(14.dp))
            .clickable(enabled = d.text.isNotBlank()) { open = !open }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⚠️", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            Text(
                "Perturbation · ligne${if (d.lines.size > 1) "s" else ""} ${d.lines.joinToString(", ")}",
                fontWeight = FontWeight.Bold, color = TamColors.Warning, modifier = Modifier.weight(1f),
            )
        }
        Text(d.title, color = Color.White)
        if (d.text.isNotBlank()) {
            if (open) Text(d.text, style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted)
            else Text("Toucher pour le détail", style = MaterialTheme.typography.labelSmall, color = TamColors.OnCardMuted)
        }
    }
}
