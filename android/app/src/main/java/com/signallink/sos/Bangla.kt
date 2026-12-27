package com.signallink.sos

import android.app.Application
import android.content.Context
import android.telephony.TelephonyManager
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.TimeZone

/** Services show texts too, so the language has to be known before anything else runs. */
class SignalLinkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.load(this)
    }
}

/** English or Bangla. Starts with the phone's own language, and a button on the home screen changes it. */
object Lang {
    private val mutable = MutableStateFlow(false)
    val bangla: StateFlow<Boolean> = mutable.asStateFlow()

    fun load(context: Context) {
        mutable.value = prefs(context).getBoolean("bangla", Locale.getDefault().language == "bn")
    }

    fun set(context: Context, on: Boolean) {
        prefs(context).edit { putBoolean("bangla", on) }
        mutable.value = on
        // Notifications that are already showing should change with it.
        if (SosService.state.value.active) SosService.refresh(context)
        if (HelperService.active.value) HelperService.set(context, true)
        if (QuakeService.active.value) QuakeService.set(context, true)
    }

    internal fun useForTest(on: Boolean) { mutable.value = on }
}

/** [english] in the chosen language, with each %s replaced by the next of [args]. */
fun tr(english: String, vararg args: Any?): String {
    val parts = (if (Lang.bangla.value) BANGLA[english] ?: english else english).split("%s")
    return buildString {
        parts.forEachIndexed { i, part ->
            if (i > 0) args[i - 1].let { append(if (it is Number) digits(it) else it) }
            append(part)
        }
    }
}

/** Numbers people read out. Coordinates keep ordinary digits, so that they can be typed into any map. */
fun digits(number: Number): String =
    if (Lang.bangla.value) number.toString().map { if (it in '0'..'9') '০' + (it - '0') else it }.joinToString("") else number.toString()

private const val LOCATION_OFF = "Location is off. Android hides nearby signals until you turn it on."
internal fun isLocationOff(message: String) = message == LOCATION_OFF || message == BANGLA[LOCATION_OFF]

/** 999 means something else, or nothing, in most other countries. */
fun inBangladesh(context: Context): Boolean {
    val phone = context.getSystemService(TelephonyManager::class.java)
    val country = phone?.networkCountryIso.orEmpty().ifEmpty { phone?.simCountryIso.orEmpty() }
    return if (country.isEmpty()) TimeZone.getDefault().id == "Asia/Dhaka" else country.equals("bd", ignoreCase = true)
}

