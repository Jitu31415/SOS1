package com.signallink.sos

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.delay
import java.util.Locale

private val Red = Color(0xFFDC2626)
private val Green = Color(0xFF22C55E)
private val Amber = Color(0xFFFBBF24)
private val Muted = Color(0xFFA9B4C6)
private val Colors = darkColorScheme(
    primary = Green, onPrimary = Color(0xFF052E16),
    secondaryContainer = Amber, onSecondaryContainer = Color.Black, // selected chips
    onBackground = Color.White, onSurface = Color.White,
    background = Color(0xFF0B1120), surface = Color(0xFF0B1120),
    surfaceContainerHighest = Color(0xFF182234), error = Color(0xFFF87171),
)

private enum class Screen { HOME, SOS, SEARCH }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        setContent {
            val alarm by QuakeService.alarm.collectAsState()
            // Over the lock screen, but only while the phone is asking.
            LaunchedEffect(alarm != null) {
                if (Build.VERSION.SDK_INT >= 27) {
                    setShowWhenLocked(alarm != null)
                    setTurnScreenOn(alarm != null)
                }
            }
            MaterialTheme(colorScheme = Colors) {
                Surface(Modifier.fillMaxSize()) {
                    val bangla by Lang.bangla.collectAsState()
                    key(bangla) { alarm?.let { AreYouOk(it) } ?: App() }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        SosService.resumeIfInterrupted(this)
        HelperService.resumeIfWanted(this)
        QuakeService.resumeIfWanted(this)
        Updater.schedule(this)
    }
}

@Composable
private fun App() {
    val sos by SosService.state.collectAsState()
    val active = sos.active
    var screen by rememberSaveable { mutableStateOf(if (active) Screen.SOS else Screen.HOME) }
    // Whoever picks the phone up should see at once how to stop or confirm it.
    LaunchedEffect(sos.automatic) { if (sos.automatic) screen = Screen.SOS }
    BackHandler(screen != Screen.HOME) { screen = Screen.HOME }
    Box(Modifier.safeDrawingPadding()) {
        when (screen) {
            Screen.HOME -> HomeScreen(active, { screen = Screen.SOS }, { screen = Screen.SEARCH })
            Screen.SOS -> SosScreen { screen = Screen.HOME }
            Screen.SEARCH -> SearchScreen { screen = Screen.HOME }
        }
    }
}

// -------------------------------------------------------------------- home

@Composable
private fun HomeScreen(sosActive: Boolean, onSos: () -> Unit, onSearch: () -> Unit) = Page {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text("SignalLink SOS", fontSize = 30.sp, fontWeight = FontWeight.Black)
        val context = LocalContext.current
        val bangla by Lang.bangla.collectAsState()
        TextButton({ Lang.set(context, !bangla) }) { Text(if (bangla) "English" else "বাংলা", fontSize = 18.sp) }
    }
    Text(tr("Finds people by Bluetooth. No internet or phone signal needed."), color = Muted)
    BigChoice(if (sosActive) tr("Your SOS is on") else tr("I need help"), if (sosActive) tr("Tap to see or stop it") else tr("Send an SOS to every rescuer nearby"), Red, Color.White, onSos)
    BigChoice(tr("I am searching"), tr("Find phones that are sending an SOS"), Green, Color(0xFF052E16), onSearch)
    EmergencyCall()
    HelperSwitch()
    QuakeSwitch()
    Readiness()
    KeepRunning()
    Updates()
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
            Text(tr("Know the limits"), fontWeight = FontWeight.Bold)
            Text(
                tr("Bluetooth usually reaches 10 to 50 metres, and less through concrete. An SOS travels further only where other phones with SignalLink pass it on. If you have any phone signal, call for help first."),
                color = Muted,
            )
            val context = LocalContext.current
            TextButton({ context.open(Intent(Intent.ACTION_DIAL)) }) { Text(tr("Open the phone dialler")) }
        }
    }
}

