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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
            MaterialTheme(colorScheme = Colors) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        SosService.resumeIfInterrupted(this)
        HelperService.resumeIfWanted(this)
    }
}

@Composable
private fun App() {
    val active = SosService.state.collectAsState().value.active
    var screen by rememberSaveable { mutableStateOf(if (active) Screen.SOS else Screen.HOME) }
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
    Text("SignalLink SOS", fontSize = 30.sp, fontWeight = FontWeight.Black)
    Text("Finds people by Bluetooth. No internet or phone signal needed.", color = Muted)
    BigChoice(if (sosActive) "Your SOS is on" else "I need help", if (sosActive) "Tap to see or stop it" else "Send an SOS to every rescuer nearby", Red, Color.White, onSos)
    BigChoice("I am searching", "Find phones that are sending an SOS", Green, Color(0xFF052E16), onSearch)
    HelperSwitch()
    Readiness()
    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
            Text("Know the limits", fontWeight = FontWeight.Bold)
            Text(
                "Bluetooth usually reaches 10 to 50 metres, and less through concrete. An SOS travels " +
                    "further only where other phones with SignalLink pass it on. If you have any phone " +
                    "signal, call for help first.",
                color = Muted,
            )
            val context = LocalContext.current
            TextButton({ context.open(Intent(Intent.ACTION_DIAL)) }) { Text("Open the phone dialler") }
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
                Text("Help SOS messages travel further", Modifier.weight(1f).padding(end = 12.dp), fontWeight = FontWeight.Bold)
                Switch(on, { if (it) turnOn() else HelperService.set(context, false) })
            }
            val problem = mesh.problem ?: mesh.quietBecause
            Text(
                when {
                    !on -> "Your phone listens in the background and repeats any SOS it hears. Uses some battery."
                    problem != null -> problem
                    mesh.passingOn > 0 -> "Passing on ${mesh.passingOn} SOS now. Tap I am searching to see who."
                    else -> "On. No SOS heard yet."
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

/** Permissions are far easier to grant on a calm day than under rubble, so the home page asks early. */
@Composable
private fun Readiness() {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(missingPermissions(context).isEmpty()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ready = missingPermissions(context).isEmpty() }
    val prepare = rememberPrepare { ready = missingPermissions(context).isEmpty() }
    if (ready) {
        Text("✓ This phone is set up", color = Green, fontWeight = FontWeight.Bold)
    } else {
        OutlinedButton(prepare, Modifier.fillMaxWidth()) { Text("Set up this phone now, before you need it") }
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

    TextButton(onBack) { Text("← Back") }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Button(
            { if (state.active) confirmStop = true else start() },
            Modifier.size(200.dp), shape = CircleShape,
            colors = if (state.active) ButtonDefaults.buttonColors(Color.White, Red) else ButtonDefaults.buttonColors(Red, Color.White),
        ) { Text(if (state.active) "STOP" else "SOS", fontSize = 44.sp, fontWeight = FontWeight.Black) }
        Text(
            when {
                state.broadcasting -> "Your SOS is on the air"
                state.active -> "Your SOS is NOT being sent"
                else -> "Tap to start your SOS"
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

    if (state.active) {
        if (state.broadcasting) {
            if (mesh.echoAt != null) Card(colors = CardDefaults.cardColors(Color(0xFF14532D))) {
                Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(4.dp)) {
                    Text("Another phone picked up your SOS", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("It is passing it on to phones further away. Keep your SOS on, and make noise when you hear people.")
                }
            }
            Text(
                "It keeps going with the screen off. Lock the phone to save battery." +
                    if (mesh.echoAt == null && mesh.scanning) " This screen will say so if another phone passes your SOS on." else "",
                color = Muted,
            )
            // Sending works without listening, so this is advice and not an alarm.
            if (mesh.problem?.startsWith("Location is off") == true) {
                Text("Turn on Location if you can. Then this phone can tell you when another phone picks up your SOS, and rescuers can sound its siren.", color = Amber)
                OutlinedButton({ context.open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Turn on location") }
            }
        }
        if (state.rung) Text("A rescuer nearby is making your phone sound. Knock or call out now.", color = Green, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        val location = state.location
        Text(
            if (location == null) "Location: still searching. Your SOS works without it: rescuers follow the signal."
            else "Location: ${coordinates(location.latitude, location.longitude)}, within ${location.accuracy.toInt()} m",
            color = Muted,
        )
        Button(
            { SosService.toggleSiren(context) }, Modifier.fillMaxWidth().height(60.dp),
            colors = ButtonDefaults.buttonColors(Amber, Color.Black),
        ) { Text(if (state.siren) "Turn siren off" else "Sound the siren", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        Text("The siren uses a lot of battery. Turn it on when you hear people nearby." + if (mesh.scanning) " Rescuers in range can also turn it on for you." else "", color = Muted)
        Card(colors = CardDefaults.cardColors()) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(6.dp)) {
                Text("If you are trapped", fontWeight = FontWeight.Bold)
                Text("• Cover your nose and mouth with cloth.")
                Text("• Move as little as you can, so you don't stir up dust.")
                Text("• Knock on a pipe or wall. It carries further than your voice.")
                Text("• Use a whistle if you have one. Shout only as a last resort.")
                Text("• Do not light a match or lighter. There may be gas.")
            }
        }
    }

    Text("Tell rescuers (optional)", fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilterChip(profile.trapped, { change(profile.copy(trapped = !profile.trapped)) }, { Text("Trapped", Modifier.padding(8.dp)) })
        FilterChip(profile.injured, { change(profile.copy(injured = !profile.injured)) }, { Text("Injured", Modifier.padding(8.dp)) })
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("People here")
        OutlinedButton({ change(profile.copy(people = (profile.people - 1).coerceAtLeast(1))) }) { Text("−") }
        Text("${profile.people}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        OutlinedButton({ change(profile.copy(people = (profile.people + 1).coerceAtMost(254))) }) { Text("+") }
    }
    OutlinedTextField(
        profile.name, { change(profile.copy(name = Beacon.fitName(it.trimStart()))) },
        Modifier.fillMaxWidth(), label = { Text("Short name") }, singleLine = true,
        supportingText = { Text("Anyone nearby can read this and your location while the SOS is on.") },
    )

    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text("Stop your SOS?") },
        text = { Text("Rescuers will no longer be able to find this phone.") },
        confirmButton = { TextButton({ confirmStop = false; SosService.stop(context) }) { Text("Stop SOS", color = Colors.error) } },
        dismissButton = { TextButton({ confirmStop = false }) { Text("Keep it on") } },
    )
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
                TextButton(onBack) { Text("← Back") }
                if (state.found.isNotEmpty()) TextButton({ context.shareList(state.found) }) { Text("Share list") }
            }
            Text(
                when (state.found.size) {
                    0 -> "Nobody found yet"
                    1 -> "1 phone found"
                    else -> "${state.found.size} phones found"
                },
                fontSize = 26.sp, fontWeight = FontWeight.Black,
            )
            val mesh = state.mesh
            Text(if (mesh.scanning) "Listening. Keep this screen open and walk slowly." else "Not listening", color = if (mesh.scanning) Green else Amber)
            if (mesh.scanning) Text(
                mesh.quietBecause ?: if (mesh.passingOn > 0) "Also passing on ${mesh.passingOn} SOS to phones further away." else "This phone also passes on any SOS it hears.",
                color = if (mesh.quietBecause == null) Muted else Amber,
            )
        }
        state.mesh.problem?.let { item { Problem(it, prepare) } }
        if (state.found.isEmpty()) item {
            Text("An empty list does not mean nobody is here. Their phone may be off, out of range, or without SignalLink.", color = Muted)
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
    TextButton(onBack) { Text("← All phones") }
    Text(person.title(), fontSize = 28.sp, fontWeight = FontWeight.Black)
    person.needs()?.let { Text(it, color = Amber, fontSize = 18.sp, fontWeight = FontWeight.Bold) }

    Text(
        when {
            inRange -> signal!!.band.label
            person.hops > 0 -> "Too far away to hear directly"
            else -> "Signal lost. Go back to where you last had it."
        },
        fontSize = 24.sp, fontWeight = FontWeight.Bold, color = if (inRange) Green else Amber,
    )
    if (inRange) {
        StrengthBar(person, state.now)
        Text("${signal!!.trend.label} (${signal.quick.toInt()} dBm)", fontSize = 20.sp)
        Text("Walk a few steps, wait three seconds, and keep going the way that makes it stronger.", color = Muted)
        if (beacon.listening) {
            val ringing = state.mesh.ringing == beacon.id
            Button(
                { Mesh.get(context).ring(beacon.id) }, Modifier.fillMaxWidth().height(60.dp), enabled = !ringing,
                colors = ButtonDefaults.buttonColors(Amber, Color.Black),
            ) { Text(if (ringing) "Asking their phone…" else "Make their phone sound", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Text(
                if (ringing) "It can take 10 seconds. Ask everyone to be quiet, and listen for beeps, knocking or voices."
                else "Works even if they cannot answer. Ask everyone to be quiet first.",
                color = Muted,
            )
        }
    } else {
        Text(person.via(), fontSize = 18.sp)
        Text("Heard ${heardAgo(seconds)}", color = Muted)
        if (person.hops > 0) Text("Go towards the position below. The signal bar appears once you are in range.", color = Muted)
    }

    val latitude = beacon.latitude
    val longitude = beacon.longitude
    if (latitude != null && longitude != null) {
        Text("Position they sent", fontWeight = FontWeight.Bold)
        val accuracy = beacon.details?.accuracyMeters?.let { if (it == 254) "more than 250 m off is possible" else "within $it m" }
        val age = beacon.details?.fixAgeMinutes?.let { "measured ${if (it == 254) "over 4 hours" else "$it min"} ago" }
        PlaceDetails(latitude, longitude, listOfNotNull(accuracy, age).joinToString(", "), state)
        Text("Trust the signal strength over the map: GPS is often wrong inside buildings.", color = Muted)
    } else if (person.near != null && !inRange) {
        Text("They could not send a position", fontWeight = FontWeight.Bold)
        Text("A phone that heard them was here, so they are probably within about ${person.near.accuracyMeters} m:")
        PlaceDetails(person.near.latitude, person.near.longitude, "", state)
    } else {
        Text(if (inRange) "They have not sent a position. Follow the signal strength." else "They have not sent a position.", color = Muted)
    }
    beacon.details?.batteryPercent?.let {
        Text("Their battery: $it%", color = if (it <= 15) Colors.error else Color.White, fontWeight = FontWeight.Bold)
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
        Text("About ${result[0].toInt()} m ${compass(result[1])} of you, by GPS")
    }
    Button({
        val point = String.format(Locale.US, "%.6f,%.6f", latitude, longitude)
        context.open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")))
    }, Modifier.fillMaxWidth()) { Text("Open in a map app") }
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
            if (message.startsWith("Location is off")) {
                Button({ context.open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Turn on location") }
            } else {
                if (onFix != null) Button(onFix) { Text("Fix this") }
                // Android stops showing the permission question after two refusals; settings is then the only way.
                TextButton({
                    context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text("App settings") }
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
    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) add(Manifest.permission.POST_NOTIFICATIONS)
}

private fun Context.open(intent: Intent) = try {
    startActivity(intent)
} catch (_: ActivityNotFoundException) {
    android.widget.Toast.makeText(this, "No app on this phone can open that.", android.widget.Toast.LENGTH_LONG).show()
}

private fun Context.shareList(found: List<Found>) {
    val now = android.os.SystemClock.elapsedRealtime()
    val text = found.joinToString("\n\n", prefix = "SignalLink: ${found.size} found\n\n") { person ->
        val b = person.beacon
        listOfNotNull(
            person.title(), person.needs(),
            when {
                b.hasLocation -> coordinates(b.latitude!!, b.longitude!!) + (b.details?.accuracyMeters?.let { " (within $it m)" } ?: "")
                person.near != null -> "No position sent. Heard by a phone near " + coordinates(person.near.latitude, person.near.longitude)
                else -> "No position sent"
            },
            person.via().takeIf { person.hops > 0 },
            b.details?.batteryPercent?.let { "Battery $it%" },
            "Heard ${heardAgo(person.secondsSince(now))}",
        ).joinToString("\n")
    }
    open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
}

private fun Found.title() = beacon.details?.name?.ifEmpty { null } ?: String.format(Locale.US, "Phone %04X", beacon.id and 0xFFFF)

private fun Found.needs(): String? = listOfNotNull(
    "Trapped".takeIf { beacon.trapped },
    "Injured".takeIf { beacon.injured },
    beacon.details?.people?.takeIf { it > 1 }?.let { "$it people" },
).joinToString(" · ").ifEmpty { null }

private fun Found.via() = when (hops) {
    0 -> "Signal lost"
    1 -> "Passed on by 1 phone"
    Relay.MAX_HOPS -> "Passed on by $hops phones or more"
    else -> "Passed on by $hops phones"
}

private fun heardAgo(seconds: Long) = when {
    seconds < 5 -> "now"
    seconds < 60 -> "$seconds s ago"
    seconds < 3600 -> "${seconds / 60} min ago"
    else -> "${seconds / 3600} h ago"
}

private fun coordinates(latitude: Double, longitude: Double) = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
