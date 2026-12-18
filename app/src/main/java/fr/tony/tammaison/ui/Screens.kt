package fr.tony.tammaison.ui

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.filled.Check
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import fr.tony.tammaison.routing.TimelineItem
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.horizontalScroll
import fr.tony.tammaison.settings.AlertSound
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import fr.tony.tammaison.AppGraph
import fr.tony.tammaison.data.gtfs.GtfsRepository
import fr.tony.tammaison.settings.Favorite
import fr.tony.tammaison.settings.Place
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val HHMM = DateTimeFormatter.ofPattern("HH:mm")
private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

@Composable
internal fun Page(title: String, onBack: (() -> Unit)?, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Retour") }
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            actions()
        }
        content()
    }
}

@Composable
internal fun MessageDialog(vm: MainViewModel) {
    val message by vm.message.collectAsState()
    message?.let {
        AlertDialog(
            onDismissRequest = { vm.message.value = null },
            confirmButton = { TextButton(onClick = { vm.message.value = null }) { Text("OK", color = Color.White) } },
            text = { Text(it) },
        )
    }
}

// ------------------------------------------------------------------------------------------------
// Accueil
// ------------------------------------------------------------------------------------------------

@Composable
fun HomeScreen(vm: MainViewModel, onGoto: () -> Unit, onSettings: () -> Unit, onOpenStop: (String) -> Unit = {}) {
    val settings by vm.settings.collectAsState()
    val session by vm.session.collectAsState()
    val gtfs by vm.gtfsStatus.collectAsState()
    val here by vm.here.collectAsState()
    var homeTimeDialog by remember { mutableStateOf(false) }
    MessageDialog(vm)
    if (homeTimeDialog) {
        TimeChoiceDialog("Rentrer à la maison", onDismiss = { homeTimeDialog = false }) { mode, epoch ->
            homeTimeDialog = false
            vm.startHome(departAtEpoch = epoch.takeIf { mode == TimeMode.DEPART }, arriveByEpoch = epoch.takeIf { mode == TimeMode.ARRIVE })
        }
    }

    Page("TaM - Home", onBack = null, actions = {
        IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Réglages") }
    }) {
        when (val s = gtfs) {
            GtfsRepository.Status.Downloading, GtfsRepository.Status.Importing, GtfsRepository.Status.Idle ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(if (s == GtfsRepository.Status.Importing) "Préparation des horaires…" else "Téléchargement du réseau TaM…")
                }
            is GtfsRepository.Status.Error -> Text("Réseau indisponible : ${s.message}", color = MaterialTheme.colorScheme.error)
            // Ligne permanente (toujours au même emplacement) : fraîcheur + mode réseau ; la bannière de session ne la répète pas.
            is GtfsRepository.Status.Ready -> FreshnessStatus(vm)
        }

        val st = settings ?: return@Page
        if (st.home == null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Commence par enregistrer ton adresse ou ton lieu.", fontWeight = FontWeight.Bold)
                    Button(onClick = onSettings) { Text("Renseigner la maison") }
                }
            }
            return@Page
        }

        val current = session
        if (current != null) {
            SessionCard(current, onStop = vm::stopSession, onSelect = vm::selectDeparture, approach = { ApproachCard(vm, it) })
            return@Page
        }

        val distance = here?.let { vm.distanceFromHomeM() }
        val nearHome = distance != null && distance < MainViewModel.NEAR_HOME_M
        Text(
            when {
                distance == null -> "Position en cours…"
                nearHome -> "Tu es à la maison. Où vas-tu ?"
                else -> "Tu es à ${formatDistance(distance)} de chez toi."
            },
            style = MaterialTheme.typography.bodyLarge,
        )

        if (!nearHome) {
            Button(onClick = { vm.startHome() }, modifier = Modifier.fillMaxWidth().height(80.dp), shape = RoundedCornerShape(24.dp), colors = tileColors(TamColors.CardLight)) {
                Icon(Icons.Filled.Home, null); Spacer(Modifier.size(8.dp))
                Text("Rentrer à la maison", style = MaterialTheme.typography.titleLarge)
            }
            OutlinedButton(onClick = { homeTimeDialog = true }, modifier = Modifier.fillMaxWidth()) {
                Text("🕒  Rentrer à une heure précise…", color = Color.White)
            }
            Button(onClick = onGoto, modifier = Modifier.fillMaxWidth().height(80.dp), shape = RoundedCornerShape(24.dp), colors = tileColors(TamColors.CardDark)) {
                Icon(Icons.Filled.Place, null); Spacer(Modifier.size(8.dp))
                Text("Aller ailleurs…", style = MaterialTheme.typography.titleLarge)
            }
        } else {
            Button(onClick = onGoto, modifier = Modifier.fillMaxWidth().height(80.dp), shape = RoundedCornerShape(24.dp), colors = tileColors(TamColors.CardLight)) {
                Icon(Icons.Filled.Place, null); Spacer(Modifier.size(8.dp))
                Text("Aller à…", style = MaterialTheme.typography.titleLarge)
            }
        }

        st.favorites.forEach { f ->
            Button(
                onClick = { vm.startGoto(f.asDestination()) },
                modifier = Modifier.fillMaxWidth().height(64.dp),
                shape = RoundedCornerShape(20.dp),
                colors = tileColors(TamColors.CardDark),
            ) {
                Icon(Icons.Filled.Star, null); Spacer(Modifier.size(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.titleMedium)
                    Text(f.place.label, style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted, maxLines = 1)
                }
            }
        }

        st.scheduled?.takeIf { it.alarmAtEpoch + 3600 > System.currentTimeMillis() / 1000 }?.let { sch ->
            Card(onClick = { vm.showScheduled(sch) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Départ programmé", fontWeight = FontWeight.Bold)
                    Text(sch.destination.label)
                    Text(
                        "Arrivée vers ${MainViewModel.epochToLocal(sch.arriveByEpoch).format(HHMM)} · " +
                            "départ vers ${MainViewModel.epochToLocal(sch.leaveAtEpoch).format(HHMM)}",
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.cancelScheduled() }) { Text("Annuler") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { vm.showScheduled(sch) }) { Text("Voir le trajet") }
                    }
                }
            }
            val detail by vm.scheduledDetail.collectAsState()
            detail?.let { text ->
                AlertDialog(
                    onDismissRequest = { vm.scheduledDetail.value = null },
                    title = { Text("Trajet prévu") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(sch.destination.label, fontWeight = FontWeight.Bold)
                            Text(text)
                        }
                    },
                    confirmButton = { TextButton(onClick = { vm.scheduledDetail.value = null }) { Text("Fermer") } },
                )
            }
        }

        HomeStops(vm, onOpenStop)

        Text(
            "Maison : ${st.home.label}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Ligne d'état permanente de l'accueil (même emplacement, tous les états) : « Dernière
 * actualisation : <…> » en blanc quand le téléphone est connecté, en jaune warning précédé
 * de « Hors ligne » sinon. Aucun « jamais » : tant que rien n'a été récupéré, la ligne est
 * aimable (« en cours… » connecté, « on suit les horaires théoriques » coupé).
 */
@Composable
private fun FreshnessStatus(vm: MainViewModel) {
    val online by vm.online.collectAsState()
    val lastFetch by vm.realtimeLastFetch.collectAsState()
    // Copie locale : les propriétés déléguées ne smart-castent pas.
    val isOnline = online
    val rel = lastFetch?.let { relativeTimeLabel(it) }
    val text = when {
        rel != null && !isOnline -> "Hors ligne · Dernière actualisation : $rel"
        rel != null -> "Dernière actualisation : $rel"
        !isOnline -> "Hors ligne · on suit les horaires théoriques"
        else -> "Dernière actualisation : en cours…"
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = if (isOnline) MaterialTheme.colorScheme.onSurface else TamColors.Warning,
    )
}

@Composable
private fun SessionCard(
    s: fr.tony.tammaison.session.SessionUi,
    onStop: () -> Unit,
    onSelect: (Int?) -> Unit,
    approach: @Composable (fr.tony.tammaison.routing.JourneyView) -> Unit = {},
) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = TamColors.CardDark, contentColor = Color.White),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val sel = s.selected
            val ob = s.onBoard
            // « Retour » : on revoit la liste sans annuler le choix (le suivi continue).
            var showList by remember(sel) { mutableStateOf(false) }
            if (showList && sel != null) BackHandler { showList = false }
            if (ob == null) s.disruptions.forEach { DisruptionBanner(it) }
            // Mode du plan : la fraîcheur et « hors ligne » vivent dans la ligne d'accueil
            // (toujours affichée, au même emplacement) — pas de doublon ici.
            val hasVehicle = ob != null || s.options.any { it.badges.isNotEmpty() }
            if (s.theoretical && hasVehicle) {
                Text(
                    "Horaires théoriques",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = TamColors.Warning,
                )
            }
            when {
                ob != null -> OnBoardContent(ob)
                s.options.isEmpty() -> {
                    Text(s.status ?: "Calcul de l'itinéraire…", style = MaterialTheme.typography.titleLarge)
                    s.statusDetail?.let { Text(it, color = TamColors.OnCardMuted) }
                }
                sel == null || showList -> {
                    if (sel != null) {
                        Text("Touche un autre départ pour changer.", style = MaterialTheme.typography.bodyMedium, color = TamColors.OnCardMuted)
                    }
                    s.warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    s.options.forEachIndexed { i, v ->
                        DepartureRow(v, chosen = i == sel) {
                            if (i == sel) showList = false else onSelect(v.trip)
                        }
                    }
                }
                else -> ChosenDeparture(s, s.options[sel], onChange = { showList = true }, approach = approach)
            }
            Spacer(Modifier.height(4.dp))
            // Le suivi n'existe qu'une fois un départ choisi (ou à bord) : avant, on propose juste d'annuler.
            val tracking = ob != null || (sel != null && s.options.isNotEmpty())
            if (tracking) {
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = TamColors.DarkRed, contentColor = Color.White),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) { Text("Arrêter le suivi") }
            } else {
                OutlinedButton(onClick = onStop, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Annuler", color = Color.White)
                }
            }
        }
    }
}