/** Reaches further than any Bluetooth, for as long as there is a phone signal. Only fills in the number. */
@Composable
private fun EmergencyCall() {
    val context = LocalContext.current
    if (!remember { inBangladesh(context) }) return
    OutlinedButton({ context.open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:999"))) }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Call 999"), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(tr("Police, fire and ambulance. Free, but needs phone signal."), color = Muted, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun BigChoice(title: String, subtitle: String, color: Color, onColor: Color, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().heightIn(min = 120.dp),
    shape = RoundedCornerShape(20.dp), colors = ButtonDefaults.buttonColors(color, onColor),
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Black)
        Text(subtitle, textAlign = TextAlign.Center)
    }
}

/** Every phone that listens and repeats is one more step an SOS can travel. */
@Composable
private fun HelperSwitch() {
    val context = LocalContext.current
    val on by HelperService.active.collectAsState()
    val mesh by Mesh.get(context).state.collectAsState()
    val turnOn = rememberPrepare { HelperService.set(context, true) }
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(tr("Help SOS messages travel further"), Modifier.weight(1f).padding(end = 12.dp), fontWeight = FontWeight.Bold)
                Switch(on, { if (it) turnOn() else HelperService.set(context, false) })
            }
            val problem = mesh.problem ?: mesh.quietBecause
            Text(
                when {
                    !on -> tr("Your phone listens in the background and repeats any SOS it hears. Uses some battery.")
                    problem != null -> problem
                    mesh.passingOn > 0 -> tr("Passing on %s SOS now. Tap I am searching to see who.", mesh.passingOn)
                    else -> tr("On. No SOS heard yet.")
                },
                color = when {
                    !on -> Muted
                    problem != null -> Amber
                    else -> Green
                },
            )
        }
    }
}

@Composable
private fun QuakeSwitch() {
    val context = LocalContext.current
    val on by QuakeService.active.collectAsState()
    val turnOn = rememberPrepare { QuakeService.set(context, true) }
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(tr("SOS by itself after an earthquake"), Modifier.weight(1f).padding(end = 12.dp), fontWeight = FontWeight.Bold)
                Switch(on, { if (it) turnOn() else QuakeService.set(context, false) })
            }
            Text(
                if (on) tr("On, while this phone lies still. It cannot tell shaking from walking while you carry it. Keep Bluetooth on.")
                else tr("If this phone lies still and feels strong shaking, it sounds for a minute and then sends an SOS, unless you stop it. Uses some battery."),
                color = if (on) Green else Muted,
            )
        }
    }
}

