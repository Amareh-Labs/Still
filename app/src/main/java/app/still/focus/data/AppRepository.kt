package app.still.focus.data

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

class AppRepository(private val context: Context) {

    val db: StillDatabase = StillDatabase.get(context)
    val clock: ClockGuard = ClockGuard(context, db)

    companion object {
        const val KEY_SHIELD_ARMED = "shield_armed"
        const val KEY_BLOCK_SETTINGS = "block_settings"
        const val KEY_BLOCK_DATE_TIME = "block_date_time"
        const val KEY_ALLOW_GLOBAL_PASS = "allow_global_pass"
        const val KEY_ONBOARDING_DONE = "onboarding_done"

        private val SOCIAL_KEYWORDS = setOf(
            "instagram", "facebook", "fb.katana", "fb.lite", "twitter", "x.android",
            "threads", "snapchat", "reddit", "pinterest", "linkedin", "tumblr",
            "mastodon", "bluesky", "telegram", "whatsapp", "discord", "clubhouse",
            "vkontakte", "viber", "wechat", "line.android", "messenger", "orca"
        )
        private val VIDEO_KEYWORDS = setOf(
            "youtube", "tiktok", "musically", "trill", "netflix", "twitch",
            "disney", "primevideo", "hulu", "vimeo", "dailymotion", "reels",
            "kick", "aparat", "hbomax", "max", "crunchyroll"
        )
        private val EXCLUDED_PACKAGES = setOf(
            "app.still.focus",
            "com.android.systemui",
            "com.android.settings",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller"
        )

        @Volatile
        private var instance: AppRepository? = null

        fun get(context: Context): AppRepository =
            instance ?: synchronized(this) {
                instance ?: AppRepository(context.applicationContext).also { instance = it }
            }
    }

    fun getShieldState(): ShieldState {
        // Always ensure day rollover & timers are checked first
        clock.getCurrentDayKey()
        val coolOffRem = clock.getCoolOffRemainingMs()
        val unlockRem = clock.getUnlockWindowRemainingMs()
        return ShieldState(
            shieldArmed = db.getMetaBool(KEY_SHIELD_ARMED, true),
            blockSettings = db.getMetaBool(KEY_BLOCK_SETTINGS, true),
            blockDateTime = db.getMetaBool(KEY_BLOCK_DATE_TIME, true),
            allowGlobalPass = db.getMetaBool(KEY_ALLOW_GLOBAL_PASS, true),
            resetHour = clock.getResetHour(),
            resetMinute = clock.getResetMinute(),
            coolOffActive = coolOffRem > 0L,
            coolOffRemainingMs = coolOffRem,
            isUnlockedWindow = unlockRem > 0L,
            unlockedWindowRemainingMs = unlockRem,
            tamperWarning = clock.isTamperWarningActive(),
            onboardingDone = db.getMetaBool(KEY_ONBOARDING_DONE, false)
        )
    }

    fun setOnboardingDone(done: Boolean) = db.putMeta(KEY_ONBOARDING_DONE, done)
    fun setShieldArmed(armed: Boolean) = db.putMeta(KEY_SHIELD_ARMED, armed)
    fun setBlockSettings(block: Boolean) = db.putMeta(KEY_BLOCK_SETTINGS, block)
    fun setBlockDateTime(block: Boolean) = db.putMeta(KEY_BLOCK_DATE_TIME, block)
    fun setAllowGlobalPass(allow: Boolean) = db.putMeta(KEY_ALLOW_GLOBAL_PASS, allow)

    fun isShieldActivelyGuarding(): Boolean {
        val state = getShieldState()
        val focus = clock.getFocusSessionState()
        val hasFocusLock = focus.active && focus.strictLock && focus.packages.isNotEmpty()
        return state.shieldArmed && !state.isUnlockedWindow && (db.getAllRules().isNotEmpty() || hasFocusLock)
    }

    fun getActiveFocusState(): FocusSessionState = clock.getFocusSessionState()

    fun isBlockedByFocus(packageName: String): Boolean {
        val focus = clock.getFocusSessionState()
        return focus.active && packageName in focus.packages
    }

    fun saveLastFocusSelection(packages: Set<String>, minutes: Int, label: String, strict: Boolean) {
        db.putMeta("focus_last_packages", packages.joinToString(","))
        db.putMeta("focus_last_minutes", minutes.coerceIn(5, 240))
        db.putMeta("focus_last_label", label)
        db.putMeta("focus_last_strict", strict)
    }

    fun getLastFocusPackages(): Set<String> {
        val raw = db.getMeta("focus_last_packages", "")
        val parsed = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return parsed.ifEmpty { db.getAllRules().map { it.packageName }.toSet() }
    }