/** Dans le tram ou le bus : temps avant la descente, prochain arrêt, reste du trajet. */
@Composable
private fun OnBoardContent(v: fr.tony.tammaison.routing.OnBoardView) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        LinePill(v.badge)
        Spacer(Modifier.height(8.dp))
        Text("Descends dans", style = MaterialTheme.typography.titleMedium)
        Text(v.big, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(v.sentence, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(v.alight, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.background(TamColors.CardLight, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        ) { Text(v.nextStop, style = MaterialTheme.typography.bodyMedium) }
        Spacer(Modifier.height(6.dp))
        Text(v.arrival, style = MaterialTheme.typography.bodyMedium, color = TamColors.OnCardMuted)
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = TamColors.OnCardLine)
    Timeline(v.timeline)
}

/** Une ligne de la liste : heure de départ, lignes empruntées, heure d'arrivée. */
@Composable
private fun DepartureRow(v: fr.tony.tammaison.routing.JourneyView, chosen: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(TamColors.CardLight, RoundedCornerShape(16.dp))
            .then(if (chosen) Modifier.border(3.dp, Color.White, RoundedCornerShape(16.dp)) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (v.leaveIn == "maintenant") "Tu dois partir maintenant" else "Tu dois partir ${v.leaveIn}",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (v.badges.isEmpty()) Text("🚶 À pied · ${v.big}", style = MaterialTheme.typography.titleSmall)
            else Badges(v.badges)
        }
        Row(verticalAlignment = Alignment.Bottom) {
            TimeLabel("Départ", v.leaveAt)
            Text("  →  ", style = MaterialTheme.typography.titleMedium, color = TamColors.OnCardMuted)
            TimeLabel("Arrivée", v.arriveAt)
            Spacer(Modifier.weight(1f))
            tripDuration(v.leaveAt, v.arriveAt)?.let {
                Column(horizontalAlignment = Alignment.End) {
                    val theoretical = v.badges.any { badge -> !badge.realtime }
                    Text(
                        when {
                            v.late -> "Durée · en retard"
                            theoretical -> "Durée · théorique"
                            else -> "Durée"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (v.late) MaterialTheme.colorScheme.error else TamColors.OnCardMuted,
                    )
                    Text(it, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                }
            } ?: run {
                if (v.late) Text("en retard", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        if (chosen) Text("✓ Choisi · suivi en cours", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

/** « 42 min » / « 1 h 05 » entre deux heures « HH:MM » (passage de minuit compris). */
private fun tripDuration(from: String, to: String): String? {
    fun min(t: String) = t.split(":").takeIf { it.size == 2 }?.let { (h, m) -> h.toIntOrNull()?.times(60)?.plus(m.toIntOrNull() ?: return null) }
    val a = min(from) ?: return null
    val b = min(to) ?: return null
    val d = (b - a + 1440) % 1440
    return if (d < 60) "$d min" else "${d / 60} h %02d".format(d % 60)
}

/** « 14:00 » (aujourd'hui), « hier à 21:05 » ou « le 12/12 à 21:05 » — epoch en secondes. */
private fun relativeTimeLabel(epochSec: Long): String {
    val zdt = Instant.ofEpochSecond(epochSec).atZone(AppGraph.ZONE)
    val today = LocalDate.now(AppGraph.ZONE)
    val d = zdt.toLocalDate()
    return when (d) {
        today -> zdt.format(HHMM)
        today.minusDays(1) -> "hier à ${zdt.format(HHMM)}"
        else -> "le ${d.format(DMY)} à ${zdt.format(HHMM)}"
    }
}

@Composable
private fun TimeLabel(label: String, time: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TamColors.OnCardMuted)
        Text(time, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
    }
}

/** Départ choisi : compte à rebours, phrase, lignes ; le détail est replié. */
@Composable
private fun ChosenDeparture(
    s: fr.tony.tammaison.session.SessionUi,
    v: fr.tony.tammaison.routing.JourneyView,
    onChange: () -> Unit,
    approach: @Composable (fr.tony.tammaison.routing.JourneyView) -> Unit = {},
) {
    var showDetail by remember { mutableStateOf(true) }
    if (s.options.size > 1) BackHandler(onBack = onChange)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(v.bigLabel, style = MaterialTheme.typography.titleMedium)
        Text(v.big, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(v.sentence, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (v.badges.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Badges(v.badges)
        }
    }
    s.warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    approach(v)
    v.walkTo?.let { target ->
        val context = LocalContext.current
        val lat = target.lat ?: s.request.destLat
        val lon = target.lon ?: s.request.destLon
        Button(
            onClick = { openWalkingDirections(context, lat, lon) },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = TamColors.CardLight, contentColor = Color.White),
        ) {
            Icon(Icons.Filled.Place, null); Spacer(Modifier.size(8.dp))
            Text("Itinéraire à pied jusqu'à ${if (target.name == "chez toi") "chez toi" else target.name}", maxLines = 1)
        }
    }
    v.walkOption?.let { Text("🚶 $it", style = MaterialTheme.typography.bodyMedium, color = TamColors.OnCardMuted) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        if (s.options.size > 1) {
            OutlinedButton(onClick = onChange) {
                Icon(Icons.Filled.ArrowBack, null, tint = Color.White); Spacer(Modifier.size(6.dp))
                Text("Retour", color = Color.White)
            }
            Spacer(Modifier.size(8.dp))
        }
        TextButton(onClick = { showDetail = !showDetail }) {
            Text(if (showDetail) "Masquer le trajet" else "Voir le trajet", color = TamColors.OnCardMuted)
        }
    }
    if (showDetail) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = TamColors.OnCardLine)
        Timeline(v.timeline)
    }
}

@Composable
private fun Badges(items: List<TimelineItem>) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { i, item ->
            if (i > 0) Text(" › ", color = TamColors.OnCardMuted)
            LinePill(item)
        }
    }
}

@Composable
private fun Timeline(items: List<TimelineItem>) {
    items.forEachIndexed { i, item ->
        val last = i == items.lastIndex
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Text(
                item.time,
                style = MaterialTheme.typography.bodyMedium,
                color = TamColors.OnCardMuted,
                modifier = Modifier.width(52.dp),
            )
            Column(Modifier.width(36.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (item.kind) {
                    TimelineItem.Kind.RIDE -> LinePill(item)
                    TimelineItem.Kind.WALK -> Text("🚶", style = MaterialTheme.typography.bodyMedium)
                    TimelineItem.Kind.WAIT -> Text("⏱", style = MaterialTheme.typography.bodyMedium)
                    TimelineItem.Kind.END -> Icon(if (item.title == "Chez toi") Icons.Filled.Home else Icons.Filled.Place, null, Modifier.size(20.dp))
                }
                if (!last) {
                    Box(
                        Modifier.padding(vertical = 2.dp).width(if (item.kind == TimelineItem.Kind.RIDE) 4.dp else 2.dp)
                            .weight(1f)
                            .background(
                                if (item.kind == TimelineItem.Kind.RIDE) hexColor(item.lineColor)
                                else TamColors.OnCardLine,
                            ),
                    )
                }
            }
            Column(Modifier.weight(1f).padding(start = 8.dp, bottom = if (last) 0.dp else 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (item.kind == TimelineItem.Kind.WALK) FontWeight.Normal else FontWeight.Medium,
                    )
                }
                item.subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = TamColors.OnCardMuted)
                }
            }
        }
    }
}

