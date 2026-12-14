package com.example.ytadskipper

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val PREFS_NAME = "yt_ad_skipper_prefs"
    const val KEY_AUTO_SKIP = "auto_skip_enabled"
    const val KEY_AUTO_MUTE = "auto_mute_enabled"
    const val KEY_AUTO_NEXT = "auto_next_enabled"
    const val KEY_SKIPPED_COUNT = "skipped_count"
    const val KEY_SLEEP_END_TIME = "sleep_end_time"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoSkipEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_SKIP, true)

    fun setAutoSkipEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_SKIP, enabled).apply()
    }

    fun isAutoMuteEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_MUTE, true)

    fun setAutoMuteEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_MUTE, enabled).apply()
    }

    fun isAutoNextEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_NEXT, false)

    fun setAutoNextEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_NEXT, enabled).apply()
    }

    fun getSkippedCount(context: Context): Int =
        prefs(context).getInt(KEY_SKIPPED_COUNT, 0)

    fun incrementSkippedCount(context: Context): Int {
        val sp = prefs(context)
        val next = sp.getInt(KEY_SKIPPED_COUNT, 0) + 1
        sp.edit().putInt(KEY_SKIPPED_COUNT, next).apply()
        return next
    }

    fun getSleepEndTime(context: Context): Long =
        prefs(context).getLong(KEY_SLEEP_END_TIME, 0L)

    fun setSleepEndTime(context: Context, endTimeMs: Long) {
        prefs(context).edit().putLong(KEY_SLEEP_END_TIME, endTimeMs).apply()
    }

    fun clearSleepEndTime(context: Context) {
        prefs(context).edit().remove(KEY_SLEEP_END_TIME).apply()
    }
}