/** The phone felt strong shaking. The buttons are big, because hands may be shaking too. */
@Composable
private fun AreYouOk(sendsAt: Long) = Column(
    Modifier.fillMaxSize().background(Red).safeDrawingPadding().padding(24.dp),
    Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    val context = LocalContext.current
    var left by remember { mutableStateOf(QuakeService.COUNTDOWN_MS / 1000) }
    LaunchedEffect(sendsAt) {
        while (true) {
            left = ((sendsAt - android.os.SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
            delay(250)
        }
    }
    Text(tr("Strong shaking. Are you OK?"), color = Color.White, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
    Text(digits(left), color = Color.White, fontSize = 88.sp, lineHeight = 92.sp, fontWeight = FontWeight.Black)
    Text(tr("This phone sends an SOS when the time is up."), color = Color.White, fontSize = 18.sp, textAlign = TextAlign.Center)
    Button({ QuakeService.imOk(context) }, Modifier.fillMaxWidth().height(110.dp), shape = RoundedCornerShape(20.dp), colors = ButtonDefaults.buttonColors(Color.White, Color.Black)) {
        Text(tr("I'm OK"), fontSize = 28.sp, fontWeight = FontWeight.Black)
    }
    Button({ QuakeService.sendNow(context) }, Modifier.fillMaxWidth().height(80.dp), shape = RoundedCornerShape(20.dp), colors = ButtonDefaults.buttonColors(Color.Black, Color.White)) {
        Text(tr("Send SOS now"), fontSize = 22.sp, fontWeight = FontWeight.Black)
    }
}

/** Permissions are far easier to grant on a calm day than under rubble, so the home page asks early. */
@Composable
private fun Readiness() {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(missingPermissions(context).isEmpty()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ready = missingPermissions(context).isEmpty() }
    val prepare = rememberPrepare { ready = missingPermissions(context).isEmpty() }
    if (ready) {
        Text(tr("✓ This phone is set up"), color = Green, fontWeight = FontWeight.Bold)
        val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (bluetooth?.isEnabled == true) Text(
            if (bluetooth.hasLongRange()) tr("It also has long-range Bluetooth, which reaches further between phones that both have it.")
            else tr("It has no long-range Bluetooth. The normal signal works with every phone."),
            color = Muted,
        )
    } else {
        OutlinedButton(prepare, Modifier.fillMaxWidth()) { Text(tr("Set up this phone now, before you need it")) }
    }
}

/** Phones kill apps to save battery. Each line disappears once its owner has allowed it. */
@Composable
private fun KeepRunning() {
    val context = LocalContext.current
    var round by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { round++ }
    val freely = remember(round) { KeepAlive.runsFreely(context) }
    val autostart = remember(round) { KeepAlive.autostart(context) }
    val xiaomi = remember { KeepAlive.xiaomiBatteryIntent(context) }
    val saver = remember(round) { SaverService.isOn }
    if (freely && autostart == true && saver) return
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
            Text(tr("Keep the SOS running for longer"), fontWeight = FontWeight.Bold)
            if (!freely) {
                Text(tr("Some phones stop apps to save battery, and that would end your SOS."), color = Muted)
                Button({ context.open(KeepAlive.freelyIntent(context)) }) { Text(tr("Let it run in the background")) }
            }
            if (autostart != true) {
                Text(tr("This phone also has an Autostart switch. Without it, SignalLink cannot come back after the phone stops it."), color = Amber)
                Button({ context.open(KeepAlive.autostartIntent()) }) { Text(tr("Turn on Autostart")) }
                if (xiaomi != null) OutlinedButton({ context.open(xiaomi) }) { Text(tr("Set battery to No restrictions")) }
                if (autostart == null) TextButton({ KeepAlive.confirmAutostart(context); round++ }) { Text(tr("I've turned it on")) }
            }
            if (!saver) {
                Text(tr("SignalLink can turn on the battery saver when your SOS starts. Turn on \"%s\" in the accessibility settings. If Android calls it a restricted setting, first allow it from the menu on SignalLink's App info page.", context.getString(R.string.saver_label)), color = Muted)
                OutlinedButton({ context.open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text(tr("Open accessibility settings")) }
            }
        }
    }
}

@Composable
private fun Updates() {
    val context = LocalContext.current
    val state by Updater.state.collectAsState()
    var automatic by remember { mutableStateOf(Updater.isAutomatic(context)) }
    var allowed by remember { mutableStateOf(Updater.canInstall(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = Updater.canInstall(context) }
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(tr("Update automatically"), Modifier.weight(1f).padding(end = 12.dp), fontWeight = FontWeight.Bold)
                Switch(automatic, { automatic = it; Updater.setAutomatic(context, it) })
            }
            Text(
                tr("Version %s.", Updater.version(context)) + " " +
                    if (automatic) tr("Checks GitHub once a day on Wi-Fi. Never updates during an SOS.") else tr("Updates are off. Everything else works as before."),
                color = Muted,
            )
            state.message?.let { Text(it) }
            val ready = state.ready
            when {
                state.busy -> Unit
                ready != null && Updater.sosActive(context) -> Text(tr("Version %s is ready. Stop your SOS before you update.", ready), color = Amber)
                ready != null -> Button({ Updater.install(context) }) { Text(tr("Install version %s", ready)) }
                else -> TextButton({ Updater.check(context) }) { Text(tr("Check now")) }
            }
            if (automatic && !allowed) TextButton({ context.open(Updater.permissionIntent(context)) }) { Text(tr("Let updates install by themselves")) }
        }
    }
}

// -------------------------------------------------------------------- SOS

@Composable
private fun SosScreen(onBack: () -> Unit) = Page {
    val context = LocalContext.current
    val state by SosService.state.collectAsState()
    val mesh by Mesh.get(context).state.collectAsState()
    var profile by remember { mutableStateOf(Profile.load(context)) }
    var confirmStop by remember { mutableStateOf(false) }
    val start = rememberPrepare { SosService.start(context) }
    val fix = rememberPrepare { if (state.active) SosService.start(context) }
    fun change(new: Profile) {
        profile = new
        new.save(context)
        if (state.active) SosService.start(context)
    }

    TextButton(onBack) { Text(tr("← Back")) }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Button(
            { if (state.active) confirmStop = true else start() },
            Modifier.size(200.dp), shape = CircleShape,
            colors = if (state.active) ButtonDefaults.buttonColors(Color.White, Red) else ButtonDefaults.buttonColors(Red, Color.White),
        ) { Text(if (state.active) tr("STOP") else "SOS", fontSize = 44.sp, fontWeight = FontWeight.Black) }
        Text(
            when {
                state.broadcasting -> tr("Your SOS is on the air")
                state.active -> tr("Your SOS is NOT being sent")
                else -> tr("Tap to start your SOS")
            },
            fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            color = when {
                state.broadcasting -> Green
                state.active -> Amber
                else -> Color.White
            },
        )
    }
    state.problem?.let { Problem(it, if (state.active) fix else null) }
    EmergencyCall()

    if (state.active && state.automatic) Card(colors = CardDefaults.cardColors(Color(0xFF451A1A))) {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(tr("Your phone started this SOS after strong shaking"), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ SosService.stop(context) }, colors = ButtonDefaults.buttonColors(Color.White, Color.Black)) { Text(tr("I'm OK, stop it")) }
                Button({ SosService.start(context) }, colors = ButtonDefaults.buttonColors(Red, Color.White)) { Text(tr("I need help")) }
            }
        }
    }

    if (state.active) {
        if (state.broadcasting) {
            if (mesh.echoAt != null) Card(colors = CardDefaults.cardColors(Color(0xFF14532D))) {
                Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(4.dp)) {
                    Text(tr("Another phone picked up your SOS"), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(tr("It is passing it on to phones further away. Keep your SOS on, and make noise when you hear people."))
                }
            }
            Text(
                tr("It keeps going with the screen off. Lock the phone to save battery.") +
                    if (mesh.echoAt == null && mesh.scanning) " " + tr("This screen will say so if another phone passes your SOS on.") else "",
                color = Muted,
            )
            if (state.longRange) Text(tr("Also going out on long range, for phones that can hear it."), color = Muted)
            when (mesh.wifi) {
                WifiState.READY -> Text(tr("Every 15 minutes it also calls out over Wi-Fi, which may reach further."), color = Muted)
                WifiState.OFF -> {
                    Text(tr("Turn on Wi-Fi if you can. You don't need a network: your SOS then also calls out over Wi-Fi every 15 minutes, which may reach further."), color = Amber)
                    OutlinedButton({ context.open(Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)) }) { Text(tr("Turn on Wi-Fi")) }
                }
                WifiState.UNSUPPORTED -> Unit
            }
            var round by remember { mutableStateOf(0) }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { round++ }
            if (remember(round) { SaverService.worthIt(context) }) {
                Text(tr("Turn on the battery saver, so your SOS lasts longer. Don't use an ultra or extreme mode: it can stop SignalLink."), color = Amber)
                OutlinedButton({ context.open(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }) { Text(tr("Turn on battery saver")) }
            }
            // Sending works without listening, so this is advice and not an alarm.
            if (mesh.problem?.let(::isLocationOff) == true) {
                Text(tr("Turn on Location if you can. Then this phone can tell you when another phone picks up your SOS, and rescuers can sound its siren."), color = Amber)
                OutlinedButton({ context.open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text(tr("Turn on location")) }
            }
        }
        if (state.rung) Text(tr("A rescuer nearby is making your phone sound. Knock or call out now."), color = Green, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        val location = state.location
        Text(
            if (location == null) tr("Location: still searching. Your SOS works without it: rescuers follow the signal.")
            else tr("Location: %s, within %s m", coordinates(location.latitude, location.longitude), location.accuracy.toInt()),
            color = Muted,
        )
        Button(
            { SosService.toggleSiren(context) }, Modifier.fillMaxWidth().height(60.dp),
            colors = ButtonDefaults.buttonColors(Amber, Color.Black),
        ) { Text(if (state.siren) tr("Turn siren off") else tr("Sound the siren"), fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        Text(tr("The siren uses a lot of battery. Turn it on when you hear people nearby.") + if (mesh.scanning) " " + tr("Rescuers in range can also turn it on for you.") else "", color = Muted)
        if (profile.flood.isNotEmpty()) FloodAdvice()
        if (profile.flood.isEmpty() || profile.trapped) Card(colors = CardDefaults.cardColors()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(6.dp)) {
                Text(tr("If you are trapped"), fontWeight = FontWeight.Bold)
                Text(tr("• Cover your nose and mouth with cloth."))
                Text(tr("• Move as little as you can, so you don't stir up dust."))
                Text(tr("• Knock on a pipe or wall. It carries further than your voice."))
                Text(tr("• Use a whistle if you have one. Shout only as a last resort."))
                Text(tr("• Do not light a match or lighter. There may be gas."))
            }
        }
    }

    Text(tr("Tell rescuers (optional)"), fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilterChip(profile.trapped, { change(profile.copy(trapped = !profile.trapped)) }, { Text(tr("Trapped"), Modifier.padding(8.dp)) })
        FilterChip(profile.injured, { change(profile.copy(injured = !profile.injured)) }, { Text(tr("Injured"), Modifier.padding(8.dp)) })
    }
    Text(tr("Flood or cyclone"), color = Muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Flood.entries.forEach {
            FilterChip(it in profile.flood, { change(profile.copy(flood = if (it in profile.flood) profile.flood - it else profile.flood + it)) }, { Text(it.label, Modifier.padding(8.dp)) })
        }
    }
    if (!state.active && profile.flood.isNotEmpty()) FloodAdvice()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(tr("People here"))
        OutlinedButton({ change(profile.copy(people = (profile.people - 1).coerceAtLeast(1))) }) { Text("−") }
        Text(digits(profile.people), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        OutlinedButton({ change(profile.copy(people = (profile.people + 1).coerceAtMost(254))) }) { Text("+") }
    }
    OutlinedTextField(
        profile.name, { change(profile.copy(name = Beacon.fitName(it.trimStart()))) },
        Modifier.fillMaxWidth(), label = { Text(tr("Short name")) }, singleLine = true,
        supportingText = { Text(tr("Anyone nearby can read this and your location while the SOS is on.")) },
    )
    OutlinedTextField(
        profile.medical, { change(profile.copy(medical = it.take(200))) },
        Modifier.fillMaxWidth(), label = { Text(tr("Medical card")) },
        placeholder = { Text(tr("Blood group, allergies, medicines, whom to call")) },
        supportingText = { Text(tr("Stays on this phone. During an SOS, helpers can read it on your lock screen.")) },
    )

    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text(tr("Stop your SOS?")) },
        text = { Text(tr("Rescuers will no longer be able to find this phone.")) },
        confirmButton = { TextButton({ confirmStop = false; SosService.stop(context) }) { Text(tr("Stop SOS"), color = Colors.error) } },
        dismissButton = { TextButton({ confirmStop = false }) { Text(tr("Keep it on")) } },
    )
}