@Composable
private fun LinePill(item: TimelineItem) {
    Box(
        Modifier.border(1.dp, Color.White, RoundedCornerShape(6.dp))
            .background(hexColor(item.lineColor), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(item.line ?: "", color = hexColor(item.lineTextColor), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    }
}

internal fun hexColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor("#$hex")) }.getOrDefault(Color.Gray)

internal fun formatDistance(m: Double) = if (m < 1000) "${m.roundToInt()} m" else "%.1f km".format(m / 1000)

// ------------------------------------------------------------------------------------------------
// Recherche d'adresse ou de lieu (réutilisée par « Aller à » et les réglages)
// ------------------------------------------------------------------------------------------------

@Composable
private fun PlacePicker(vm: MainViewModel, label: String, onPick: (Place) -> Unit) {
    var query by remember { mutableStateOf("") }
    val results by vm.searchResults.collectAsState()
    val searching by vm.searching.collectAsState()
    // Recherche automatique 1 s après la dernière touche (chaque frappe relance l'attente).
    LaunchedEffect(query) {
        if (query.trim().length < 3) return@LaunchedEffect
        delay(1000)
        vm.search(query.trim(), auto = true)
    }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { vm.search(query) }),
        trailingIcon = {
            if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else TextButton(onClick = { vm.search(query) }) { Text("Chercher", color = Color.White, fontWeight = FontWeight.Bold) }
        },
    )
    results.forEach { place ->
        Row(
            Modifier.fillMaxWidth().clickable { onPick(place) }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(place.label, modifier = Modifier.weight(1f))
            if (place.isStop) Text("arrêt", style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted)
        }
        HorizontalDivider()
    }
}

