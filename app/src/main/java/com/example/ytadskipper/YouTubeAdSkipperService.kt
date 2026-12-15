package com.example.ytadskipper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.core.content.ContextCompat

class YouTubeAdSkipperService : AccessibilityService() {

    @Volatile private var autoSkipEnabled = true
    @Volatile private var autoMuteEnabled = true
    @Volatile private var autoNextEnabled = false
    @Volatile private var isYouTubeForeground = false
    @Volatile private var isAdCurrentlyActive = false

    private var lastSkipClickTimeMs = 0L
    private var lastActionClickSkipTimeMs = 0L
    private var lastNextClickTimeMs = 0L
    private var lastYtTimestampSavedMs = 0L
    private var lastScanElapsedMs = 0L
    private var cleanAdScansInRow = 0
    private var isMutedByService = false
    private var isPollingActive = false

    private val reusableRect = Rect()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sleepRunnable = Runnable { executeSleepAndLock() }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isInteractive != false
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    stopPolling()
                    unmuteIfMuted("Tắt màn hình → Bật tiếng")
                    currentModeLabel = "Nghỉ (Màn hình tắt - 0% CPU)"
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (isYouTubeForeground) {
                        scheduleNextPoll()
                    }
                }
            }
        }
    }

    private val pollRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!isYouTubeForeground || !isScreenInteractive()) {
                isPollingActive = false
                currentModeLabel = "Nghỉ (0% CPU)"
                return
            }
            val roots = getYouTubeRoots()
            if (roots.isNotEmpty()) {
                try {
                    scanAllYouTubeRoots(roots)
                } catch (_: Exception) {
                    // Ignore transient stale node exceptions
                }
            } else {
                val activePkg = try {
                    rootInActiveWindow?.packageName?.toString()
                } catch (_: Exception) {
                    null
                }
                if (activePkg != null && activePkg != YOUTUBE_PACKAGE && activePkg != "com.android.systemui") {
                    isYouTubeForeground = false
                    isAdCurrentlyActive = false
                    isPollingActive = false
                    unmuteIfMuted("Rời YouTube → Bật tiếng")
                    currentModeLabel = "Nghỉ (0% CPU)"
                    return
                }
            }
            val interval = if (isAdCurrentlyActive) POLL_AD_MS else POLL_IDLE_MS
            currentModeLabel = if (isAdCurrentlyActive) "Quét nhanh (200ms - Có QC)" else "Chế độ tiết kiệm (1200ms)"
            mainHandler.postDelayed(this, interval)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_SLEEP_END_TIME -> scheduleLocalSleepHandler()
            Prefs.KEY_AUTO_SKIP -> autoSkipEnabled = Prefs.isAutoSkipEnabled(this)
            Prefs.KEY_AUTO_MUTE -> {
                autoMuteEnabled = Prefs.isAutoMuteEnabled(this)
                if (!autoMuteEnabled) unmuteIfMuted("Tắt Auto-Mute → Bật tiếng")
            }
            Prefs.KEY_AUTO_NEXT -> autoNextEnabled = Prefs.isAutoNextEnabled(this)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        autoSkipEnabled = Prefs.isAutoSkipEnabled(this)
        autoMuteEnabled = Prefs.isAutoMuteEnabled(this)
        autoNextEnabled = Prefs.isAutoNextEnabled(this)

        Prefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        Prefs.appendDebugLog(this, "Service v1.3.4 đã kết nối")
        currentModeLabel = "Sẵn sàng (0% CPU)"
        scheduleLocalSleepHandler()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val roots = getYouTubeRoots()
        val pkg = event?.packageName?.toString() ?: roots.firstOrNull()?.packageName?.toString()

        if (pkg == YOUTUBE_PACKAGE || roots.isNotEmpty()) {
            isYouTubeForeground = true
            val nowWall = System.currentTimeMillis()
            if (nowWall - lastYtTimestampSavedMs >= 1500L) {
                lastYtTimestampSavedMs = nowWall
                Prefs.setLastYtEventTime(this, nowWall)
            }
            if (!isPollingActive) {
                scheduleNextPoll()
            }
            val nowElapsed = SystemClock.elapsedRealtime()
            val minGap = if (isAdCurrentlyActive) EVENT_THROTTLE_AD_MS else EVENT_THROTTLE_IDLE_MS
            if (roots.isNotEmpty() && nowElapsed - lastScanElapsedMs >= minGap) {
                try {
                    scanAllYouTubeRoots(roots)
                } catch (_: Exception) {
                    // Ignore transient stale node exceptions
                }
            }
        } else if (pkg != null && pkg != "com.android.systemui") {
            isYouTubeForeground = false
            isAdCurrentlyActive = false
            stopPolling()
            unmuteIfMuted("Rời YouTube ($pkg) → Bật tiếng")
            currentModeLabel = "Nghỉ (0% CPU)"
        }
    }

    private fun scheduleNextPoll() {
        if (!isYouTubeForeground || !isScreenInteractive()) return
        isPollingActive = true
        mainHandler.removeCallbacks(pollRunnable)
        val interval = if (isAdCurrentlyActive) POLL_AD_MS else POLL_IDLE_MS
        currentModeLabel = if (isAdCurrentlyActive) "Quét nhanh (200ms - Có QC)" else "Chế độ tiết kiệm (1200ms)"
        mainHandler.postDelayed(pollRunnable, interval)
    }

    private fun stopPolling() {
        isPollingActive = false
        mainHandler.removeCallbacks(pollRunnable)
    }

    private fun getYouTubeRoots(): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(3)
        try {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() == YOUTUBE_PACKAGE) {
                roots.add(active)
            }
        } catch (_: Exception) {
        }
        try {
            val winList = this.windows
            if (winList != null) {
                for (w in winList) {
                    val wRoot = w.root ?: continue
                    if (wRoot.packageName?.toString() == YOUTUBE_PACKAGE && roots.none { it == wRoot }) {
                        roots.add(wRoot)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return roots
    }

    private fun scanAllYouTubeRoots(roots: List<AccessibilityNodeInfo>) {
        lastScanElapsedMs = SystemClock.elapsedRealtime()
        var anyAdPlaying = false
        for (root in roots) {
            val result = scanYouTubeRootSinglePass(root)
            if (result == ScanResult.SKIPPED) {
                return
            }
            if (result == ScanResult.AD_PLAYING) {
                anyAdPlaying = true
            }
        }
        isAdCurrentlyActive = anyAdPlaying
        if (autoMuteEnabled) {
            if (anyAdPlaying) {
                cleanAdScansInRow = 0
                muteIfNeeded()
            } else if (isMutedByService) {
                cleanAdScansInRow++
                if (cleanAdScansInRow >= 2) {
                    unmuteIfMuted("Hết quảng cáo → Bật tiếng")
                }
            }
        } else {
            unmuteIfMuted("Tắt Auto-Mute → Bật tiếng")
        }
    }

    private enum class ScanResult { NONE, AD_PLAYING, SKIPPED }

    private fun scanYouTubeRootSinglePass(root: AccessibilityNodeInfo): ScanResult {
        lastScanElapsedMs = SystemClock.elapsedRealtime()
        val dm = resources.displayMetrics
        val isLandscape = dm.widthPixels > dm.heightPixels
        val maxSkipTop = (dm.heightPixels * 0.95f).toInt()
        val maxSkipWidth = (dm.widthPixels * 0.65f).toInt()
        val maxAdTop = if (isLandscape) dm.heightPixels else (dm.heightPixels * 0.40f).toInt()

        // Fast pre-BFS text lookup (not limited by MAX_NODES_PER_PASS)
        if (autoSkipEnabled && SystemClock.elapsedRealtime() - lastSkipClickTimeMs >= SKIP_DEBOUNCE_MS) {
            for (query in listOf("Bỏ qua", "Skip")) {
                val nodes = root.findAccessibilityNodeInfosByText(query).orEmpty()
                for (node in nodes) {
                    if (!node.isVisibleToUser) continue
                    val t = node.text?.toString()?.trim().orEmpty()
                    val d = node.contentDescription?.toString()?.trim().orEmpty()
                    if (isCountdownText(t, d)) continue
                    val matchesExact = SKIP_PHRASES.any {
                        t.equals(it, ignoreCase = true) || d.equals(it, ignoreCase = true)
                    }
                    if (!matchesExact) continue
                    node.getBoundsInScreen(reusableRect)
                    if (!reusableRect.isEmpty && reusableRect.top in 0 until maxSkipTop && reusableRect.width() in 1 until maxSkipWidth) {
                        if (clickOrTapNode(node, "fastText", isSkipAction = true)) {
                            lastSkipClickTimeMs = SystemClock.elapsedRealtime()
                            Prefs.incrementSkippedCount(this)
                            isAdCurrentlyActive = false
                            cleanAdScansInRow = 0
                            unmuteIfMuted("Đã skip → Bật tiếng")
                            return ScanResult.SKIPPED
                        }
                    }
                }
            }
        }

        var skipCandidate: AccessibilityNodeInfo? = null
        var skipSource = ""
        var strongAdDetected = false
        var weakAdDetected = false
        var playerVisible = false
        var replayVisible = false
        var nextCandidate: AccessibilityNodeInfo? = null

        val queue = ArrayDeque<AccessibilityNodeInfo>(64)
        queue.addLast(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_NODES_PER_PASS) {
            val node = queue.removeFirst()
            visited++

            if (node.isVisibleToUser) {
                val fullId = node.viewIdResourceName
                val shortId = fullId?.substringAfter(":id/", "") ?: ""

                if (shortId.isNotEmpty()) {
                    if (shortId in PLAYER_PRESENCE_IDS) {
                        playerVisible = true
                    }
                    if (shortId in AD_INDICATOR_IDS) {
                        node.getBoundsInScreen(reusableRect)
                        if (isLandscape || (!reusableRect.isEmpty && reusableRect.top in 0 until maxAdTop)) {
                            strongAdDetected = true
                        }
                    }
                    if (autoSkipEnabled && skipCandidate == null && shortId in SKIP_VIEW_IDS) {
                        if (hasValidSkipText(node)) {
                            node.getBoundsInScreen(reusableRect)
                            if (!reusableRect.isEmpty && reusableRect.top in 0 until maxSkipTop) {
                                skipCandidate = node
                                skipSource = "viewId"
                            }
                        }
                    }
                    if (autoNextEnabled) {
                        if (shortId == REPLAY_SHORT_ID) {
                            val d = node.contentDescription?.toString().orEmpty()
                            if (d.contains("Replay", ignoreCase = true) || d.contains("Phát lại", ignoreCase = true)) {
                                replayVisible = true
                            }
                        } else if (nextCandidate == null && shortId == NEXT_SHORT_ID) {
                            nextCandidate = node
                        }
                    }
                }

                val t = node.text?.toString()?.trim().orEmpty()
                val d = node.contentDescription?.toString()?.trim().orEmpty()

                if (t.isNotEmpty() || d.isNotEmpty()) {
                    if (autoSkipEnabled && skipCandidate == null && !isCountdownText(t, d)) {
                        val exactSkip = SKIP_PHRASES.any {
                            t.equals(it, ignoreCase = true) || d.equals(it, ignoreCase = true)
                        }
                        val safeContainsSkip = (t.length <= 28 && (
                            t.contains("bỏ qua quảng cáo", ignoreCase = true) ||
                                t.contains("skip ad", ignoreCase = true) ||
                                t.contains("skip ads", ignoreCase = true)
                            )) || (d.length <= 28 && (
                            d.contains("bỏ qua quảng cáo", ignoreCase = true) ||
                                d.contains("skip ad", ignoreCase = true) ||
                                d.contains("skip ads", ignoreCase = true)
                            ))
                        if (exactSkip || safeContainsSkip) {
                            node.getBoundsInScreen(reusableRect)
                            if (!reusableRect.isEmpty && reusableRect.top in 0 until maxSkipTop && reusableRect.width() in 1 until maxSkipWidth) {
                                skipCandidate = node
                                skipSource = if (exactSkip) "text" else "Litho"
                            }
                        }
                    }

                    if (autoMuteEnabled && !strongAdDetected) {
                        if (STRONG_AD_TEXTS.any { t.contains(it, ignoreCase = true) || d.contains(it, ignoreCase = true) }) {
                            node.getBoundsInScreen(reusableRect)
                            if (isLandscape || (!reusableRect.isEmpty && reusableRect.top in 0 until maxAdTop)) {
                                strongAdDetected = true
                            }
                        } else if (!weakAdDetected && WEAK_AD_TEXTS.any { t.contains(it, ignoreCase = true) || d.contains(it, ignoreCase = true) }) {
                            node.getBoundsInScreen(reusableRect)
                            if (!reusableRect.isEmpty && reusableRect.top in 0 until maxAdTop) {
                                weakAdDetected = true
                            }
                        }
                    }

                    if (autoNextEnabled && nextCandidate == null && d.isNotEmpty()) {
                        if (d.contains("Next video", ignoreCase = true) || d.contains("Video tiếp theo", ignoreCase = true)) {
                            nextCandidate = node
                        }
                    }
                }

                // Early exit if we already found a valid skip button and debounce allows clicking
                if (skipCandidate != null && SystemClock.elapsedRealtime() - lastSkipClickTimeMs >= SKIP_DEBOUNCE_MS) {
                    if (clickOrTapNode(skipCandidate, skipSource, isSkipAction = true)) {
                        lastSkipClickTimeMs = SystemClock.elapsedRealtime()
                        Prefs.incrementSkippedCount(this)
                        isAdCurrentlyActive = false
                        cleanAdScansInRow = 0
                        unmuteIfMuted("Đã skip → Bật tiếng")
                        return ScanResult.SKIPPED
                    }
                    skipCandidate = null
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                val child = node.getChild(i)
                if (child != null) queue.addLast(child)
            }
        }

        val adPlaying = strongAdDetected || (weakAdDetected && playerVisible)

        if (autoNextEnabled && replayVisible && nextCandidate != null) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastNextClickTimeMs >= NEXT_DEBOUNCE_MS) {
                if (clickOrTapNode(nextCandidate, "AutoNext", isSkipAction = false)) {
                    lastNextClickTimeMs = now
                }
            }
        }
        return if (adPlaying) ScanResult.AD_PLAYING else ScanResult.NONE
    }

    private fun hasValidSkipText(node: AccessibilityNodeInfo): Boolean {
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (isCountdownText(t, d)) return false
        var found = t.contains("Bỏ qua", ignoreCase = true) ||
            d.contains("Bỏ qua", ignoreCase = true) ||
            t.contains("Skip", ignoreCase = true) ||
            d.contains("Skip", ignoreCase = true)
        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            val ct = child.text?.toString()?.trim().orEmpty()
            val cd = child.contentDescription?.toString()?.trim().orEmpty()
            if (isCountdownText(ct, cd)) return false
            if (!found && (
                ct.contains("Bỏ qua", ignoreCase = true) ||
                    cd.contains("Bỏ qua", ignoreCase = true) ||
                    ct.contains("Skip", ignoreCase = true) ||
                    cd.contains("Skip", ignoreCase = true)
                )
            ) {
                found = true
            }
        }
        return found
    }

    private fun isCountdownText(text: String, desc: String): Boolean {
        if (text.equals("Bỏ qua", ignoreCase = true) ||
            text.equals("Skip", ignoreCase = true) ||
            text.equals("Bỏ qua quảng cáo", ignoreCase = true) ||
            text.equals("Skip ad", ignoreCase = true) ||
            text.equals("Skip ads", ignoreCase = true)
        ) {
            return false
        }
        if (text.isEmpty() && desc.isEmpty()) return false
        val hasCountdownPhrase = text.contains("bỏ qua sau", ignoreCase = true) ||
            desc.contains("bỏ qua sau", ignoreCase = true) ||
            text.contains("skip in", ignoreCase = true) ||
            desc.contains("skip in", ignoreCase = true) ||
            text.contains("skipping in", ignoreCase = true) ||
            desc.contains("skipping in", ignoreCase = true) ||
            text.contains("giây", ignoreCase = true) ||
            desc.contains("giây", ignoreCase = true) ||
            text.contains("seconds", ignoreCase = true) ||
            desc.contains("seconds", ignoreCase = true) ||
            text.contains("sec", ignoreCase = true) ||
            desc.contains("sec", ignoreCase = true)
        if (hasCountdownPhrase) return true

        return text.isNotEmpty() &&
            text.any { it.isDigit() } &&
            text.all { it.isDigit() || it == ':' || it == ' ' || it == '.' || it == 's' || it == 'S' }
    }

    private fun clickOrTapNode(startNode: AccessibilityNodeInfo, source: String, isSkipAction: Boolean = false): Boolean {
        val now = SystemClock.elapsedRealtime()
        val forceGesture = isSkipAction && lastActionClickSkipTimeMs > 0L && (now - lastActionClickSkipTimeMs) <= 3000L
        if (!forceGesture && clickNodeOrParent(startNode)) {
            if (isSkipAction) {
                lastActionClickSkipTimeMs = now
            }
            Prefs.appendDebugLog(this, "Đã bấm $source (ACTION_CLICK)")
            return true
        }
        startNode.getBoundsInScreen(reusableRect)
        if (!reusableRect.isEmpty && reusableRect.centerX() > 0 && reusableRect.centerY() > 0) {
            if (isSkipAction) {
                lastActionClickSkipTimeMs = 0L
            }
            val cx = reusableRect.centerX().toFloat()
            val cy = reusableRect.centerY().toFloat()
            val path = Path().apply { moveTo(cx, cy) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    val tag = if (forceGesture) " (ép fallback)" else ""
                    Prefs.appendDebugLog(this@YouTubeAdSkipperService, "Gesture$tag OK ($source @${cx.toInt()},${cy.toInt()})")
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Prefs.appendDebugLog(this@YouTubeAdSkipperService, "Gesture bị hủy ($source)")
                }
            }, null)
            if (dispatched) return true
        }
        return false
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

    private fun muteIfNeeded() {
        if (isMutedByService) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        isMutedByService = true
        Prefs.appendDebugLog(this, "Phát hiện quảng cáo → Tắt tiếng")
    }

    private fun unmuteIfMuted(reason: String) {
        cleanAdScansInRow = 0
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
        currentModeLabel = "Bị ngắt"
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupService("Service unbind → Bật tiếng")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupService("Service dừng → Bật tiếng")
        super.onDestroy()
    }

    private fun cleanupService(reason: String) {
        stopPolling()
        unmuteIfMuted(reason)
        mainHandler.removeCallbacks(sleepRunnable)
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        Prefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        currentModeLabel = "Chưa kết nối"
        if (instance === this) instance = null
    }

    companion object {
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val REPLAY_SHORT_ID = "player_control_play_pause_replay_button"
        private const val NEXT_SHORT_ID = "player_control_next_button"
        private const val SKIP_DEBOUNCE_MS = 1000L
        private const val NEXT_DEBOUNCE_MS = 3000L
        private const val EVENT_THROTTLE_AD_MS = 120L
        private const val EVENT_THROTTLE_IDLE_MS = 200L
        private const val POLL_AD_MS = 200L
        private const val POLL_IDLE_MS = 1200L
        private const val MAX_NODES_PER_PASS = 800

        private val SKIP_VIEW_IDS = setOf(
            "skip_ad_button",
            "skip_ad_button_text",
            "modern_skip_ad_text",
            "modern_skip_ad_button"
        )

        private val AD_INDICATOR_IDS = setOf(
            "ad_progress_text",
            "ad_badge",
            "ad_countdown",
            "ad_overlay_text",
            "player_learn_more_button",
            "ad_cta_button_text",
            "ad_info_button"
        )

        private val PLAYER_PRESENCE_IDS = setOf(
            "watch_player",
            "player_view",
            "player_overlays",
            "youtube_controls_overlay",
            "reel_player_page_container",
            "player_control_play_pause_replay_button"
        )

        private val SKIP_PHRASES = listOf(
            "Bỏ qua",
            "Bỏ qua quảng cáo",
            "Skip",
            "Skip ad",
            "Skip ads"
        )

        private val STRONG_AD_TEXTS = listOf(
            "Ad ·",
            "Truy cập trang web của nhà quảng cáo",
            "Truy cập trang của nhà quảng cáo",
            "Visit advertiser"
        )

        private val WEAK_AD_TEXTS = listOf(
            "Được tài trợ",
            "Sponsored",
            "Quảng cáo"
        )

        @Volatile
        var currentModeLabel: String = "Nghỉ (0% CPU)"
            private set

        @Volatile
        private var instance: YouTubeAdSkipperService? = null

        val isRunning: Boolean
            get() = instance != null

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