/** From https://www.ready.gov/floods and https://www.ready.gov/hurricanes. */
@Composable
private fun FloodAdvice() = Card(colors = CardDefaults.cardColors()) {
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(6.dp)) {
        Text(tr("In a flood or cyclone"), fontWeight = FontWeight.Bold)
        Text(tr("• Go to the highest floor. Climb onto the roof only if you must, and signal for help there."))
        Text(tr("• Do not climb into a closed attic. Rising water can trap you there."))
        Text(tr("• Do not walk, swim or drive through flood water."))
        Text(tr("• Do not touch electrical things that are wet, or while you stand in water."))
        Text(tr("• In strong wind, stay in a cyclone shelter or an inner room."))
        Text(tr("• Keep this phone dry and above the water. Its signal hardly gets through water."))
    }
}

// -------------------------------------------------------------------- search

@Composable
private fun SearchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scanner = remember { RescueScanner.get(context) }
    val state by scanner.state.collectAsState()
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val prepare = rememberPrepare {}
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LifecycleStartEffect(Unit) {
        scanner.start()
        onStopOrDispose { scanner.stop() }
    }
    BackHandler(selected != null) { selected = null }

    val person = state.found.find { it.beacon.id == selected }
    if (person != null) {
        PersonScreen(person, state) { selected = null }
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                TextButton(onBack) { Text(tr("← Back")) }
                if (state.found.isNotEmpty()) TextButton({ context.shareList(state.found) }) { Text(tr("Share list")) }
            }
            Text(
                when (state.found.size) {
                    0 -> tr("Nobody found yet")
                    1 -> tr("1 phone found")
                    else -> tr("%s phones found", state.found.size)
                },
                fontSize = 26.sp, fontWeight = FontWeight.Black,
            )
            val mesh = state.mesh
            Text(if (mesh.scanning) if (mesh.longRange) tr("Listening, also on long range. Keep this screen open and walk slowly.") else tr("Listening. Keep this screen open and walk slowly.") else tr("Not listening"), color = if (mesh.scanning) Green else Amber)
            if (mesh.scanning) Text(
                mesh.quietBecause ?: if (mesh.passingOn > 0) tr("Also passing on %s SOS to phones further away.", mesh.passingOn) else tr("This phone also passes on any SOS it hears."),
                color = if (mesh.quietBecause == null) Muted else Amber,
            )
        }
        state.mesh.problem?.let { item { Problem(it, prepare) } }
        if (state.found.isEmpty()) item {
            Text(tr("An empty list does not mean nobody is here. Their phone may be off, out of range, or without SignalLink."), color = Muted)
        }
        items(state.found, key = { it.beacon.id }) { PersonCard(it, state.now) { selected = it.beacon.id } }
        item { Box(Modifier.height(20.dp)) }
    }
}