// ------------------------------------------------------------------------------------------------
// Aller à…
// ------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationScreen(vm: MainViewModel, onDone: () -> Unit, onOpenStop: (String) -> Unit = {}) {
    var dest by remember { mutableStateOf<Place?>(null) }
    var mode by remember { mutableStateOf(TimeMode.NOW) }
    var showPicker by remember { mutableStateOf(false) }
    val defaultTime = LocalTime.now(AppGraph.ZONE).plusHours(1).withMinute(0)
    val timeState = rememberTimePickerState(defaultTime.hour, defaultTime.minute, is24Hour = true)
    val preview by vm.preview.collectAsState()
    MessageDialog(vm)

    fun epoch() = nextEpoch(timeState.hour, timeState.minute)
    fun departAt() = if (mode == TimeMode.DEPART) epoch() else null
    fun arriveBy() = if (mode == TimeMode.ARRIVE) epoch() else null
    fun refresh() { dest?.let { vm.previewTrip(it, departAt(), arriveBy()) } }

    Page("Aller à…", onBack = onDone) {
        val d = dest
        if (d == null) {
            vm.settings.value?.favorites?.forEach { f ->
                Text(
                    "★ ${f.name}",
                    modifier = Modifier.fillMaxWidth()
                        .clickable { dest = f.asDestination(); refresh() }
                        .padding(vertical = 10.dp),
                    fontWeight = FontWeight.Medium,
                )
            }
            PlacePicker(vm, "Adresse ou lieu") { dest = it; vm.clearSearch(); refresh() }
            return@Page
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(d.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                TextButton(onClick = { dest = null; vm.clearSearch() }) { Text("Changer") }
            }
        }
        if (d.isStop) {
            OutlinedButton(onClick = { onOpenStop(d.label) }, modifier = Modifier.fillMaxWidth()) {
                Text("🕒  Prochains passages à cet arrêt", color = Color.White)
            }
        }
        ModeChips(mode, withNow = true) { mode = it; refresh() }
        if (mode != TimeMode.NOW) {
            OutlinedButton(onClick = { showPicker = true }) {
                Text(
                    (if (mode == TimeMode.DEPART) "Départ à " else "Arrivée avant ") + "%02d:%02d".format(timeState.hour, timeState.minute),
                    color = Color.White,
                )
            }
        }
        preview?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Button(
            onClick = { vm.startGoto(d, departAt(), arriveBy()); onDone() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
        ) { Text(if (mode == TimeMode.NOW) "C'est parti" else "Voir les départs", style = MaterialTheme.typography.titleMedium) }
    }

    if (showPicker) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = { showPicker = false; refresh() }) { Text("OK", color = Color.White) }
            },
            text = { TimePicker(state = timeState) },
        )
    }
}

