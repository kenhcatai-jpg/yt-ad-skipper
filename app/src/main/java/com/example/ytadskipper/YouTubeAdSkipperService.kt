package com.example.ytadskipper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class YouTubeAdSkipperService : AccessibilityService() {

    private var lastSkipClickTimeMs = 0L
    private var lastNextClickTimeMs = 0L
    private var lastYtTimestampSavedMs = 0L
    private var isMutedByService = false
    private var isYouTubeForeground = false
    private var isPollingActive = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sleepRunnable = Runnable { executeSleepAndLock() }

    private val pollRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!isYouTubeForeground) {
                isPollingActive = false
                return
            }
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && !pm.isInteractive) {
                isPollingActive = false
                return
            }
            val root = try {
                rootInActiveWindow
            } catch (_: Exception) {
                null
            }
            val pkg = root?.packageName?.toString()
            if (pkg != YOUTUBE_PACKAGE) {
                isYouTubeForeground = false
                isPollingActive = false
                unmuteIfMuted("Rời YouTube → Bật tiếng")
                return
            }
            try {
                scanYouTubeRoot(root)
            } catch (_: Exception) {
                // Ignore transient stale node exceptions
            }
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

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

    private val adIndicatorTexts = listOf(
        "Được tài trợ",
        "Sponsored",
        "Quảng cáo",
        "Ad ·",
        "Truy cập trang web của nhà quảng cáo",
        "Visit advertiser"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Prefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        Prefs.appendDebugLog(this, "Service đã kết nối")
        scheduleLocalSleepHandler()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }

        val pkg = event?.packageName?.toString() ?: root?.packageName?.toString()

        if (pkg == YOUTUBE_PACKAGE) {
            isYouTubeForeground = true
            val now = System.currentTimeMillis()
            if (now - lastYtTimestampSavedMs >= 1500L) {
                lastYtTimestampSavedMs = now
                Prefs.setLastYtEventTime(this, now)
            }
            startPollingIfNeeded()
            if (root != null) {
                try {
                    scanYouTubeRoot(root)
                } catch (_: Exception) {
                    // Ignore transient stale node exceptions
                }
            }
        } else if (pkg != null && pkg != "com.android.systemui") {
            isYouTubeForeground = false
            stopPolling()
            unmuteIfMuted("Rời YouTube ($pkg) → Bật tiếng")
        }
    }

    private fun startPollingIfNeeded() {
        if (isPollingActive) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return
        isPollingActive = true
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
    }

    private fun stopPolling() {
        isPollingActive = false
        mainHandler.removeCallbacks(pollRunnable)
    }

    private fun scanYouTubeRoot(root: AccessibilityNodeInfo) {
        var skippedNow = false
        if (Prefs.isAutoSkipEnabled(this)) {
            skippedNow = trySkipAd(root)
        }

        if (skippedNow) {
            unmuteIfMuted("Đã skip → Bật tiếng")
        } else if (Prefs.isAutoMuteEnabled(this)) {
            if (isAdPlaying(root)) {
                muteIfNeeded()
            } else {
                unmuteIfMuted("Hết quảng cáo → Bật tiếng")
            }
        } else {
            unmuteIfMuted("Tắt chế độ Auto-Mute → Bật tiếng")
        }

        if (!skippedNow && Prefs.isAutoNextEnabled(this)) {
            tryAutoNext(root)
        }
    }

    private fun isCountdownText(text: String, desc: String): Boolean {
        val combined = "$text $desc".trim()
        if (combined.isEmpty()) return false
        if (combined.any { it.isDigit() }) return true
        return combined.contains("bỏ qua sau", ignoreCase = true) ||
            combined.contains("skip in", ignoreCase = true) ||
            combined.contains("skipping in", ignoreCase = true)
    }

    private fun trySkipAd(root: AccessibilityNodeInfo): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSkipClickTimeMs < SKIP_DEBOUNCE_MS) {
            return false
        }

        // 1. Search by known viewIds
        for (viewId in skipViewIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(viewId)
            if (!nodes.isNullOrEmpty()) {
                for (node in nodes) {
                    if (!node.isVisibleToUser) continue
                    val t = node.text?.toString()?.trim().orEmpty()
                    val d = node.contentDescription?.toString()?.trim().orEmpty()
                    if (isCountdownText(t, d)) continue
                    if (clickOrTapNode(node, "viewId")) {
                        lastSkipClickTimeMs = SystemClock.elapsedRealtime()
                        Prefs.incrementSkippedCount(this)
                        return true
                    }
                }
            }
        }

        // 2. Search by exact text phrases
        for (phrase in skipTexts) {
            val nodes = root.findAccessibilityNodeInfosByText(phrase)
            if (!nodes.isNullOrEmpty()) {
                for (node in nodes) {
                    if (!node.isVisibleToUser) continue
                    val t = node.text?.toString()?.trim().orEmpty()
                    val d = node.contentDescription?.toString()?.trim().orEmpty()
                    if (isCountdownText(t, d)) continue
                    val matchesExact = skipTexts.any {
                        t.equals(it, ignoreCase = true) || d.equals(it, ignoreCase = true)
                    }
                    if (matchesExact && clickOrTapNode(node, "text")) {
                        lastSkipClickTimeMs = SystemClock.elapsedRealtime()
                        Prefs.incrementSkippedCount(this)
                        return true
                    }
                }
            }
        }

        // 3. Full DFS scan for Litho / custom nodes in player area
        val dm = resources.displayMetrics
        val maxTop = (dm.heightPixels * 0.78f).toInt()
        val maxWidth = (dm.widthPixels * 0.65f).toInt()
        val lithoSkipNode = findLithoSkipNode(root, maxTop, maxWidth, 0, intArrayOf(0))
        if (lithoSkipNode != null && clickOrTapNode(lithoSkipNode, "Litho")) {
            lastSkipClickTimeMs = SystemClock.elapsedRealtime()
            Prefs.incrementSkippedCount(this)
            return true
        }

        return false
    }

    private fun findLithoSkipNode(
        node: AccessibilityNodeInfo?,
        maxTop: Int,
        maxWidth: Int,
        depth: Int,
        visitedCount: IntArray
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 20 || visitedCount[0] > 500) return null
        visitedCount[0]++

        if (node.isVisibleToUser) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if ((t.isNotEmpty() || d.isNotEmpty()) && !isCountdownText(t, d)) {
                val exact = skipTexts.any {
                    t.equals(it, ignoreCase = true) || d.equals(it, ignoreCase = true)
                }
                val safeContains = (t.length <= 28 && (
                    t.contains("bỏ qua quảng cáo", ignoreCase = true) ||
                        t.contains("skip ad", ignoreCase = true) ||
                        t.contains("skip ads", ignoreCase = true)
                    )) || (d.length <= 28 && (
                    d.contains("bỏ qua quảng cáo", ignoreCase = true) ||
                        d.contains("skip ad", ignoreCase = true) ||
                        d.contains("skip ads", ignoreCase = true)
                    ))

                if (exact || safeContains) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty && rect.top in 0 until maxTop && rect.width() in 1 until maxWidth) {
                        return node
                    }
                }
            }
        }

        for (i in 0 until node.childCount) {
            val found = findLithoSkipNode(node.getChild(i), maxTop, maxWidth, depth + 1, visitedCount)
            if (found != null) return found
        }
        return null
    }

    private fun clickOrTapNode(startNode: AccessibilityNodeInfo, source: String): Boolean {
        if (clickNodeOrParent(startNode)) {
            Prefs.appendDebugLog(this, "Đã bấm Skip ($source / ACTION_CLICK)")
            return true
        }
        val rect = Rect()
        startNode.getBoundsInScreen(rect)
        if (!rect.isEmpty && rect.centerX() > 0 && rect.centerY() > 0) {
            val cx = rect.centerX().toFloat()
            val cy = rect.centerY().toFloat()
            val path = Path().apply { moveTo(cx, cy) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, null, null)
            if (dispatched) {
                Prefs.appendDebugLog(this, "Đã bấm Skip ($source / Gesture @${cx.toInt()},${cy.toInt()})")
                return true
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
                if (node.isVisibleToUser && clickOrTapNode(node, "AutoNext-ID")) {
                    lastNextClickTimeMs = SystemClock.elapsedRealtime()
                    return true
                }
            }
        }

        val nextByDesc = findNodeByContentDescription(root, listOf("Next video", "Video tiếp theo"), 0)
        if (nextByDesc != null && clickOrTapNode(nextByDesc, "AutoNext-Desc")) {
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
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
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
        for (phrase in adIndicatorTexts) {
            val nodes = root.findAccessibilityNodeInfosByText(phrase)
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
        Prefs.appendDebugLog(this, "Phát hiện quảng cáo → Tắt tiếng")
    }

    private fun unmuteIfMuted(reason: String) {
        if (!isMutedByService) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        isMutedByService = false
        Prefs.appendDebugLog(this, reason)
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
        unmuteIfMuted("Hẹn giờ ngủ → Bật tiếng")
        Prefs.appendDebugLog(this, "Hết giờ ngủ → Tạm dừng & Khóa màn hình")

        dispatchMediaPause(this)
        performGlobalAction(GLOBAL_ACTION_HOME)
        mainHandler.postDelayed({
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }, 500L)
    }

    override fun onInterrupt() {
        stopPolling()
        unmuteIfMuted("Service bị ngắt → Bật tiếng")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopPolling()
        unmuteIfMuted("Service unbind → Bật tiếng")
        mainHandler.removeCallbacks(sleepRunnable)
        Prefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopPolling()
        unmuteIfMuted("Service dừng → Bật tiếng")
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
        private const val POLL_INTERVAL_MS = 500L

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