internal val BANGLA: Map<String, String> = mapOf(
    "Listening. No SOS nearby." to "শুনছে। কাছে কোনো SOS নেই।",
    "Passing on 1 SOS. Open the app to see it." to "১টি SOS পৌঁছে দিচ্ছে। দেখতে অ্যাপ খুলুন।",
    "Passing on %s SOS messages. Open the app to see them." to "%sটি SOS পৌঁছে দিচ্ছে। দেখতে অ্যাপ খুলুন।",
    "Helping others" to "অন্যদের সাহায্য",
    "Helping SOS messages travel further" to "SOS আরও দূরে পৌঁছাতে সাহায্য করছে",
    "Finds people by Bluetooth. No internet or phone signal needed." to "ব্লুটুথ দিয়ে মানুষ খুঁজে পায়। ইন্টারনেট বা মোবাইল নেটওয়ার্ক লাগে না।",
    "Your SOS is on" to "আপনার SOS চালু আছে",
    "I need help" to "আমার সাহায্য দরকার",
    "Tap to see or stop it" to "দেখতে বা বন্ধ করতে চাপ দিন",
    "Send an SOS to every rescuer nearby" to "কাছের সব উদ্ধারকারীকে SOS পাঠান",
    "I am searching" to "আমি খুঁজছি",
    "Find phones that are sending an SOS" to "যেসব ফোন SOS পাঠাচ্ছে সেগুলো খুঁজুন",
    "Know the limits" to "সীমাবদ্ধতা জেনে রাখুন",
    "Bluetooth usually reaches 10 to 50 metres, and less through concrete. An SOS travels further only where other phones with SignalLink pass it on. If you have any phone signal, call for help first." to "ব্লুটুথ সাধারণত ১০ থেকে ৫০ মিটার যায়, কংক্রিটের ভেতর দিয়ে আরও কম। SignalLink আছে এমন অন্য ফোন পৌঁছে দিলেই কেবল SOS আরও দূরে যায়। মোবাইল নেটওয়ার্ক থাকলে আগে ফোন করে সাহায্য চান।",
    "Open the phone dialler" to "ফোন করার অ্যাপ খুলুন",
    "Call 999" to "৯৯৯ নম্বরে ফোন করুন",
    "Police, fire and ambulance. Free, but needs phone signal." to "পুলিশ, ফায়ার সার্ভিস ও অ্যাম্বুলেন্স। ফোন করতে টাকা লাগে না, তবে নেটওয়ার্ক লাগে।",
    "Help SOS messages travel further" to "SOS আরও দূরে পৌঁছাতে সাহায্য করুন",
    "Your phone listens in the background and repeats any SOS it hears. Uses some battery." to "আপনার ফোন পেছনে চালু থেকে SOS শোনে এবং তা আবার ছড়িয়ে দেয়। কিছুটা ব্যাটারি খরচ হয়।",
    "Passing on %s SOS now. Tap I am searching to see who." to "এখন %sটি SOS পৌঁছে দিচ্ছে। কার, তা দেখতে \"আমি খুঁজছি\" চাপুন।",
    "On. No SOS heard yet." to "চালু আছে। এখনো কোনো SOS শোনা যায়নি।",
    "SOS by itself after an earthquake" to "ভূমিকম্পের পর নিজে থেকে SOS",
    "On, while this phone lies still. It cannot tell shaking from walking while you carry it. Keep Bluetooth on." to "চালু আছে, যখন ফোনটি স্থির পড়ে থাকে। সঙ্গে নিয়ে হাঁটলে ভূমিকম্প আলাদা করে বুঝতে পারে না। ব্লুটুথ চালু রাখুন।",
    "If this phone lies still and feels strong shaking, it sounds for a minute and then sends an SOS, unless you stop it. Uses some battery." to "স্থির পড়ে থাকা অবস্থায় জোরে কাঁপলে ফোনটি এক মিনিট শব্দ করে, তারপর SOS পাঠায়, যদি আপনি না থামান। কিছুটা ব্যাটারি খরচ হয়।",
    "Strong shaking. Are you OK?" to "জোরে কাঁপুনি হয়েছে। আপনি ঠিক আছেন?",
    "This phone sends an SOS when the time is up." to "সময় শেষ হলে এই ফোন SOS পাঠাবে।",
    "I'm OK" to "আমি ঠিক আছি",
    "Send SOS now" to "এখনই SOS পাঠান",
    "✓ This phone is set up" to "✓ এই ফোন প্রস্তুত",
    "It also has long-range Bluetooth, which reaches further between phones that both have it." to "এতে লং-রেঞ্জ ব্লুটুথও আছে। দুই ফোনেই থাকলে তা আরও দূরে পৌঁছায়।",
    "It has no long-range Bluetooth. The normal signal works with every phone." to "এতে লং-রেঞ্জ ব্লুটুথ নেই। সাধারণ সংকেত সব ফোনেই কাজ করে।",
    "Set up this phone now, before you need it" to "দরকার হওয়ার আগেই ফোনটি প্রস্তুত করুন",
    "Keep the SOS running for longer" to "SOS বেশি সময় চালু রাখুন",
    "Some phones stop apps to save battery, and that would end your SOS." to "কিছু ফোন ব্যাটারি বাঁচাতে অ্যাপ বন্ধ করে দেয়। তাতে আপনার SOS থেমে যাবে।",
    "Let it run in the background" to "পেছনে চলতে দিন",
    "This phone also has an Autostart switch. Without it, SignalLink cannot come back after the phone stops it." to "এই ফোনে Autostart নামে একটি সুইচও আছে। এটি চালু না থাকলে ফোন SignalLink বন্ধ করার পর তা আর নিজে চালু হতে পারে না।",
    "Turn on Autostart" to "Autostart চালু করুন",
    "Set battery to No restrictions" to "ব্যাটারি \"No restrictions\" করুন",
    "I've turned it on" to "আমি চালু করেছি",
    "SignalLink can turn on the battery saver when your SOS starts. Turn on \"%s\" in the accessibility settings. If Android calls it a restricted setting, first allow it from the menu on SignalLink's App info page." to "SOS শুরু হলে SignalLink নিজেই ব্যাটারি সেভার চালু করতে পারে। অ্যাক্সেসিবিলিটি সেটিংসে \"%s\" চালু করুন। Android এটিকে \"restricted setting\" বললে, আগে SignalLink-এর App info পাতার মেনু থেকে অনুমতি দিন।",
    "Open accessibility settings" to "অ্যাক্সেসিবিলিটি সেটিংস খুলুন",
    "Update automatically" to "নিজে থেকে আপডেট",
    "Version %s." to "সংস্করণ %s।",
    "Checks GitHub once a day on Wi-Fi. Never updates during an SOS." to "Wi-Fi থাকলে দিনে একবার GitHub-এ দেখে। SOS চলার সময় কখনো আপডেট করে না।",
    "Updates are off. Everything else works as before." to "আপডেট বন্ধ। বাকি সব আগের মতোই চলবে।",
    "Version %s is ready. Stop your SOS before you update." to "সংস্করণ %s প্রস্তুত। আপডেট করার আগে আপনার SOS বন্ধ করুন।",
    "Install version %s" to "সংস্করণ %s ইনস্টল করুন",
    "Check now" to "এখন দেখুন",
    "Let updates install by themselves" to "আপডেট নিজে থেকে ইনস্টল হতে দিন",
    "← Back" to "← ফিরে যান",
    "STOP" to "থামান",
    "Your SOS is on the air" to "আপনার SOS যাচ্ছে",
    "Your SOS is NOT being sent" to "আপনার SOS যাচ্ছে না",
    "Tap to start your SOS" to "SOS শুরু করতে চাপ দিন",
    "Your phone started this SOS after strong shaking" to "জোরে কাঁপুনির পর আপনার ফোন নিজে এই SOS শুরু করেছে",
    "I'm OK, stop it" to "আমি ঠিক আছি, থামান",
    "Another phone picked up your SOS" to "আরেকটি ফোন আপনার SOS পেয়েছে",
    "It is passing it on to phones further away. Keep your SOS on, and make noise when you hear people." to "ফোনটি তা আরও দূরের ফোনে পৌঁছে দিচ্ছে। SOS চালু রাখুন, আর মানুষের শব্দ পেলে আওয়াজ করুন।",
    "It keeps going with the screen off. Lock the phone to save battery." to "স্ক্রিন বন্ধ থাকলেও SOS চলবে। ব্যাটারি বাঁচাতে ফোন লক করুন।",
    "This screen will say so if another phone passes your SOS on." to "অন্য ফোন আপনার SOS পৌঁছে দিলে তা এখানে দেখা যাবে।",
    "Also going out on long range, for phones that can hear it." to "লং-রেঞ্জেও যাচ্ছে, যেসব ফোন তা শুনতে পারে তাদের জন্য।",
    "Every 15 minutes it also calls out over Wi-Fi, which may reach further." to "প্রতি ১৫ মিনিটে Wi-Fi দিয়েও ডাকে, যা আরও দূরে পৌঁছাতে পারে।",
    "Turn on Wi-Fi if you can. You don't need a network: your SOS then also calls out over Wi-Fi every 15 minutes, which may reach further." to "পারলে Wi-Fi চালু করুন। কোনো নেটওয়ার্ক লাগবে না: তখন SOS প্রতি ১৫ মিনিটে Wi-Fi দিয়েও ডাকবে, যা আরও দূরে পৌঁছাতে পারে।",
    "Turn on Wi-Fi" to "Wi-Fi চালু করুন",
    "Turn on the battery saver, so your SOS lasts longer. Don't use an ultra or extreme mode: it can stop SignalLink." to "ব্যাটারি সেভার চালু করুন, তাতে SOS বেশি সময় চলবে। \"ultra\" বা \"extreme\" মোড ব্যবহার করবেন না: তা SignalLink বন্ধ করে দিতে পারে।",
    "Turn on battery saver" to "ব্যাটারি সেভার চালু করুন",
    "Turn on Location if you can. Then this phone can tell you when another phone picks up your SOS, and rescuers can sound its siren." to "পারলে লোকেশন চালু করুন। তাহলে অন্য ফোন আপনার SOS পেলে এই ফোন তা জানাতে পারবে, আর উদ্ধারকারীরা এর সাইরেন বাজাতে পারবেন।",
    "Turn on location" to "লোকেশন চালু করুন",
    "A rescuer nearby is making your phone sound. Knock or call out now." to "কাছের একজন উদ্ধারকারী আপনার ফোন বাজাচ্ছেন। এখনই টোকা দিন বা ডাক দিন।",
    "Location: still searching. Your SOS works without it: rescuers follow the signal." to "অবস্থান: এখনো খুঁজছে। এটি ছাড়াও SOS কাজ করে: উদ্ধারকারীরা সংকেত ধরে এগোন।",
    "Location: %s, within %s m" to "অবস্থান: %s, %s মিটারের মধ্যে",
    "Turn siren off" to "সাইরেন বন্ধ করুন",
    "Sound the siren" to "সাইরেন বাজান",
    "The siren uses a lot of battery. Turn it on when you hear people nearby." to "সাইরেনে অনেক ব্যাটারি খরচ হয়। কাছে মানুষের শব্দ পেলে চালু করুন।",
    "Rescuers in range can also turn it on for you." to "কাছে থাকা উদ্ধারকারীরাও এটি চালু করতে পারেন।",
    "If you are trapped" to "আটকা পড়লে",
    "• Cover your nose and mouth with cloth." to "• কাপড় দিয়ে নাক ও মুখ ঢাকুন।",
    "• Move as little as you can, so you don't stir up dust." to "• যতটা সম্ভব কম নড়ুন, যাতে ধুলা না ওড়ে।",
    "• Knock on a pipe or wall. It carries further than your voice." to "• পাইপ বা দেয়ালে টোকা দিন। গলার আওয়াজের চেয়ে তা দূরে যায়।",
    "• Use a whistle if you have one. Shout only as a last resort." to "• বাঁশি থাকলে বাজান। আর কোনো উপায় না থাকলে তবেই চিৎকার করুন।",
    "• Do not light a match or lighter. There may be gas." to "• দেশলাই বা লাইটার জ্বালাবেন না। গ্যাস থাকতে পারে।",
    "Tell rescuers (optional)" to "উদ্ধারকারীদের জানান (না দিলেও চলবে)",
    "Trapped" to "আটকা পড়েছি",
    "Injured" to "আহত",
    "Flood or cyclone" to "বন্যা বা ঘূর্ণিঝড়",
    "On a roof" to "ছাদে বা চালে আছি",
    "Water is rising" to "পানি বাড়ছে",
    "In the water" to "পানির মধ্যে আছি",
    "People here" to "এখানে কতজন",
    "Short name" to "ছোট নাম",
    "Anyone nearby can read this and your location while the SOS is on." to "SOS চালু থাকলে কাছের যে কেউ এটি ও আপনার অবস্থান দেখতে পারে।",
    "Medical card" to "চিকিৎসা কার্ড",
    "Blood group, allergies, medicines, whom to call" to "রক্তের গ্রুপ, অ্যালার্জি, ওষুধ, কাকে ফোন করতে হবে",
    "Stays on this phone. During an SOS, helpers can read it on your lock screen." to "এই ফোনেই থাকে। SOS চলার সময় সাহায্যকারীরা লক স্ক্রিনে এটি পড়তে পারেন।",
    "Stop your SOS?" to "SOS বন্ধ করবেন?",
    "Rescuers will no longer be able to find this phone." to "উদ্ধারকারীরা আর এই ফোন খুঁজে পাবেন না।",
    "Stop SOS" to "SOS বন্ধ করুন",
    "Keep it on" to "চালু রাখুন",
    "In a flood or cyclone" to "বন্যা বা ঘূর্ণিঝড়ে",
    "• Go to the highest floor. Climb onto the roof only if you must, and signal for help there." to "• সবচেয়ে উঁচু তলায় যান। একেবারে দরকার হলে তবেই ছাদে বা চালে উঠুন, আর সেখান থেকে সাহায্যের জন্য ইশারা করুন।",
    "• Do not climb into a closed attic. Rising water can trap you there." to "• চারদিক বন্ধ চিলেকোঠা বা মাচায় উঠবেন না। পানি বাড়লে সেখানে আটকা পড়তে পারেন।",
    "• Do not walk, swim or drive through flood water." to "• বন্যার পানিতে হাঁটবেন না, সাঁতার কাটবেন না, গাড়ি চালাবেন না।",
    "• Do not touch electrical things that are wet, or while you stand in water." to "• ভেজা বৈদ্যুতিক জিনিস ছোঁবেন না। পানিতে দাঁড়িয়ে কোনো বৈদ্যুতিক জিনিসই ছোঁবেন না।",
    "• In strong wind, stay in a cyclone shelter or an inner room." to "• জোর বাতাসে আশ্রয়কেন্দ্রে বা ভেতরের কোনো ঘরে থাকুন।",
    "• Keep this phone dry and above the water. Its signal hardly gets through water." to "• ফোনটি শুকনো ও পানির উপরে রাখুন। এর সংকেত পানির ভেতর দিয়ে প্রায় যায় না।",
    "Share list" to "তালিকা পাঠান",
    "Nobody found yet" to "এখনো কাউকে পাওয়া যায়নি",
    "1 phone found" to "১টি ফোন পাওয়া গেছে",
    "%s phones found" to "%sটি ফোন পাওয়া গেছে",
    "Listening, also on long range. Keep this screen open and walk slowly." to "শুনছে, লং-রেঞ্জেও। এই স্ক্রিন খোলা রেখে ধীরে হাঁটুন।",
    "Listening. Keep this screen open and walk slowly." to "শুনছে। এই স্ক্রিন খোলা রেখে ধীরে হাঁটুন।",
    "Not listening" to "শুনছে না",
    "Also passing on %s SOS to phones further away." to "আরও দূরের ফোনে %sটি SOS পৌঁছেও দিচ্ছে।",
    "This phone also passes on any SOS it hears." to "এই ফোন যে SOS শোনে তা আবার ছড়িয়েও দেয়।",
    "An empty list does not mean nobody is here. Their phone may be off, out of range, or without SignalLink." to "তালিকা খালি মানে এখানে কেউ নেই, তা নয়। তাঁদের ফোন বন্ধ বা দূরে থাকতে পারে, কিংবা SignalLink না-ও থাকতে পারে।",
    "← All phones" to "← সব ফোন",
    "Nobody has confirmed it." to "কেউ তা নিশ্চিত করেনি।",
    "Too far away to hear directly" to "সরাসরি শোনার জন্য বেশি দূরে",
    "Signal lost. Go back to where you last had it." to "সংকেত হারিয়ে গেছে। শেষ যেখানে পেয়েছিলেন সেখানে ফিরে যান।",
    "Only their long-range signal reaches you, so they may be further away than usual." to "শুধু তাঁর লং-রেঞ্জ সংকেত পাচ্ছেন, তাই তিনি সাধারণের চেয়ে দূরে থাকতে পারেন।",
    "Walk a few steps, wait three seconds, and keep going the way that makes it stronger." to "কয়েক পা হাঁটুন, তিন সেকেন্ড থামুন, আর যেদিকে সংকেত বাড়ে সেদিকে যান।",
    "Asking their phone…" to "তাঁর ফোনকে বলা হচ্ছে…",
    "Make their phone sound" to "তাঁর ফোন বাজান",
    "It can take 10 seconds. Ask everyone to be quiet, and listen for beeps, knocking or voices." to "১০ সেকেন্ড লাগতে পারে। সবাইকে চুপ থাকতে বলুন, আর বিপ, টোকা বা গলার আওয়াজ শোনার চেষ্টা করুন।",
    "Works even if they cannot answer. Ask everyone to be quiet first." to "তিনি সাড়া দিতে না পারলেও কাজ করে। আগে সবাইকে চুপ থাকতে বলুন।",
    "Heard %s" to "শেষ শোনা গেছে: %s",
    "Go towards the position below. The signal bar appears once you are in range." to "নিচের অবস্থানের দিকে যান। কাছে পৌঁছালে সংকেতের দাগ দেখা যাবে।",
    "Position they sent" to "তাঁর পাঠানো অবস্থান",
    "more than 250 m off is possible" to "২৫০ মিটারের বেশি ভুল হতে পারে",
    "within %s m" to "%s মিটারের মধ্যে",
    "measured over 4 hours ago" to "৪ ঘণ্টার বেশি আগে মাপা",
    "measured %s min ago" to "%s মিনিট আগে মাপা",
    "Trust the signal strength over the map: GPS is often wrong inside buildings." to "মানচিত্রের চেয়ে সংকেতের জোরকে বেশি বিশ্বাস করুন: ভবনের ভেতরে GPS প্রায়ই ভুল দেখায়।",
    "They could not send a position" to "তিনি অবস্থান পাঠাতে পারেননি",
    "A phone that heard them was here, so they are probably within about %s m:" to "তাঁর সংকেত পাওয়া একটি ফোন এখানে ছিল, তাই তিনি সম্ভবত প্রায় %s মিটারের মধ্যে আছেন:",
    "They have not sent a position. Follow the signal strength." to "তিনি অবস্থান পাঠাননি। সংকেতের জোর ধরে এগোন।",
    "They have not sent a position." to "তিনি অবস্থান পাঠাননি।",
    "Their battery: %s%" to "তাঁর ব্যাটারি: %s%",
    "About %s m %s of you, by GPS" to "GPS অনুযায়ী আপনার থেকে প্রায় %s মিটার %s দিকে",
    "Open in a map app" to "মানচিত্র অ্যাপে খুলুন",
    "Their phone started this SOS by itself after strong shaking." to "জোরে কাঁপুনির পর তাঁর ফোন নিজে থেকে এই SOS শুরু করেছে।",
    "Fix this" to "ঠিক করুন",
    "App settings" to "অ্যাপ সেটিংস",
    "No app on this phone can open that." to "এই ফোনের কোনো অ্যাপ এটি খুলতে পারে না।",
    "SignalLink: %s found" to "SignalLink: %sটি ফোন পাওয়া গেছে",
    "No position sent. Heard by a phone near %s" to "অবস্থান পাঠানো হয়নি। যে ফোন শুনেছে সেটি ছিল এর কাছে: %s",
    "No position sent" to "অবস্থান পাঠানো হয়নি",
    "Battery %s%" to "ব্যাটারি %s%",
    "Phone %s" to "ফোন %s",
    "%s people" to "%s জন",
    "Their phone called out over Wi-Fi" to "তাঁর ফোন Wi-Fi দিয়ে ডেকেছে",
    "Signal lost" to "সংকেত হারিয়ে গেছে",
    "Passed on by 1 phone" to "১টি ফোন হয়ে এসেছে",
    "Passed on by %s phones or more" to "%s বা তার বেশি ফোন হয়ে এসেছে",
    "Passed on by %s phones" to "%sটি ফোন হয়ে এসেছে",
    "now" to "এইমাত্র",
    "%s s ago" to "%s সেকেন্ড আগে",
    "%s min ago" to "%s মিনিট আগে",
    "%s h ago" to "%s ঘণ্টা আগে",
    "This phone has no Bluetooth, so it cannot search." to "এই ফোনে ব্লুটুথ নেই, তাই খুঁজতে পারবে না।",
    "SignalLink needs the Nearby devices permission to search." to "খুঁজতে হলে SignalLink-কে \"Nearby devices\" অনুমতি দিতে হবে।",
    "Android only allows this search with the precise Location permission." to "সঠিক অবস্থানের (Precise location) অনুমতি না দিলে Android খুঁজতে দেয় না।",
    "Bluetooth is off. Turn it on to search." to "ব্লুটুথ বন্ধ। খুঁজতে হলে চালু করুন।",
    "Location is off. Android hides nearby signals until you turn it on." to "লোকেশন বন্ধ। চালু না করলে Android কাছের সংকেত দেখায় না।",
    "Saving battery: not passing on messages below %s%." to "ব্যাটারি বাঁচাচ্ছে: চার্জ %s%-এর নিচে, তাই অন্যের SOS পৌঁছে দিচ্ছে না।",
    "error %s" to "ত্রুটি %s",
    "Bluetooth scanning failed (%s). Trying again. If this stays, turn Bluetooth off and on." to "ব্লুটুথ দিয়ে খোঁজা যায়নি (%s)। আবার চেষ্টা করছে। ঠিক না হলে ব্লুটুথ একবার বন্ধ করে চালু করুন।",
    "unknown reason" to "কারণ অজানা",
    "This phone can listen, but its Bluetooth cannot pass messages on." to "এই ফোন শুনতে পারে, কিন্তু এর ব্লুটুথ SOS পৌঁছে দিতে পারে না।",
    "This phone's Bluetooth is too busy to pass messages on (error %s). Trying again." to "এই ফোনের ব্লুটুথ এখন ব্যস্ত, তাই SOS পৌঁছে দিতে পারছে না (ত্রুটি %s)। আবার চেষ্টা করছে।",
    "This phone refused to pass messages on (%s)." to "এই ফোন SOS পৌঁছে দিতে দেয়নি (%s)।",
    "Earthquake alarm" to "ভূমিকম্পের অ্যালার্ম",
    "This phone sends an SOS in 1 minute unless you stop it." to "আপনি না থামালে ১ মিনিট পর এই ফোন SOS পাঠাবে।",
    "Your SOS could not start" to "আপনার SOS শুরু করা যায়নি",
    "Tap Send SOS. Android said: %s" to "\"SOS পাঠান\" চাপুন। Android জানিয়েছে: %s",
    "Earthquake near you. Are you OK?" to "আপনার কাছে ভূমিকম্প হয়েছে। আপনি ঠিক আছেন?",
    "Magnitude %s, about %s km away, says the USGS. If you need help, tap Send SOS." to "USGS বলছে মাত্রা %s, প্রায় %s কিলোমিটার দূরে। সাহায্য লাগলে \"SOS পাঠান\" চাপুন।",
    "Send SOS" to "SOS পাঠান",
    "Watching for earthquakes" to "ভূমিকম্পের দিকে নজর",
    "Ready for an earthquake" to "ভূমিকম্পের জন্য প্রস্তুত",
    "Sends an SOS by itself after strong shaking." to "জোরে কাঁপুনি হলে নিজে থেকে SOS পাঠাবে।",
    "This phone has no Bluetooth, so it cannot send an SOS." to "এই ফোনে ব্লুটুথ নেই, তাই SOS পাঠাতে পারবে না।",
    "SignalLink needs the Nearby devices permission to send an SOS." to "SOS পাঠাতে হলে SignalLink-কে \"Nearby devices\" অনুমতি দিতে হবে।",
    "Bluetooth is off. Turn it on to send your SOS." to "ব্লুটুথ বন্ধ। SOS পাঠাতে চালু করুন।",
    "This phone's Bluetooth cannot broadcast. Use the siren." to "এই ফোনের ব্লুটুথ সংকেত ছড়াতে পারে না। সাইরেন ব্যবহার করুন।",
    "Bluetooth could not start the SOS (error %s). Trying again. If this stays, turn Bluetooth off and on." to "ব্লুটুথ SOS শুরু করতে পারেনি (ত্রুটি %s)। আবার চেষ্টা করছে। ঠিক না হলে ব্লুটুথ একবার বন্ধ করে চালু করুন।",
    "This phone refused to broadcast (%s). Use the siren." to "এই ফোন সংকেত ছড়াতে দেয়নি (%s)। সাইরেন ব্যবহার করুন।",
    "Android blocked the SOS from starting: %s" to "Android SOS শুরু হতে দেয়নি: %s",
    "SOS status" to "SOS-এর অবস্থা",
    "A rescuer nearby is making this phone sound." to "কাছের একজন উদ্ধারকারী এই ফোন বাজাচ্ছেন।",
    "Started by itself after strong shaking. Open the app to stop it." to "জোরে কাঁপুনির পর নিজে থেকে শুরু হয়েছে। থামাতে অ্যাপ খুলুন।",
    "Phones nearby with SignalLink can find you." to "SignalLink আছে এমন কাছের ফোন আপনাকে খুঁজে পাবে।",
    "Starting…" to "শুরু হচ্ছে…",
    "Medical card: %s" to "চিকিৎসা কার্ড: %s",
    "SOS is broadcasting" to "SOS যাচ্ছে",
    "SOS is not being sent" to "SOS যাচ্ছে না",
    "Allow Nearby devices for SignalLink, then press SOS again." to "SignalLink-কে \"Nearby devices\" অনুমতি দিন, তারপর আবার SOS চাপুন।",
    "Checking…" to "দেখা হচ্ছে…",
    "You have the newest version." to "আপনার কাছে সর্বশেষ সংস্করণ আছে।",
    "SignalLink %s is ready" to "SignalLink %s প্রস্তুত",
    "Open the app to install it." to "ইনস্টল করতে অ্যাপ খুলুন।",
    "Could not update: %s" to "আপডেট করা যায়নি: %s",
    "there is no connection" to "সংযোগ নেই",
    "Android refused it" to "Android অনুমতি দেয়নি",
    "GitHub answered %s" to "GitHub উত্তর দিয়েছে %s",
    "the download answered %s" to "ডাউনলোডের উত্তর এসেছে %s",
    "Downloading %s, %s%" to "%s ডাউনলোড হচ্ছে, %s%",
    "Downloading %s" to "%s ডাউনলোড হচ্ছে",
    "the download is incomplete" to "ডাউনলোড অসম্পূর্ণ",
    "the download could not be saved" to "ডাউনলোড রাখা যায়নি",
    "the download is damaged" to "ডাউনলোড নষ্ট হয়েছে",
    "the download is a different app" to "ডাউনলোডটি অন্য অ্যাপের",
    "the download is not newer" to "ডাউনলোডটি নতুন নয়",
    "the download is signed with a different key" to "ডাউনলোডটি অন্য কারও স্বাক্ষর করা",
    "Stop your SOS before you update." to "আপডেট করার আগে SOS বন্ধ করুন।",
    "Installing %s…" to "%s ইনস্টল হচ্ছে…",
    "Finish updating SignalLink" to "SignalLink-এর আপডেট শেষ করুন",
    "Tap to let Android install it." to "Android-কে ইনস্টল করতে দিতে চাপ দিন।",
    "SignalLink had to restart" to "SignalLink আবার চালু হয়েছে",
    "Tap to carry on helping SOS messages travel further." to "SOS পৌঁছে দিতে সাহায্য চালিয়ে যেতে চাপ দিন।",
    "Your SOS has stopped" to "আপনার SOS থেমে গেছে",
    "Tap to start it again." to "আবার শুরু করতে চাপ দিন।",
    "Updates" to "আপডেট",
    "Very strong: search right here" to "খুব জোরালো: এখানেই খুঁজুন",
    "Strong: you are close" to "জোরালো: আপনি কাছে আছেন",
    "Weak: move around to make it stronger" to "দুর্বল: ঘুরে দেখুন কোথায় বাড়ে",
    "Very weak: edge of range" to "খুব দুর্বল: সীমার একেবারে শেষে",
    "Getting stronger" to "বাড়ছে",
    "Steady" to "একই আছে",
    "Getting weaker" to "কমছে",
    "north" to "উত্তর",
    "north-east" to "উত্তর-পূর্ব",
    "east" to "পূর্ব",
    "south-east" to "দক্ষিণ-পূর্ব",
    "south" to "দক্ষিণ",
    "south-west" to "দক্ষিণ-পশ্চিম",
    "west" to "পশ্চিম",
    "north-west" to "উত্তর-পশ্চিম",
)