enum class TimeMode { NOW, DEPART, ARRIVE }

/** Prochaine occurrence de hh:mm : aujourd'hui, ou demain si elle est passée depuis plus de 10 min. */
private fun nextEpoch(hour: Int, minute: Int): Long {
    val now = ZonedDateTime.now(AppGraph.ZONE)
    var t = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
    if (t.isBefore(now.minusMinutes(10))) t = t.plusDays(1)
    return t.toEpochSecond()
}

@Composable
private fun ModeChips(mode: TimeMode, withNow: Boolean, onChange: (TimeMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (withNow) FilterChip(selected = mode == TimeMode.NOW, onClick = { onChange(TimeMode.NOW) }, label = { Text("Maintenant") })
        FilterChip(selected = mode == TimeMode.DEPART, onClick = { onChange(TimeMode.DEPART) }, label = { Text("Partir à") })
        FilterChip(selected = mode == TimeMode.ARRIVE, onClick = { onChange(TimeMode.ARRIVE) }, label = { Text("Arriver avant") })
    }
}

/** Choisir « Partir à » ou « Arriver avant » une heure, puis calculer les départs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeChoiceDialog(title: String, onDismiss: () -> Unit, onConfirm: (TimeMode, Long) -> Unit) {
    var mode by remember { mutableStateOf(TimeMode.ARRIVE) }
    val d = LocalTime.now(AppGraph.ZONE).plusMinutes(30)
    val state = rememberTimePickerState(d.hour, d.minute / 5 * 5, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ModeChips(mode, withNow = false) { mode = it }
                TimePicker(state = state)
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(mode, nextEpoch(state.hour, state.minute)) }) { Text("Voir les départs", color = Color.White) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler", color = TamColors.OnCardMuted) } },
    )
}

// ------------------------------------------------------------------------------------------------
// Réglages
// ------------------------------------------------------------------------------------------------

@Composable
fun SettingsScreen(vm: MainViewModel, onDone: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val st = settings ?: return
    // Valeurs initiales lues une fois : la sauvegarde ne doit pas réinitialiser ce qu'on est en train de modifier.
    var home by remember { mutableStateOf(st.home) }
    var margin by remember { mutableFloatStateOf(st.marginMin.toFloat()) }
    var walk by remember { mutableFloatStateOf(st.walkKmh.toFloat()) }
    val walkRounded = (walk * 10).roundToInt() / 10.0
    var favorites by remember { mutableStateOf(st.favorites) }
    var alertPrefs by remember { mutableStateOf(st.alerts) }
    var adding by remember { mutableStateOf(false) }
    var favName by remember { mutableStateOf("") }
    var favPlace by remember { mutableStateOf<Place?>(null) }
    val changed = home != st.home || margin.roundToInt() != st.marginMin || walkRounded != st.walkKmh ||
        favorites != st.favorites
    var savedPopup by remember { mutableIntStateOf(0) }
    MessageDialog(vm)

    // Sauvegarde automatique 1 s après la dernière modification.
    LaunchedEffect(home, margin.roundToInt(), walkRounded, favorites) {
        if (!changed) return@LaunchedEffect
        delay(1000)
        vm.saveSettings(home, margin.roundToInt(), walkRounded, favorites)
        savedPopup++
    }
    // En quittant l'écran avant la seconde : on sauvegarde quand même.
    val latestSave by rememberUpdatedState(
        if (changed) { { vm.saveSettings(home, margin.roundToInt(), walkRounded, favorites) } } else null
    )
    DisposableEffect(Unit) { onDispose { latestSave?.invoke() } }
    // Alertes : sauvegarde 1 s après le dernier changement, comme le reste.
    LaunchedEffect(alertPrefs) {
        if (alertPrefs == st.alerts) return@LaunchedEffect
        delay(1000)
        vm.saveAlerts(alertPrefs)
        savedPopup++
    }
    var testSent by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
    Page("Réglages", onBack = onDone) {
        Text("Maison", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(home?.label ?: "Pas encore renseignée", fontWeight = FontWeight.Medium)
            }
        }
        // Une seule recherche à la fois (maison ou favori) : elles partagent les résultats.
        if (!adding) PlacePicker(vm, "Adresse ou lieu (ex. 12 rue de la Loge ou Mosson)") { home = it; vm.clearSearch() }

        HorizontalDivider()
        Text("Favoris", style = MaterialTheme.typography.titleMedium)
        if (favorites.isEmpty() && !adding) {
            Text("Ajoute tes lieux habituels pour y aller en un geste.", style = MaterialTheme.typography.bodySmall)
        }
        favorites.forEachIndexed { i, f ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("★ ${f.name}", fontWeight = FontWeight.Medium)
                        Text(f.place.label, style = MaterialTheme.typography.bodySmall, color = TamColors.OnCardMuted)
                    }
                    IconButton(onClick = { favorites = favorites.filterIndexed { j, _ -> j != i } }) {
                        Icon(Icons.Filled.Delete, "Supprimer ${f.name}")
                    }
                }
            }
        }
        if (adding) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = favName, onValueChange = { favName = it },
                        label = { Text("Nom (ex. Travail)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    val fp = favPlace
                    if (fp != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(fp.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            TextButton(onClick = { favPlace = null }) { Text("Changer") }
                        }
                    } else {
                        PlacePicker(vm, "Adresse ou lieu (ex. 5 rue Sainte-Catherine)") { favPlace = it; vm.clearSearch() }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { adding = false; favName = ""; favPlace = null; vm.clearSearch() }) { Text("Annuler") }
                        Button(
                            onClick = {
                                favorites = favorites + Favorite(favName.trim(), fp!!)
                                adding = false; favName = ""; favPlace = null
                            },
                            enabled = favName.isNotBlank() && fp != null,
                        ) { Text("Ajouter") }
                    }
                }
            }
        } else {
            OutlinedButton(onClick = { adding = true; vm.clearSearch() }, modifier = Modifier.fillMaxWidth()) {
                Text("+ Ajouter un favori", color = Color.White)
            }
        }

        HorizontalDivider()
        Text("Avance à l'arrêt : ${margin.roundToInt()} min", style = MaterialTheme.typography.titleMedium)
        Text("Temps d'attente voulu sur le quai avant l'arrivée du tram ou du bus.", style = MaterialTheme.typography.bodySmall)
        Slider(value = margin, onValueChange = { margin = it }, valueRange = 0f..5f, steps = 4, colors = tamSliderColors())

        Text("Vitesse de marche : %.1f km/h".format(walkRounded), style = MaterialTheme.typography.titleMedium)
        Slider(value = walk, onValueChange = { walk = it }, valueRange = 3.5f..6.5f, colors = tamSliderColors())

        HorizontalDivider()
        Text("Alertes de départ", style = MaterialTheme.typography.titleMedium)
        Text("Quand le suivi est lancé et qu'un départ est choisi.", style = MaterialTheme.typography.bodySmall)
        SwitchRow("Avant le départ", "« Pars dans 10 min », « Pars dans 3 min »", alertPrefs.before) {
            alertPrefs = alertPrefs.copy(before = it)
        }
        AnimatedVisibility(alertPrefs.before) {
            AlertOptions(
                sound = alertPrefs.beforeSound, wake = alertPrefs.beforeWake,
                onSound = { alertPrefs = alertPrefs.copy(beforeSound = it) },
                onWake = { alertPrefs = alertPrefs.copy(beforeWake = it) },
                onTest = { vm.testAlert(alertPrefs, now = false); testSent = true },
            )
        }
        SwitchRow("Au moment de partir", "« Pars maintenant ! »", alertPrefs.atDeparture) {
            alertPrefs = alertPrefs.copy(atDeparture = it)
        }
        AnimatedVisibility(alertPrefs.atDeparture) {
            AlertOptions(
                sound = alertPrefs.nowSound, wake = alertPrefs.nowWake,
                onSound = { alertPrefs = alertPrefs.copy(nowSound = it) },
                onWake = { alertPrefs = alertPrefs.copy(nowWake = it) },
                onTest = { vm.testAlert(alertPrefs, now = true); testSent = true },
            )
        }
        if (testSent) {
            Text("L'alerte arrive dans 5 s : verrouille l'écran pour voir la sortie de veille.", style = MaterialTheme.typography.bodySmall)
        }

        HorizontalDivider()
        Text(
            "Données : réseau, temps réel et noms d'arrêts TaM (open data, licence ODbL). " +
                "Adresses : API Adresse (data.gouv.fr), seul le texte recherché lui est envoyé.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    SavedPopup(savedPopup, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp))
    }
}

/** Son + sortie de veille d'un type d'alerte, en retrait sous son interrupteur. */
@Composable
private fun AlertOptions(
    sound: AlertSound, wake: Boolean,
    onSound: (AlertSound) -> Unit, onWake: (Boolean) -> Unit, onTest: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(TamColors.SliderBlue.copy(alpha = 0.5f), RoundedCornerShape(2.dp)))
        Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Son", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                AlertSound.entries.forEach { s ->
                    FilterChip(selected = sound == s, onClick = { onSound(s) }, label = { Text(s.label, color = Color.White) })
                }
            }
            SwitchRow("Allumer l'écran", "Sort le téléphone de veille", wake, onWake)
            TextButton(onClick = onTest, contentPadding = PaddingValues(0.dp)) { Text("Tester", color = Color.White) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = TamColors.SliderBlue, checkedThumbColor = Color.White),
        )
    }
}