    fun getLastFocusMinutes(): Int = db.getMetaInt("focus_last_minutes", 45).coerceIn(5, 240)
    fun getLastFocusLabel(): String = db.getMeta("focus_last_label", "Study")
    fun getLastFocusStrict(): Boolean = db.getMetaBool("focus_last_strict", true)

    fun getGuardedAppItems(reconcileUsageStats: Boolean = true): List<GuardedAppItem> {
        val dayKey = clock.getCurrentDayKey()
        val rules = db.getAllRules()
        if (reconcileUsageStats && rules.isNotEmpty() && !clock.isTamperWarningActive()) {
            reconcileWithUsageStats(dayKey, rules.map { it.packageName }.toSet())
        }
        val usageMap = db.getAllUsageForDate(dayKey)
        val globalPassAllowed = db.getMetaBool(KEY_ALLOW_GLOBAL_PASS, true)

        return rules.map { rule ->
            val u = usageMap[rule.packageName] ?: DailyUsage(dayKey, rule.packageName)
            val usedMs = maxOf(u.usedMs, u.usageStatsFloorMs)
            val remainingMs = (rule.dailyLimitMs - usedMs).coerceAtLeast(0L)
            val passRem = clock.getEmergencyPassRemainingMs(u)
            val isPassActive = passRem > 0L && globalPassAllowed && rule.allowEmergencyPass
            val isLocked = (usedMs >= rule.dailyLimitMs) && !isPassActive
            GuardedAppItem(
                rule = rule,
                usedMs = usedMs,
                remainingMs = remainingMs,
                isLocked = isLocked,
                isPassActive = isPassActive,
                passRemainingMs = passRem,
                emergencyPassUsed = u.emergencyPassUsed,
                blockedAttempts = u.blockedAttempts
            )
        }.sortedWith(
            compareByDescending<GuardedAppItem> { it.isLocked }
                .thenByDescending { it.usedMs.toFloat() / it.rule.dailyLimitMs.coerceAtLeast(1L) }
                .thenBy { it.rule.appName.lowercase() }
        )
    }

    fun getGuardedAppItem(packageName: String): GuardedAppItem? {
        val rule = db.getRule(packageName) ?: return null
        val dayKey = clock.getCurrentDayKey()
        val u = db.getUsage(dayKey, packageName)
        val usedMs = maxOf(u.usedMs, u.usageStatsFloorMs)
        val remainingMs = (rule.dailyLimitMs - usedMs).coerceAtLeast(0L)
        val globalPassAllowed = db.getMetaBool(KEY_ALLOW_GLOBAL_PASS, true)
        val passRem = clock.getEmergencyPassRemainingMs(u)
        val isPassActive = passRem > 0L && globalPassAllowed && rule.allowEmergencyPass
        val isLocked = (usedMs >= rule.dailyLimitMs) && !isPassActive
        return GuardedAppItem(
            rule = rule,
            usedMs = usedMs,
            remainingMs = remainingMs,
            isLocked = isLocked,
            isPassActive = isPassActive,
            passRemainingMs = passRem,
            emergencyPassUsed = u.emergencyPassUsed,
            blockedAttempts = u.blockedAttempts
        )
    }

    /**
     * Save or update a rule respecting Strict Lock:
     * - New rules apply immediately.
     * - Tightening a limit, enabling strict lock, or disabling emergency pass applies immediately.
     * - Relaxing a limit when strictLock is active (and not in unlock window) is queued for tomorrow!
     * Returns true if applied immediately, false if queued for tomorrow.
     */
    fun saveRule(
        packageName: String,
        appName: String,
        limitMinutes: Int,
        strictLock: Boolean,
        allowEmergencyPass: Boolean,
        category: AppCategory
    ): SaveRuleResult {
        val clampedLimit = limitMinutes.coerceIn(1, 240)
        val existing = db.getRule(packageName)
        val unlockedWindow = clock.isUnlockedWindow()

        if (existing == null) {
            val rule = AppRule(
                packageName = packageName,
                appName = appName,
                dailyLimitMin = clampedLimit,
                pendingLimitMin = null,
                pendingDelete = false,
                strictLock = strictLock,
                allowEmergencyPass = allowEmergencyPass,
                category = category
            )
            db.upsertRule(rule)
            // Seed today's real UsageStats floor so pre-existing scrolling counts honestly
            if (!clock.isTamperWarningActive()) {
                val dayKey = clock.getCurrentDayKey()
                reconcileWithUsageStats(dayKey, setOf(packageName))
            }
            return SaveRuleResult.APPLIED_IMMEDIATELY
        }

        if (!existing.strictLock || unlockedWindow) {
            db.upsertRule(
                existing.copy(
                    appName = appName,
                    dailyLimitMin = clampedLimit,
                    pendingLimitMin = null,
                    pendingDelete = false,
                    strictLock = strictLock,
                    allowEmergencyPass = allowEmergencyPass,
                    category = category
                )
            )
            return SaveRuleResult.APPLIED_IMMEDIATELY
        }

        // Existing strict rule: tightening applies immediately; loosening queues for tomorrow!
        val effectiveLimit = minOf(existing.dailyLimitMin, clampedLimit)
        val queuedLimit = if (clampedLimit > existing.dailyLimitMin) clampedLimit else null
        val effectiveStrict = true // cannot turn off strictLock mid-day
        val effectivePass = existing.allowEmergencyPass && allowEmergencyPass // can tighten to false, not loosen to true

        db.upsertRule(
            existing.copy(
                appName = appName,
                dailyLimitMin = effectiveLimit,
                pendingLimitMin = queuedLimit,
                pendingDelete = false,
                strictLock = effectiveStrict,
                allowEmergencyPass = effectivePass,
                category = category
            )
        )
        return if (queuedLimit != null || (allowEmergencyPass && !existing.allowEmergencyPass) || !strictLock) {
            SaveRuleResult.QUEUED_FOR_TOMORROW
        } else {
            SaveRuleResult.APPLIED_IMMEDIATELY
        }
    }

