package com.unscroll.app

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * Watches which app is in front. When Instagram or TikTok opens it checks the rules and, if they're
 * locked, sends you home and shows the lock screen. While it's open it re-checks every 15 seconds.
 */
class GuardService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val rules = Rules()
    private lateinit var store: Store
    private var currentPkg: String? = null
    private var connectedAt = 0L
    private var lastBlockAt = 0L
    private var guardPending = false
    private val warned = HashSet<String>()
    private val activityCache = HashMap<String, Boolean>()

    private val tick = Runnable { currentPkg?.let { check(it, entering = false) } }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            main.removeCallbacks(tick)
            Dnd.endIfDue(context) // backup in case the end-of-study alarm ran late
            if (intent.action == Intent.ACTION_SCREEN_OFF) return
            // Unlocking straight into Instagram (left open last night) doesn't fire a window change.
            main.postDelayed({ currentPkg?.let { check(it, entering = true) } }, 700)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = Store(this)
        connectedAt = System.currentTimeMillis()
        store.ensureInit(connectedAt)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!::store.isInitialized) return
        val pkg = event.packageName?.toString() ?: return
        try {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                isAppWindow(pkg, event.className?.toString()) && pkg != currentPkg
            ) {
                currentPkg = pkg
                main.removeCallbacks(tick)
                check(pkg, entering = true)
            }
            if (pkg in GUARDED_PACKAGES && !guardPending) {
                guardPending = true
                main.postDelayed({ guardPending = false; guardSettings() }, 250)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "event failed", t)
        }
    }

    /** Ignore keyboards, the notification shade and pop-ups that sit on top of an app. */
    private fun isAppWindow(pkg: String, cls: String?): Boolean {
        if (Apps.groupFor(pkg) != null) return true
        if (cls == null) return false
        return activityCache.getOrPut("$pkg/$cls") {
            runCatching { packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.isSuccess
        }
    }

    private fun check(pkg: String, entering: Boolean) {
        main.removeCallbacks(tick)
        val group = Apps.groupFor(pkg) ?: return
        if (!UsageSource.hasAccess(this)) return
        val now = System.currentTimeMillis()
        val events = UsageSource.events(this, now - LOOKBACK_MS, now)
        when (val v = rules.evaluate(group, now, events, store.morning(), store.studyUntil)) {
            is Verdict.Block -> {
                if (v.startsMorningLock) {
                    store.morningLockUntil = v.until
                    store.lastMorningAt = now
                }
                if (v.until > store.guardUntil) store.guardUntil = v.until
                block(group, v, now)
            }
            is Verdict.Allow -> {
                if (v.minutesLeft == Int.MAX_VALUE) return // paused for vacation: no limits, no toasts
                val scope = if (v.nightIsTighter) "tonight" else "today"
                val key = "${group.label}-$scope-${rules.startOfDay(now)}"
                if (v.minutesLeft <= 5 && warned.add(key)) {
                    toast("Only ${v.minutesLeft} min of ${group.label} left $scope")
                } else if (entering) {
                    toast("${group.label}: ${v.minutesLeft} min left $scope")
                }
                main.postDelayed(tick, 15_000)
            }
        }
    }

    private fun block(group: AppGroup, v: Verdict.Block, now: Long) {
        currentPkg = null
        performGlobalAction(GLOBAL_ACTION_HOME)
        if (now - lastBlockAt < 1_500) return // lock screen is already showing
        lastBlockAt = now
        startActivity(
            Intent(this, BlockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(BlockActivity.EXTRA_REASON, v.reason.ordinal)
                .putExtra(BlockActivity.EXTRA_UNTIL, v.until)
                .putExtra(BlockActivity.EXTRA_APP, group.label),
        )
    }

    /** While you're locked out (and all night), Unscroll's own App info / Accessibility / uninstall screens close. */
    private fun guardSettings() {
        val now = System.currentTimeMillis()
        if (now - connectedAt < 60_000) return // give you a minute after turning it on
        if (!UsageSource.hasAccess(this)) return // still setting up
        val paused = rules.pauseEnd(now) != null
        val locked = now < store.studyUntil || !paused && (
            now < store.guardUntil || now < store.morningLockUntil ||
                rules.nightWindow(now) != null || rules.morningPending(now, store.lastMorningAt)
            )
        if (!locked) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() !in GUARDED_PACKAGES) return
        if (root.findAccessibilityNodeInfosByText(getString(R.string.app_name)).isNotEmpty()) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            toast("Unscroll can't be changed right now.")
        }
    }

    private fun toast(msg: String) = Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()

    override fun onInterrupt() {}

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Unscroll"
        private val GUARDED_PACKAGES = setOf(
            "com.android.settings",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
        )
    }
}