@Composable
private fun PersonCard(person: Found, now: Long, onClick: () -> Unit) = Card(onClick, Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(person.title(), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(heardAgo(person.secondsSince(now)), color = Muted)
        }
        person.needs()?.let { Text(it, color = Amber, fontWeight = FontWeight.Bold) }
        if (person.beacon.automatic) Text(BY_ITSELF, color = Muted)
        if (person.inRange(now)) StrengthBar(person, now) else Text(person.via(), color = Muted)
    }
}

@Composable
private fun PersonScreen(person: Found, state: RescueState, onBack: () -> Unit) = Page {
    val context = LocalContext.current
    val beacon = person.beacon
    val seconds = person.secondsSince(state.now)
    val inRange = person.inRange(state.now)
    val signal = person.signal
    TextButton(onBack) { Text(tr("← All phones")) }
    Text(person.title(), fontSize = 28.sp, fontWeight = FontWeight.Black)
    person.needs()?.let { Text(it, color = Amber, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
    if (beacon.automatic) Text(BY_ITSELF + " " + tr("Nobody has confirmed it."), color = Amber)

    Text(
        when {
            inRange -> signal!!.band.label
            person.hops > 0 || person.wifi -> tr("Too far away to hear directly")
            else -> tr("Signal lost. Go back to where you last had it.")
        },
        fontSize = 24.sp, fontWeight = FontWeight.Bold, color = if (inRange) Green else Amber,
    )
    if (inRange) {
        StrengthBar(person, state.now)
        Text(signal!!.trend.label + " (${signal.quick.toInt()} dBm)", fontSize = 20.sp)
        if (person.longRange) Text(tr("Only their long-range signal reaches you, so they may be further away than usual."), color = Amber)
        Text(tr("Walk a few steps, wait three seconds, and keep going the way that makes it stronger."), color = Muted)
        if (beacon.listening) {
            val ringing = state.mesh.ringing == beacon.id
            Button(
                { Mesh.get(context).ring(beacon.id) }, Modifier.fillMaxWidth().height(60.dp), enabled = !ringing,
                colors = ButtonDefaults.buttonColors(Amber, Color.Black),
            ) { Text(if (ringing) tr("Asking their phone…") else tr("Make their phone sound"), fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Text(
                if (ringing) tr("It can take 10 seconds. Ask everyone to be quiet, and listen for beeps, knocking or voices.")
                else tr("Works even if they cannot answer. Ask everyone to be quiet first."),
                color = Muted,
            )
        }
    } else {
        Text(person.via(), fontSize = 18.sp)
        Text(tr("Heard %s", heardAgo(seconds)), color = Muted)
        if (person.hops > 0 || person.wifi) Text(tr("Go towards the position below. The signal bar appears once you are in range."), color = Muted)
    }

    val latitude = beacon.latitude
    val longitude = beacon.longitude
    if (latitude != null && longitude != null) {
        Text(tr("Position they sent"), fontWeight = FontWeight.Bold)
        val accuracy = beacon.details?.accuracyMeters?.let { if (it == 254) tr("more than 250 m off is possible") else tr("within %s m", it) }
        val age = beacon.details?.fixAgeMinutes?.let { if (it == 254) tr("measured over 4 hours ago") else tr("measured %s min ago", it) }
        PlaceDetails(latitude, longitude, listOfNotNull(accuracy, age).joinToString(", "), state)
        Text(tr("Trust the signal strength over the map: GPS is often wrong inside buildings."), color = Muted)
    } else if (person.near != null && !inRange) {
        Text(tr("They could not send a position"), fontWeight = FontWeight.Bold)
        Text(tr("A phone that heard them was here, so they are probably within about %s m:", person.near.accuracyMeters))
        PlaceDetails(person.near.latitude, person.near.longitude, "", state)
    } else {
        Text(if (inRange) tr("They have not sent a position. Follow the signal strength.") else tr("They have not sent a position."), color = Muted)
    }
    beacon.details?.batteryPercent?.let {
        Text(tr("Their battery: %s%", it), color = if (it <= 15) Colors.error else Color.White, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PlaceDetails(latitude: Double, longitude: Double, note: String, state: RescueState) {
    val context = LocalContext.current
    Text(coordinates(latitude, longitude))
    if (note.isNotEmpty()) Text(note, color = Muted)
    state.myLocation?.let { me ->
        val result = FloatArray(2)
        android.location.Location.distanceBetween(me.latitude, me.longitude, latitude, longitude, result)
        Text(tr("About %s m %s of you, by GPS", result[0].toInt(), compass(result[1])))
    }
    Button({
        val point = String.format(Locale.US, "%.6f,%.6f", latitude, longitude)
        context.open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")))
    }, Modifier.fillMaxWidth()) { Text(tr("Open in a map app")) }
}

@Composable
private fun StrengthBar(person: Found, now: Long) {
    val level = person.signal?.takeIf { person.inRange(now) }?.level ?: 0f
    LinearProgressIndicator(
        { level },
        Modifier.fillMaxWidth().height(12.dp), color = Green, trackColor = Color(0xFF334155), drawStopIndicator = {},
    )
}

// -------------------------------------------------------------------- shared pieces

private val BY_ITSELF get() = tr("Their phone started this SOS by itself after strong shaking.")

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
    Arrangement.spacedBy(14.dp), content = content,
)

@Composable
private fun Problem(message: String, onFix: (() -> Unit)?) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF451A1A), RoundedCornerShape(12.dp)).padding(16.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Text(message, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isLocationOff(message)) {
                Button({ context.open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text(tr("Turn on location")) }
            } else {
                if (onFix != null) Button(onFix) { Text(tr("Fix this")) }
                // Android stops showing the permission question after two refusals; settings is then the only way.
                TextButton({
                    context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text(tr("App settings")) }
            }
        }
    }
}

/** Asks for missing permissions, then for Bluetooth, then runs [then] whatever the answers were. */
@SuppressLint("MissingPermission") // Bluetooth is only requested once its permission is granted
@Composable
private fun rememberPrepare(then: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val bluetooth = rememberLauncherForActivityResult(StartActivityForResult()) { then() }
    fun turnOnBluetooth() {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter != null && !adapter.isEnabled && hasBluetoothPermission(context)) {
            bluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else then()
    }
    val permissions = rememberLauncherForActivityResult(RequestMultiplePermissions()) { turnOnBluetooth() }
    return {
        val missing = missingPermissions(context)
        if (missing.isEmpty()) turnOnBluetooth() else permissions.launch(missing.toTypedArray())
    }
}

private fun missingPermissions(context: Context): List<String> = buildList {
    if (!hasBluetoothPermission(context)) {
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (!hasPreciseLocationPermission(context)) {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    // In the same group as Bluetooth, so Android asks only once.
    if (!hasWifiPermission(context) && Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) add(Manifest.permission.POST_NOTIFICATIONS)
}

private fun Context.open(intent: Intent) = try {
    startActivity(intent)
} catch (_: ActivityNotFoundException) {
    android.widget.Toast.makeText(this, tr("No app on this phone can open that."), android.widget.Toast.LENGTH_LONG).show()
}

private fun Context.shareList(found: List<Found>) {
    val now = android.os.SystemClock.elapsedRealtime()
    val text = found.joinToString("\n\n", prefix = tr("SignalLink: %s found", found.size) + "\n\n") { person ->
        val b = person.beacon
        listOfNotNull(
            person.title(), person.needs(),
            when {
                b.hasLocation -> coordinates(b.latitude!!, b.longitude!!) + (b.details?.accuracyMeters?.let { " (" + tr("within %s m", it) + ")" } ?: "")
                person.near != null -> tr("No position sent. Heard by a phone near %s", coordinates(person.near.latitude, person.near.longitude))
                else -> tr("No position sent")
            },
            person.via().takeIf { person.hops > 0 || person.wifi },
            b.details?.batteryPercent?.let { tr("Battery %s%", it) },
            tr("Heard %s", heardAgo(person.secondsSince(now))),
        ).joinToString("\n")
    }
    open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
}

private fun Found.title() = beacon.details?.name?.ifEmpty { null } ?: tr("Phone %s", String.format(Locale.US, "%04X", beacon.id and 0xFFFF))

private fun Found.needs(): String? = listOfNotNull(
    tr("Trapped").takeIf { beacon.trapped },
    tr("Injured").takeIf { beacon.injured },
    *beacon.details?.flood.orEmpty().sorted().map { it.label }.toTypedArray(),
    beacon.details?.people?.takeIf { it > 1 }?.let { tr("%s people", it) },
).joinToString(" · ").ifEmpty { null }

private fun Found.via() = when (hops) {
    0 -> if (wifi) tr("Their phone called out over Wi-Fi") else tr("Signal lost")
    1 -> tr("Passed on by 1 phone")
    Relay.MAX_HOPS -> tr("Passed on by %s phones or more", hops)
    else -> tr("Passed on by %s phones", hops)
}

private fun heardAgo(seconds: Long) = when {
    seconds < 5 -> tr("now")
    seconds < 60 -> tr("%s s ago", seconds)
    seconds < 3600 -> tr("%s min ago", seconds / 60)
    else -> tr("%s h ago", seconds / 3600)
}

private fun coordinates(latitude: Double, longitude: Double) = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