    /**
     * Request deleting a rule. If strict lock is active (and not in unlock window), schedules removal for tomorrow.
     */
    fun removeRule(packageName: String): SaveRuleResult {
        val existing = db.getRule(packageName) ?: return SaveRuleResult.APPLIED_IMMEDIATELY
        if (!existing.strictLock || clock.isUnlockedWindow()) {
            db.deleteRule(packageName)
            return SaveRuleResult.APPLIED_IMMEDIATELY
        }
        db.upsertRule(existing.copy(pendingDelete = true))
        return SaveRuleResult.QUEUED_FOR_TOMORROW
    }

    fun cancelPendingDelete(packageName: String) {
        val existing = db.getRule(packageName) ?: return
        db.upsertRule(existing.copy(pendingDelete = false))
    }

    fun addUsageMs(packageName: String, deltaMs: Long) {
        if (deltaMs <= 0L) return
        val dayKey = clock.getCurrentDayKey()
        val u = db.getUsage(dayKey, packageName)
        db.upsertUsage(u.copy(usedMs = u.usedMs + deltaMs))
    }

    fun incrementBlockedAttempt(packageName: String): Int {
        val dayKey = clock.getCurrentDayKey()
        val u = db.getUsage(dayKey, packageName)
        val next = u.blockedAttempts + 1
        db.upsertUsage(u.copy(blockedAttempts = next))
        return next
    }

    fun incrementProtectionAttempt(): Int {
        val dayKey = clock.getCurrentDayKey()
        val key = "protection_attempts_$dayKey"
        val next = db.getMetaInt(key, 0) + 1
        db.putMeta(key, next)
        return next
    }

    fun getProtectionAttempts(): Int {
        val dayKey = clock.getCurrentDayKey()
        return db.getMetaInt("protection_attempts_$dayKey", 0).coerceAtLeast(1)
    }

    fun getTodayBlockedAttempts(): Int {
        val dayKey = clock.getCurrentDayKey()
        return db.getTotalBlockedAttemptsForDate(dayKey)
    }

    fun getWeeklyTotals(): List<DayTotal> {
        val today = clock.getCurrentDayKey()
        return clock.getLast7DayKeys().map { (key, shortDay) ->
            val ms = db.getTotalUsedForDate(key)
            DayTotal(
                dateKey = key,
                dayShort = shortDay,
                totalMinutes = (ms / 60_000L).toInt(),
                isToday = key == today
            )
        }
    }

    fun getPackageWeeklyTotals(packageName: String): List<DayTotal> {
        val today = clock.getCurrentDayKey()
        return clock.getLast7DayKeys().map { (key, shortDay) ->
            val ms = db.getTotalUsedForPackageOnDate(key, packageName)
            DayTotal(
                dateKey = key,
                dayShort = shortDay,
                totalMinutes = (ms / 60_000L).toInt(),
                isToday = key == today
            )
        }
    }

