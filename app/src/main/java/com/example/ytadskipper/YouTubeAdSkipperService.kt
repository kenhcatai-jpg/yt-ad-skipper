package com.example.ytadskipper

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class YouTubeAdSkipperService : AccessibilityService() {

    private var lastSkipClickTimeMs = 0L
    private var isMutedByService = false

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

    override fun onInterrupt() {
        unmuteIfMuted()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        unmuteIfMuted()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unmuteIfMuted()
        super.onDestroy()
    }

    companion object {
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        private const val SKIP_DEBOUNCE_MS = 1000L
    }
}
