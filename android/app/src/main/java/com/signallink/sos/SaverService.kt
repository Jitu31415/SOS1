package com.signallink.sos

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Turns on the phone's battery saver when an SOS starts, by pressing the switch the owner would
 * press, because Android gives apps no other way. The battery saver is also what holds back the
 * other apps. It is optional, and res/xml/saver.xml keeps it from seeing any app but the settings.
 *
 * It never picks an "ultra" or "extreme" mode: those stop most apps, and the SOS with them.
 */
class SaverService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var working = false
    private var lockAfter = false
    private var pressed = false

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    private fun begin(lock: Boolean) {
        if (working) return
        lockAfter = lock
        if (!worthIt(this)) return finish()
        working = true
        pressed = false
        try {
            startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (_: ActivityNotFoundException) {
            return finish()
        }
        main.postDelayed(::finish, GIVE_UP_MS) // the SOS screen then still offers the button
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!working) return
        if (getSystemService(PowerManager::class.java).isPowerSaveMode) return finish()
        if (pressed) return
        val switch = rootInActiveWindow?.let(::saverSwitch) ?: return
        if (switch.isChecked) return
        var target: AccessibilityNodeInfo? = switch
        while (target != null && !target.isClickable) target = target.parent
        pressed = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        if (pressed) main.postDelayed({ if (working) finish() }, SETTLE_MS)
    }

    private fun saverSwitch(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // Android's own page has one main switch at the top.
        root.findAccessibilityNodeInfosByViewId("com.android.settings:id/settingslib_main_switch_bar")
            .firstNotNullOfOrNull { find(it) { node -> node.isCheckable } }?.let { return it }
        // Elsewhere: the switch in the smallest row that is named like a normal battery saver.
        return find(root) { node -> node.isCheckable && isNormalSaver(rowText(node)) }
    }

    private fun rowText(switch: AccessibilityNodeInfo): String {
        var row: AccessibilityNodeInfo? = switch
        repeat(4) {
            val text = row?.let(::words).orEmpty()
            if (text.isNotBlank()) return text
            row = row?.parent
        }
        return ""
    }

    private fun words(node: AccessibilityNodeInfo): String =
        listOfNotNull(node.text, node.contentDescription).joinToString(" ") + (0 until node.childCount).joinToString(" ", " ") { node.getChild(it)?.let(::words).orEmpty() }

    private fun find(node: AccessibilityNodeInfo, wanted: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (wanted(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, wanted) }?.let { return it }
        return null
    }

    private fun finish() {
        main.removeCallbacksAndMessages(null)
        val opened = working
        working = false
        if (lockAfter && Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        else if (opened) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object {
        private const val GIVE_UP_MS = 8_000L
        private const val SETTLE_MS = 1_200L
        private var instance: SaverService? = null

        val isOn get() = instance != null

        /** Android refuses the battery saver while the phone is charging. */
        fun worthIt(context: Context) = !context.getSystemService(PowerManager::class.java).isPowerSaveMode &&
            !context.getSystemService(BatteryManager::class.java).isCharging

        /** [lock] also turns the screen off, for an SOS that nobody pressed. */
        fun saveBattery(lock: Boolean) = instance?.begin(lock)

        internal fun isNormalSaver(label: String): Boolean {
            val text = label.lowercase()
            return listOf("battery saver", "power saving", "power saver", "ব্যাটারি সেভার").any { it in text } &&
                listOf("ultra", "extreme", "super", "maximum", "schedule", "আল্ট্রা").none { it in text }
        }
    }
}
