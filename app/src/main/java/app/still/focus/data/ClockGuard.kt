package app.still.focus.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Monotonic anti-tamper clock manager.
 *
 * Ensures that changing the phone's wall clock forward cannot:
 *  - Reset daily app limits early
 *  - Extend the one-time 5-minute emergency pass
 *  - Skip the 24-hour Shield Cool-Off timer
 */
class ClockGuard(private val context: Context, private val db: StillDatabase) {

    companion object {
        const val KEY_DAY_KEY = "day_key"
        const val KEY_ANCHOR_WALL = "anchor_wall_ms"
        const val KEY_ANCHOR_ELAPSED = "anchor_elapsed_ms"
        const val KEY_ANCHOR_BOOT = "anchor_boot_count"
        const val KEY_NEXT_RESET_WALL = "next_reset_wall_ms"
        const val KEY_TAMPER_WALL = "tamper_detected_wall_ms"
        const val KEY_MAX_SEEN_WALL = "max_seen_wall_ms"

        const val KEY_RESET_HOUR = "reset_hour"
        const val KEY_RESET_MINUTE = "reset_minute"

        const val KEY_COOL_OFF_ACTIVE = "cool_off_active"
        const val KEY_COOL_OFF_REMAINING = "cool_off_remaining_ms"
        const val KEY_COOL_OFF_ANCHOR_ELAPSED = "cool_off_anchor_elapsed"
        const val KEY_COOL_OFF_ANCHOR_BOOT = "cool_off_anchor_boot"

        const val KEY_UNLOCK_WINDOW_REMAINING = "unlock_window_remaining_ms"
        const val KEY_UNLOCK_WINDOW_ANCHOR_ELAPSED = "unlock_window_anchor_elapsed"
        const val KEY_UNLOCK_WINDOW_ANCHOR_BOOT = "unlock_window_anchor_boot"

        const val KEY_FOCUS_ACTIVE = "focus_active"
        const val KEY_FOCUS_LABEL = "focus_label"
        const val KEY_FOCUS_TOTAL_MS = "focus_total_ms"
        const val KEY_FOCUS_REMAINING_MS = "focus_remaining_ms"
        const val KEY_FOCUS_ANCHOR_ELAPSED = "focus_anchor_elapsed"
        const val KEY_FOCUS_ANCHOR_BOOT = "focus_anchor_boot"
        const val KEY_FOCUS_STRICT = "focus_strict"
        const val KEY_FOCUS_PACKAGES = "focus_packages"

        const val COOL_OFF_DURATION_MS = 24L * 60L * 60L * 1000L // 24 real hours
        const val UNLOCK_WINDOW_DURATION_MS = 15L * 60L * 1000L // 15 real minutes
        const val EMERGENCY_PASS_MAX_MS = 5L * 60L * 1000L // 5 minutes strictly
        private const val CLOCK_JUMP_TOLERANCE_MS = 5L * 60L * 1000L

        private val DATE_FMT = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        private val SHORT_DAY_FMT = SimpleDateFormat("EEE", Locale.US)
    }