    fun getInstalledApps(includeUsage: Boolean = true): List<InstalledAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }

        val rulesMap = db.getAllRules().associateBy { it.packageName }
        val dayKey = clock.getCurrentDayKey()
        val localUsage = db.getAllUsageForDate(dayKey)
        val systemUsage = if (includeUsage) queryTodayUsageMap() else emptyMap()

        val seen = mutableSetOf<String>()
        val results = mutableListOf<InstalledAppInfo>()

        for (ri in resolveInfos) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg in EXCLUDED_PACKAGES || !seen.add(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            if (label.isBlank()) continue
            val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val category = classifyApp(pkg, label, appInfo)
            val rule = rulesMap[pkg]
            val localMs = localUsage[pkg]?.let { maxOf(it.usedMs, it.usageStatsFloorMs) } ?: 0L
            val sysMs = systemUsage[pkg] ?: 0L
            results.add(
                InstalledAppInfo(
                    packageName = pkg,
                    appName = label,
                    category = category,
                    todayUsedMs = maxOf(localMs, sysMs),
                    rule = rule
                )
            )
        }

        return results.sortedWith(
            compareByDescending<InstalledAppInfo> { it.rule != null }
                .thenByDescending { it.todayUsedMs }
                .thenBy { it.appName.lowercase() }
        )
    }

    fun getTodayUsageForPackage(packageName: String): Long {
        val dayKey = clock.getCurrentDayKey()
        val u = db.getUsage(dayKey, packageName)
        val sys = queryTodayUsageMap()[packageName] ?: 0L
        return maxOf(u.usedMs, u.usageStatsFloorMs, sys)
    }

    fun reconcileWithUsageStats(dayKey: String, packages: Set<String>) {
        if (packages.isEmpty()) return
        val sysMap = queryTodayUsageMap(packages)
        for (pkg in packages) {
            val sysMs = sysMap[pkg] ?: 0L
            if (sysMs > 0L) {
                val existing = db.getUsage(dayKey, pkg)
                if (sysMs > existing.usageStatsFloorMs) {
                    db.upsertUsage(existing.copy(usageStatsFloorMs = sysMs))
                }
            }
        }
    }

    /**
     * Accurately sums today's foreground time using UsageEvents since logical day start.
     */
    fun queryTodayUsageMap(filterPackages: Set<String>? = null): Map<String, Long> {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyMap()
        val startMs = clock.getLogicalDayStartWallMs()
        val endMs = System.currentTimeMillis()
        if (endMs <= startMs) return emptyMap()

        val totals = mutableMapOf<String, Long>()
        val openStarts = mutableMapOf<String, Long>()
        var lastActivePkg: String? = null
        var lastActiveStart: Long = 0L

        try {
            val events = usm.queryEvents(startMs, endMs) ?: return emptyMap()
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val pkg = event.packageName ?: continue
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        if (filterPackages == null || pkg in filterPackages) {
                            if (!openStarts.containsKey(pkg)) {
                                openStarts[pkg] = event.timeStamp
                            }
                            lastActivePkg = pkg
                            lastActiveStart = event.timeStamp
                        } else {
                            // Another app came to foreground; clear ongoing pointer
                            lastActivePkg = null
                        }
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED,
                    UsageEvents.Event.ACTIVITY_STOPPED -> {
                        if (pkg == lastActivePkg) {
                            lastActivePkg = null
                        }
                        val s = openStarts.remove(pkg)
                        if (s != null && event.timeStamp > s) {
                            totals[pkg] = (totals[pkg] ?: 0L) + (event.timeStamp - s)
                        }
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        // Screen turned off; close any open session at screen-off time
                        lastActivePkg = null
                        for ((openPkg, s) in openStarts) {
                            if (event.timeStamp > s) {
                                totals[openPkg] = (totals[openPkg] ?: 0L) + (event.timeStamp - s)
                            }
                        }
                        openStarts.clear()
                    }
                }
            }
            // Count the live currently-open foreground session (capped safely at 2h)
            val activePkg = lastActivePkg
            if (activePkg != null && lastActiveStart > 0L && endMs > lastActiveStart) {
                val tail = (endMs - lastActiveStart).coerceAtMost(2L * 60L * 60L * 1000L)
                totals[activePkg] = (totals[activePkg] ?: 0L) + tail
            }
        } catch (_: Exception) {
            return emptyMap()
        }
        return totals
    }

    private fun classifyApp(pkg: String, label: String, info: ApplicationInfo?): AppCategory {
        val lower = "$pkg ${label.lowercase()}"
        if (SOCIAL_KEYWORDS.any { lower.contains(it) }) return AppCategory.SOCIAL
        if (VIDEO_KEYWORDS.any { lower.contains(it) }) return AppCategory.VIDEO
        if (info != null) {
            when (info.category) {
                ApplicationInfo.CATEGORY_SOCIAL -> return AppCategory.SOCIAL
                ApplicationInfo.CATEGORY_VIDEO -> return AppCategory.VIDEO
                ApplicationInfo.CATEGORY_GAME -> return AppCategory.GAMES
            }
        }
        if (lower.contains("game") || lower.contains("play.games") || lower.contains("clash") || lower.contains("pubg")) {
            return AppCategory.GAMES
        }
        return AppCategory.OTHER
    }
}

enum class SaveRuleResult {
    APPLIED_IMMEDIATELY,
    QUEUED_FOR_TOMORROW
}
