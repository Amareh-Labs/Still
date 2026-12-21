package app.still.focus.data

enum class AppCategory(val label: String) {
    ALL("All"),
    GUARDED("Guarded"),
    SOCIAL("Social"),
    VIDEO("Video"),
    GAMES("Games"),
    OTHER("Other")
}

data class AppRule(
    val packageName: String,
    val appName: String,
    val dailyLimitMin: Int,
    val pendingLimitMin: Int? = null,
    val pendingDelete: Boolean = false,
    val strictLock: Boolean = true,
    val allowEmergencyPass: Boolean = true,
    val category: AppCategory = AppCategory.OTHER,
    val createdAt: Long = System.currentTimeMillis()
) {
    val dailyLimitMs: Long get() = dailyLimitMin * 60_000L
}

data class DailyUsage(
    val dateKey: String,
    val packageName: String,
    val usedMs: Long = 0L,
    val usageStatsFloorMs: Long = 0L,
    val emergencyPassUsed: Boolean = false,
    val emergencyPassEndElapsed: Long = 0L,
    val emergencyPassRemainingMs: Long = 0L,
    val emergencyPassBootCount: Int = -1,
    val blockedAttempts: Int = 0
)

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val todayUsedMs: Long,
    val rule: AppRule?
)

data class GuardedAppItem(
    val rule: AppRule,
    val usedMs: Long,
    val remainingMs: Long,
    val isLocked: Boolean,
    val isPassActive: Boolean,
    val passRemainingMs: Long,
    val emergencyPassUsed: Boolean,
    val blockedAttempts: Int
)

data class DayTotal(
    val dateKey: String,
    val dayShort: String,
    val totalMinutes: Int,
    val isToday: Boolean
)

data class ShieldState(
    val shieldArmed: Boolean,
    val blockSettings: Boolean,
    val blockDateTime: Boolean,
    val allowGlobalPass: Boolean,
    val resetHour: Int,
    val resetMinute: Int,
    val coolOffActive: Boolean,
    val coolOffRemainingMs: Long,
    val isUnlockedWindow: Boolean,
    val unlockedWindowRemainingMs: Long,
    val tamperWarning: Boolean,
    val onboardingDone: Boolean
) {
    val isProtectionLocked: Boolean
        get() = shieldArmed && !isUnlockedWindow
}

enum class BlockReason {
    LIMIT_REACHED,
    FOCUS_SESSION,
    TAMPER_APP_INFO,
    TAMPER_DEVICE_ADMIN,
    TAMPER_ACCESSIBILITY,
    TAMPER_DATE_TIME
}

data class FocusSessionState(
    val active: Boolean,
    val label: String,
    val totalMs: Long,
    val remainingMs: Long,
    val strictLock: Boolean,
    val packages: Set<String>
)