/** Petite bulle « Modification sauvegardée », affichée 2 s à chaque sauvegarde ([trigger] incrémenté). */
@Composable
private fun SavedPopup(trigger: Int, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(trigger) {
        if (trigger == 0) return@LaunchedEffect
        visible = true
        delay(2000)
        visible = false
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier
                .background(TamColors.ButtonBlack, RoundedCornerShape(50))
                .border(1.dp, TamColors.SliderBlue.copy(alpha = 0.5f), RoundedCornerShape(50))
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Check, null, tint = TamColors.SliderBlue, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Modification sauvegardée", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Curseurs bien visibles en mode clair comme en sombre. */
@Composable
private fun tamSliderColors() = SliderDefaults.colors(
    thumbColor = TamColors.SliderBlue,
    activeTrackColor = TamColors.SliderBlue,
    inactiveTrackColor = TamColors.SliderBlue.copy(alpha = 0.25f),
    activeTickColor = Color.White,
    inactiveTickColor = TamColors.SliderBlue.copy(alpha = 0.6f),
)

@Composable
private fun tileColors(bg: Color) = ButtonDefaults.buttonColors(containerColor = bg, contentColor = Color.White)

/** Ouvre Google Maps (application ou site) en itinéraire piéton depuis la position actuelle. */
private fun openWalkingDirections(context: android.content.Context, lat: Double, lon: Double) {
    val dest = String.format(java.util.Locale.US, "%.6f,%.6f", lat, lon)
    val uri = android.net.Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$dest&travelmode=walking")
    try {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
    } catch (e: android.content.ActivityNotFoundException) {
        // Ni Google Maps ni navigateur : rien à ouvrir.
    }
}
