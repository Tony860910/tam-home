package fr.tony.tammaison.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

enum class Screen { Home, Destination, Settings, Stop }

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TamTheme {
                Surface(color = MaterialTheme.colorScheme.background) { App(vm) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshLocation()
    }
}

@Composable
private fun App(vm: MainViewModel) {
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }

    val permissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshLocation()
    }
    LaunchedEffect(Unit) { launcher.launch(permissions) }

    BackHandler(enabled = screen != Screen.Home) { vm.clearSearch(); screen = Screen.Home }

    when (screen) {
        Screen.Home -> HomeScreen(
            vm,
            onGoto = { vm.clearSearch(); screen = Screen.Destination },
            onSettings = { vm.clearSearch(); screen = Screen.Settings },
            onOpenStop = { vm.openStop(it); screen = Screen.Stop },
        )
        Screen.Destination -> DestinationScreen(
            vm,
            onDone = { vm.clearSearch(); screen = Screen.Home },
            onOpenStop = { vm.clearSearch(); vm.openStop(it); screen = Screen.Stop },
        )
        Screen.Stop -> StopScreen(vm, onBack = { screen = Screen.Home }, onTripStarted = { screen = Screen.Home })
        Screen.Settings -> SettingsScreen(vm, onDone = { vm.clearSearch(); screen = Screen.Home })
    }
}

@Composable
private fun TamTheme(content: @Composable () -> Unit) {
    // Palette inspirée de l'appli TaM : fond bleu marine, cartes sombres ou bleu-gris, texte blanc.
    // Toujours la même, que le téléphone soit en mode clair ou sombre.
    val colors = darkColorScheme(
        primary = TamColors.CardLight, onPrimary = Color.White,
        primaryContainer = TamColors.CardDark, onPrimaryContainer = Color.White,
        secondary = Color(0xFFFBBA00),
        background = TamColors.Navy, onBackground = Color.White,
        surface = TamColors.Navy, onSurface = Color.White,
        surfaceVariant = TamColors.CardDark, onSurfaceVariant = TamColors.OnCardMuted,
        // Cartes Material (adresse maison, accueil) : même gris-bleu sombre que la carte de trajet.
        surfaceContainerLowest = TamColors.CardDark, surfaceContainerLow = TamColors.CardDark,
        surfaceContainer = TamColors.CardDark, surfaceContainerHigh = TamColors.CardDark,
        surfaceContainerHighest = TamColors.CardDark,
        outline = Color.White.copy(alpha = 0.5f), outlineVariant = Color.White.copy(alpha = 0.2f),
        error = Color(0xFFFF8A80),
    )
    MaterialTheme(colorScheme = colors, content = content)
}

object TamColors {
    val Navy = Color(0xFF1B2B6B)
    val CardDark = Color(0xFF1E2230)
    val CardLight = Color(0xFF3D4B8A)
    val ButtonBlack = Color(0xFF000000)
    val DarkRed = Color(0xFF9B1C1C)
    val SliderBlue = Color(0xFFA9BCFF)
    val OnCardMuted = Color.White.copy(alpha = 0.72f)
    val OnCardLine = Color.White.copy(alpha = 0.35f)

    /** Jaune « avertissement » (même jaune que la pastille de ligne B2) : données temps réel dégradées. */
    val Warning = Color(0xFFFBBA00)
}