    fun getBootCount(): Int {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        } catch (_: Exception) {
            0
        }
    }

    fun getResetHour(): Int = db.getMetaInt(KEY_RESET_HOUR, 0)
    fun getResetMinute(): Int = db.getMetaInt(KEY_RESET_MINUTE, 0)

    fun setResetTime(hour: Int, minute: Int) {
        db.putMeta(KEY_RESET_HOUR, hour.coerceIn(0, 23))
        db.putMeta(KEY_RESET_MINUTE, minute.coerceIn(0, 59))
        val anchorWall = db.getMetaLong(KEY_ANCHOR_WALL, System.currentTimeMillis())
        db.putMeta(KEY_NEXT_RESET_WALL, computeNextResetWall(anchorWall))
    }

    @Synchronized
    fun getCurrentDayKey(): String {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()

        var storedDay = db.getMeta(KEY_DAY_KEY, "")
        if (storedDay.isEmpty()) {
            storedDay = formatLogicalDayKey(nowWall)
            persistDayAnchor(storedDay, nowWall, nowElapsed, boot)
            return storedDay
        }

        val anchorWall = db.getMetaLong(KEY_ANCHOR_WALL, nowWall)
        val anchorElapsed = db.getMetaLong(KEY_ANCHOR_ELAPSED, nowElapsed)
        val anchorBoot = db.getMetaInt(KEY_ANCHOR_BOOT, boot)
        val nextResetWall = db.getMetaLong(KEY_NEXT_RESET_WALL, computeNextResetWall(anchorWall))
        val maxSeenWall = db.getMetaLong(KEY_MAX_SEEN_WALL, nowWall)

        if (nowWall > maxSeenWall) {
            db.putMeta(KEY_MAX_SEEN_WALL, nowWall)
        }

        val sameBoot = (boot == anchorBoot && nowElapsed >= anchorElapsed)
        val canRollOver: Boolean

        if (sameBoot) {
            val estimatedRealWall = anchorWall + (nowElapsed - anchorElapsed)
            val wallDrift = kotlin.math.abs(nowWall - estimatedRealWall)
            if (wallDrift > CLOCK_JUMP_TOLERANCE_MS) {
                db.putMeta(KEY_TAMPER_WALL, nowWall)
            }
            // BOTH real monotonic elapsed time AND wall clock must have passed next reset
            canRollOver = estimatedRealWall >= nextResetWall
        } else {
            // Device rebooted: trust forward rollover only if wall clock legitimately passed reset
            // and did not jump suspiciously far backward from maxSeenWall.
            val jumpedBack = nowWall < (maxSeenWall - CLOCK_JUMP_TOLERANCE_MS)
            if (jumpedBack) {
                db.putMeta(KEY_TAMPER_WALL, nowWall)
                canRollOver = false
            } else {
                canRollOver = nowWall >= nextResetWall
            }
        }

        if (canRollOver) {
            val effectiveWall = if (sameBoot) {
                anchorWall + (nowElapsed - anchorElapsed)
            } else {
                nowWall
            }
            val newDayKey = formatLogicalDayKey(effectiveWall)
            if (newDayKey != storedDay) {
                db.applyPendingRuleChanges()
                persistDayAnchor(newDayKey, effectiveWall, nowElapsed, boot)
                pruneHistory(newDayKey)
                db.putMeta(KEY_TAMPER_WALL, 0L)
                return newDayKey
            }
        }

        return storedDay
    }

    /**
     * Remaining milliseconds until the next genuine reset.
     */
    fun getMsUntilNextReset(): Long {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()

        val anchorWall = db.getMetaLong(KEY_ANCHOR_WALL, nowWall)
        val anchorElapsed = db.getMetaLong(KEY_ANCHOR_ELAPSED, nowElapsed)
        val anchorBoot = db.getMetaInt(KEY_ANCHOR_BOOT, boot)
        val nextResetWall = db.getMetaLong(KEY_NEXT_RESET_WALL, computeNextResetWall(nowWall))

        val effectiveNow = if (boot == anchorBoot && nowElapsed >= anchorElapsed) {
            anchorWall + (nowElapsed - anchorElapsed)
        } else {
            nowWall
        }
        return (nextResetWall - effectiveNow).coerceAtLeast(0L)
    }

    fun getLogicalDayStartWallMs(): Long {
        val cal = Calendar.getInstance()
        val resetH = getResetHour()
        val resetM = getResetMinute()
        val todayReset = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, resetH)
            set(Calendar.MINUTE, resetM)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return if (cal.timeInMillis >= todayReset.timeInMillis) {
            todayReset.timeInMillis
        } else {
            todayReset.add(Calendar.DAY_OF_YEAR, -1)
            todayReset.timeInMillis
        }
    }

    fun onSystemClockChanged() {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        val anchorWall = db.getMetaLong(KEY_ANCHOR_WALL, nowWall)
        val anchorElapsed = db.getMetaLong(KEY_ANCHOR_ELAPSED, nowElapsed)
        val anchorBoot = db.getMetaInt(KEY_ANCHOR_BOOT, boot)
        if (boot == anchorBoot && nowElapsed >= anchorElapsed) {
            val estimated = anchorWall + (nowElapsed - anchorElapsed)
            if (kotlin.math.abs(nowWall - estimated) > CLOCK_JUMP_TOLERANCE_MS) {
                db.putMeta(KEY_TAMPER_WALL, nowWall)
            }
        }
        // Snapshot cool-off, unlock window, and active focus session
        getCoolOffRemainingMs()
        getUnlockWindowRemainingMs()
        getFocusSessionState()
    }

    fun isTamperWarningActive(): Boolean {
        val t = db.getMetaLong(KEY_TAMPER_WALL, 0L)
        if (t <= 0L) return false
        return true
    }

    fun clearTamperWarning() {
        db.putMeta(KEY_TAMPER_WALL, 0L)
    }

    // --- One-time 5-min emergency pass ---
    fun getEmergencyPassRemainingMs(usage: DailyUsage): Long {
        if (!usage.emergencyPassUsed) return 0L
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        if (usage.emergencyPassBootCount == boot && usage.emergencyPassEndElapsed > 0L) {
            return (usage.emergencyPassEndElapsed - nowElapsed).coerceIn(0L, EMERGENCY_PASS_MAX_MS)
        }
        // If the phone rebooted mid-pass, do not reset or extend it; end it safely to avoid reboot bypass.
        return 0L
    }

    fun startEmergencyPass(dateKey: String, packageName: String): Boolean {
        val current = db.getUsage(dateKey, packageName)
        if (current.emergencyPassUsed) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        val updated = current.copy(
            emergencyPassUsed = true,
            emergencyPassEndElapsed = nowElapsed + EMERGENCY_PASS_MAX_MS,
            emergencyPassRemainingMs = EMERGENCY_PASS_MAX_MS,
            emergencyPassBootCount = boot
        )
        db.upsertUsage(updated)
        return true
    }

    // --- 24-hour Shield Cool-Off ---
    fun startCoolOff() {
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        db.putMeta(KEY_COOL_OFF_ACTIVE, true)
        db.putMeta(KEY_COOL_OFF_REMAINING, COOL_OFF_DURATION_MS)
        db.putMeta(KEY_COOL_OFF_ANCHOR_ELAPSED, nowElapsed)
        db.putMeta(KEY_COOL_OFF_ANCHOR_BOOT, boot)
    }

    fun cancelCoolOff() {
        db.putMeta(KEY_COOL_OFF_ACTIVE, false)
        db.putMeta(KEY_COOL_OFF_REMAINING, 0L)
        db.putMeta(KEY_COOL_OFF_ANCHOR_ELAPSED, 0L)
    }

    @Synchronized
    fun getCoolOffRemainingMs(): Long {
        if (!db.getMetaBool(KEY_COOL_OFF_ACTIVE, false)) return 0L
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        val anchorBoot = db.getMetaInt(KEY_COOL_OFF_ANCHOR_BOOT, boot)
        val anchorElapsed = db.getMetaLong(KEY_COOL_OFF_ANCHOR_ELAPSED, nowElapsed)
        val storedRemaining = db.getMetaLong(KEY_COOL_OFF_REMAINING, 0L)

        val remaining = if (boot == anchorBoot && nowElapsed >= anchorElapsed) {
            (storedRemaining - (nowElapsed - anchorElapsed)).coerceAtLeast(0L)
        } else {
            // Re-anchor after reboot without resetting or skipping remaining wait
            db.putMeta(KEY_COOL_OFF_ANCHOR_BOOT, boot)
            db.putMeta(KEY_COOL_OFF_ANCHOR_ELAPSED, nowElapsed)
            storedRemaining
        }

        if (remaining <= 0L) {
            // Cool-off completed! Open a 15-minute real-time unlock window.
            cancelCoolOff()
            startUnlockWindow()
            return 0L
        }

        // Periodically checkpoint remaining ms so reboots only lose at most seconds
        if (boot == anchorBoot && (nowElapsed - anchorElapsed) > 10_000L) {
            db.putMeta(KEY_COOL_OFF_REMAINING, remaining)
            db.putMeta(KEY_COOL_OFF_ANCHOR_ELAPSED, nowElapsed)
        }
        return remaining
    }

    fun isCoolOffActive(): Boolean = db.getMetaBool(KEY_COOL_OFF_ACTIVE, false) && getCoolOffRemainingMs() > 0L

    private fun startUnlockWindow() {
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        db.putMeta(KEY_UNLOCK_WINDOW_REMAINING, UNLOCK_WINDOW_DURATION_MS)
        db.putMeta(KEY_UNLOCK_WINDOW_ANCHOR_ELAPSED, nowElapsed)
        db.putMeta(KEY_UNLOCK_WINDOW_ANCHOR_BOOT, boot)
    }

    fun endUnlockWindow() {
        db.putMeta(KEY_UNLOCK_WINDOW_REMAINING, 0L)
        db.putMeta(KEY_UNLOCK_WINDOW_ANCHOR_ELAPSED, 0L)
    }

    @Synchronized
    fun getUnlockWindowRemainingMs(): Long {
        val storedRemaining = db.getMetaLong(KEY_UNLOCK_WINDOW_REMAINING, 0L)
        if (storedRemaining <= 0L) return 0L
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        val anchorBoot = db.getMetaInt(KEY_UNLOCK_WINDOW_ANCHOR_BOOT, boot)
        val anchorElapsed = db.getMetaLong(KEY_UNLOCK_WINDOW_ANCHOR_ELAPSED, nowElapsed)

        val remaining = if (boot == anchorBoot && nowElapsed >= anchorElapsed) {
            (storedRemaining - (nowElapsed - anchorElapsed)).coerceAtLeast(0L)
        } else {
            // Close unlock window cleanly if device reboots to prevent permanent bypass
            endUnlockWindow()
            0L
        }
        if (remaining <= 0L) {
            endUnlockWindow()
            return 0L
        }
        return remaining
    }

    fun isUnlockedWindow(): Boolean = getUnlockWindowRemainingMs() > 0L

    // --- Monotonic Quick Focus Session (immune to clock cheating & survives reboots) ---
    fun startFocusSession(
        label: String,
        durationMinutes: Int,
        packages: Set<String>,
        strictLock: Boolean
    ) {
        val totalMs = durationMinutes.coerceIn(1, 720) * 60_000L
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        db.putMeta(KEY_FOCUS_ACTIVE, true)
        db.putMeta(KEY_FOCUS_LABEL, label.ifBlank { "Focus" })
        db.putMeta(KEY_FOCUS_TOTAL_MS, totalMs)
        db.putMeta(KEY_FOCUS_REMAINING_MS, totalMs)
        db.putMeta(KEY_FOCUS_ANCHOR_ELAPSED, nowElapsed)
        db.putMeta(KEY_FOCUS_ANCHOR_BOOT, boot)
        db.putMeta(KEY_FOCUS_STRICT, strictLock)
        db.putMeta(KEY_FOCUS_PACKAGES, packages.joinToString(","))
    }

    fun endFocusSession() {
        db.putMeta(KEY_FOCUS_ACTIVE, false)
        db.putMeta(KEY_FOCUS_REMAINING_MS, 0L)
        db.putMeta(KEY_FOCUS_ANCHOR_ELAPSED, 0L)
    }

    @Synchronized
    fun getFocusSessionState(): FocusSessionState {
        if (!db.getMetaBool(KEY_FOCUS_ACTIVE, false)) {
            return FocusSessionState(false, "Focus", 0L, 0L, true, emptySet())
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = getBootCount()
        val anchorBoot = db.getMetaInt(KEY_FOCUS_ANCHOR_BOOT, boot)
        val anchorElapsed = db.getMetaLong(KEY_FOCUS_ANCHOR_ELAPSED, nowElapsed)
        val storedRemaining = db.getMetaLong(KEY_FOCUS_REMAINING_MS, 0L)
        val totalMs = db.getMetaLong(KEY_FOCUS_TOTAL_MS, storedRemaining).coerceAtLeast(1L)

        val remaining = if (boot == anchorBoot && nowElapsed >= anchorElapsed) {
            (storedRemaining - (nowElapsed - anchorElapsed)).coerceAtLeast(0L)
        } else {
            db.putMeta(KEY_FOCUS_ANCHOR_BOOT, boot)
            db.putMeta(KEY_FOCUS_ANCHOR_ELAPSED, nowElapsed)
            storedRemaining
        }

        if (remaining <= 0L) {
            endFocusSession()
            return FocusSessionState(false, "Focus", 0L, 0L, true, emptySet())
        }

        if (boot == anchorBoot && (nowElapsed - anchorElapsed) > 5_000L) {
            db.putMeta(KEY_FOCUS_REMAINING_MS, remaining)
            db.putMeta(KEY_FOCUS_ANCHOR_ELAPSED, nowElapsed)
        }

        val pkgsRaw = db.getMeta(KEY_FOCUS_PACKAGES, "")
        val pkgs = pkgsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return FocusSessionState(
            active = true,
            label = db.getMeta(KEY_FOCUS_LABEL, "Focus"),
            totalMs = totalMs,
            remainingMs = remaining,
            strictLock = db.getMetaBool(KEY_FOCUS_STRICT, true),
            packages = pkgs
        )
    }

    fun getLast7DayKeys(): List<Pair<String, String>> {
        val current = getCurrentDayKey()
        val baseDate = runCatching { DATE_FMT.parse(current) }.getOrNull() ?: Date()
        val cal = Calendar.getInstance().apply { time = baseDate }
        val result = mutableListOf<Pair<String, String>>()
        cal.add(Calendar.DAY_OF_YEAR, -6)
        repeat(7) {
            val d = cal.time
            result.add(DATE_FMT.format(d) to SHORT_DAY_FMT.format(d))
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return result
    }

    private fun persistDayAnchor(dayKey: String, wallMs: Long, elapsedMs: Long, boot: Int) {
        db.putMeta(KEY_DAY_KEY, dayKey)
        db.putMeta(KEY_ANCHOR_WALL, wallMs)
        db.putMeta(KEY_ANCHOR_ELAPSED, elapsedMs)
        db.putMeta(KEY_ANCHOR_BOOT, boot)
        db.putMeta(KEY_NEXT_RESET_WALL, computeNextResetWall(wallMs))
        db.putMeta(KEY_MAX_SEEN_WALL, wallMs)
    }

    private fun computeNextResetWall(fromWallMs: Long): Long {
        val resetH = getResetHour()
        val resetM = getResetMinute()
        val cal = Calendar.getInstance().apply {
            timeInMillis = fromWallMs
            set(Calendar.HOUR_OF_DAY, resetH)
            set(Calendar.MINUTE, resetM)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= fromWallMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun formatLogicalDayKey(wallMs: Long): String {
        val resetH = getResetHour()
        val resetM = getResetMinute()
        val cal = Calendar.getInstance().apply { timeInMillis = wallMs }
        val minsNow = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val minsReset = resetH * 60 + resetM
        if (minsNow < minsReset) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return DATE_FMT.format(cal.time)
    }

    private fun pruneHistory(currentDayKey: String) {
        val base = runCatching { DATE_FMT.parse(currentDayKey) }.getOrNull() ?: return
        val cal = Calendar.getInstance().apply { time = base }
        val keep = mutableSetOf<String>()
        repeat(14) {
            keep.add(DATE_FMT.format(cal.time))
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        db.pruneOldUsage(keep)
    }
}
