package com.example.ytadskipper

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class YouTubeAdSkipperService : AccessibilityService() {

    private var lastSkipClickTimeMs = 0L
    private var lastNextClickTimeMs = 0L
    private var isMutedByService = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sleepRunnable = Runnable { executeSleepAndLock() }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_SLEEP_END_TIME) {
            scheduleLocalSleepHandler()
        }
    }

    private val skipViewIds = listOf(
        "com.google.android.youtube:id/skip_ad_button",
        "com.google.android.youtube:id/skip_ad_button_text",
        "com.google.android.youtube:id/skip_ad_button_container",
        "com.google.android.youtube:id/modern_skip_ad_text"
    )

    private val skipTexts = listOf(
        "Bỏ qua",
        "Bỏ qua quảng cáo",
        "Skip",
        "Skip ad",
        "Skip ads"
    )

    private val adIndicatorViewIds = listOf(
        "com.google.android.youtube:id/ad_progress_text",
        "com.google.android.youtube:id/ad_badge",
        "com.google.android.youtube:id/ad_countdown"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Prefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        scheduleLocalSleepHandler()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return

        val pkg = event?.packageName?.toString() ?: root.packageName?.toString()
        if (pkg != YOUTUBE_PACKAGE) {
            return
        }

        try {
            var skippedNow = false
            if (Prefs.isAutoSkipEnabled(this)) {
                skippedNow = trySkipAd(root)
            }

            if (skippedNow) {
                unmuteIfMuted()
            } else if (Prefs.isAutoMuteEnabled(this)) {
                val adPlaying = isAdPlaying(root)
                if (adPlaying) {
                    muteIfNeeded()
                } else {
                    unmuteIfMuted()
                }
            } else {
                unmuteIfMuted()
            }

            if (!skippedNow && Prefs.isAutoNextEnabled(this)) {
                tryAutoNext(root)
            }
        } catch (_: Exception) {
            // Ignore transient stale node exceptions
        }
    }

    private fun trySkipAd(root: AccessibilityNodeInfo): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSkipClickTimeMs < SKIP_DEBOUNCE_MS) {
            return false
        }

        for (viewId in skipViewIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(viewId)
            if (!nodes.isNullOrEmpty()) {
                for (node in nodes) {
                    if (clickNodeOrParent(node)) {
                        lastSkipClickTimeMs = SystemClock.elapsedRealtime()
                        Prefs.incrementSkippedCount(this)
                        return true
                    }
                }
            }
        }

        for (phrase in skipTexts) {
            val nodes = root.findAccessibilityNodeInfosByText(phrase)
            if (!nodes.isNullOrEmpty()) {
                for (node in nodes) {
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val matchesExact = skipTexts.any {
                        text.equals(it, ignoreCase = true) || desc.equals(it, ignoreCase = true)
                    }
                    if (matchesExact && clickNodeOrParent(node)) {
                        lastSkipClickTimeMs = SystemClock.elapsedRealtime()
                        Prefs.incrementSkippedCount(this)
                        return true
                    }
                }
            }
        }

        return false
    }

    private fun tryAutoNext(root: AccessibilityNodeInfo): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNextClickTimeMs < NEXT_DEBOUNCE_MS) {
            return false
        }

        val replayNodes = root.findAccessibilityNodeInfosByViewId(REPLAY_BUTTON_ID)
        val isReplayVisible = !replayNodes.isNullOrEmpty() && replayNodes.any { node ->
            if (!node.isVisibleToUser) return@any false
            val desc = node.contentDescription?.toString().orEmpty()
            desc.contains("Replay", ignoreCase = true) || desc.contains("Phát lại", ignoreCase = true)
        }
        if (!isReplayVisible) {
            return false
        }

        val nextById = root.findAccessibilityNodeInfosByViewId(NEXT_BUTTON_ID)
        if (!nextById.isNullOrEmpty()) {
            for (node in nextById) {
                if (clickNodeOrParent(node)) {
                    lastNextClickTimeMs = SystemClock.elapsedRealtime()
                    return true
                }
            }
        }

        val nextByDesc = findNodeByContentDescription(root, listOf("Next video", "Video tiếp theo"), 0)
        if (nextByDesc != null && clickNodeOrParent(nextByDesc)) {
            lastNextClickTimeMs = SystemClock.elapsedRealtime()
            return true
        }

        return false
    }

    private fun findNodeByContentDescription(
        node: AccessibilityNodeInfo?,
        targets: List<String>,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 12) return null
        val desc = node.contentDescription?.toString().orEmpty()
        if (node.isVisibleToUser && targets.any { desc.contains(it, ignoreCase = true) }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByContentDescription(node.getChild(i), targets, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(startNode: AccessibilityNodeInfo): Boolean {
        if (!startNode.isVisibleToUser) return false
        var current: AccessibilityNodeInfo? = startNode
        for (level in 0..4) {
            if (current == null) break
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }

    private fun isAdPlaying(root: AccessibilityNodeInfo): Boolean {
        for (viewId in adIndicatorViewIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(viewId)
            if (!nodes.isNullOrEmpty() && nodes.any { it.isVisibleToUser }) {
                return true
            }
        }
        return false
    }

    private fun muteIfNeeded() {
        if (isMutedByService) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        isMutedByService = true
    }

    private fun unmuteIfMuted() {
        if (!isMutedByService) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        isMutedByService = false
    }

    private fun scheduleLocalSleepHandler() {
        mainHandler.removeCallbacks(sleepRunnable)
        val endTime = Prefs.getSleepEndTime(this)
        if (endTime <= 0L) return
        val delay = endTime - System.currentTimeMillis()
        if (delay <= 0L) {
            mainHandler.post(sleepRunnable)
        } else {
            mainHandler.postDelayed(sleepRunnable, delay)
        }
    }

    private fun executeSleepAndLock() {
        if (Prefs.getSleepEndTime(this) <= 0L) return
        Prefs.clearSleepEndTime(this)
        mainHandler.removeCallbacks(sleepRunnable)
        unmuteIfMuted()

        dispatchMediaPause(this)
        performGlobalAction(GLOBAL_ACTION_HOME)
        mainHandler.postDelayed({
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }, 500L)
    }

    override fun onInterrupt() {
        unmuteIfMuted()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        unmuteIfMuted()
        mainHandler.removeCallbacks(sleepRunnable)
        Prefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unmuteIfMuted()
        mainHandler.removeCallbacks(sleepRunnable)
        Prefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val REPLAY_BUTTON_ID = "com.google.android.youtube:id/player_control_play_pause_replay_button"
        private const val NEXT_BUTTON_ID = "com.google.android.youtube:id/player_control_next_button"
        private const val SKIP_DEBOUNCE_MS = 1000L
        private const val NEXT_DEBOUNCE_MS = 3000L

        @Volatile
        private var instance: YouTubeAdSkipperService? = null

        fun syncSleepTimerFromPrefs() {
            instance?.scheduleLocalSleepHandler()
        }

        fun triggerSleepNow(context: Context) {
            val service = instance
            if (service != null) {
                service.mainHandler.post { service.executeSleepAndLock() }
            } else {
                Prefs.clearSleepEndTime(context)
                dispatchMediaPause(context)
            }
        }

        private fun dispatchMediaPause(context: Context) {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        }
    }
}
