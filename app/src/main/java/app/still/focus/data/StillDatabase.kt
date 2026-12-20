package app.still.focus.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class StillDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS app_rules (
                package_name TEXT PRIMARY KEY,
                app_name TEXT NOT NULL,
                daily_limit_min INTEGER NOT NULL,
                pending_limit_min INTEGER,
                pending_delete INTEGER NOT NULL DEFAULT 0,
                strict_lock INTEGER NOT NULL DEFAULT 1,
                allow_emergency_pass INTEGER NOT NULL DEFAULT 1,
                category TEXT NOT NULL DEFAULT 'OTHER',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_usage (
                date_key TEXT NOT NULL,
                package_name TEXT NOT NULL,
                used_ms INTEGER NOT NULL DEFAULT 0,
                usage_stats_floor_ms INTEGER NOT NULL DEFAULT 0,
                emergency_pass_used INTEGER NOT NULL DEFAULT 0,
                emergency_pass_end_elapsed INTEGER NOT NULL DEFAULT 0,
                emergency_pass_remaining_ms INTEGER NOT NULL DEFAULT 0,
                emergency_pass_boot_count INTEGER NOT NULL DEFAULT -1,
                blocked_attempts INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (date_key, package_name)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS meta_state (
                k TEXT PRIMARY KEY,
                v TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Fresh v1 schema
    }

    // --- Meta helpers ---
    fun getMeta(key: String, default: String = ""): String {
        readableDatabase.rawQuery("SELECT v FROM meta_state WHERE k = ?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else default
        }
    }

    fun getMetaLong(key: String, default: Long = 0L): Long =
        getMeta(key, "").toLongOrNull() ?: default

    fun getMetaInt(key: String, default: Int = 0): Int =
        getMeta(key, "").toIntOrNull() ?: default

    fun getMetaBool(key: String, default: Boolean = false): Boolean =
        when (getMeta(key, "")) {
            "1", "true" -> true
            "0", "false" -> false
            else -> default
        }

    fun putMeta(key: String, value: String) {
        val cv = ContentValues().apply {
            put("k", key)
            put("v", value)
        }
        writableDatabase.insertWithOnConflict("meta_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun putMeta(key: String, value: Long) = putMeta(key, value.toString())
    fun putMeta(key: String, value: Int) = putMeta(key, value.toString())
    fun putMeta(key: String, value: Boolean) = putMeta(key, if (value) "1" else "0")

    // --- Rules ---
    fun getAllRules(): List<AppRule> {
        val list = mutableListOf<AppRule>()
        readableDatabase.rawQuery(
            "SELECT package_name, app_name, daily_limit_min, pending_limit_min, pending_delete, strict_lock, allow_emergency_pass, category, created_at FROM app_rules ORDER BY app_name COLLATE NOCASE ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val pending = if (c.isNull(3)) null else c.getInt(3)
                val cat = runCatching { AppCategory.valueOf(c.getString(7)) }.getOrDefault(AppCategory.OTHER)
                list.add(
                    AppRule(
                        packageName = c.getString(0),
                        appName = c.getString(1),
                        dailyLimitMin = c.getInt(2),
                        pendingLimitMin = pending,
                        pendingDelete = c.getInt(4) == 1,
                        strictLock = c.getInt(5) == 1,
                        allowEmergencyPass = c.getInt(6) == 1,
                        category = cat,
                        createdAt = c.getLong(8)
                    )
                )
            }
        }
        return list
    }

    fun getRule(packageName: String): AppRule? {
        readableDatabase.rawQuery(
            "SELECT package_name, app_name, daily_limit_min, pending_limit_min, pending_delete, strict_lock, allow_emergency_pass, category, created_at FROM app_rules WHERE package_name = ?",
            arrayOf(packageName)
        ).use { c ->
            if (!c.moveToFirst()) return null
            val pending = if (c.isNull(3)) null else c.getInt(3)
            val cat = runCatching { AppCategory.valueOf(c.getString(7)) }.getOrDefault(AppCategory.OTHER)
            return AppRule(
                packageName = c.getString(0),
                appName = c.getString(1),
                dailyLimitMin = c.getInt(2),
                pendingLimitMin = pending,
                pendingDelete = c.getInt(4) == 1,
                strictLock = c.getInt(5) == 1,
                allowEmergencyPass = c.getInt(6) == 1,
                category = cat,
                createdAt = c.getLong(8)
            )
        }
    }

    fun upsertRule(rule: AppRule) {
        val cv = ContentValues().apply {
            put("package_name", rule.packageName)
            put("app_name", rule.appName)
            put("daily_limit_min", rule.dailyLimitMin)
            if (rule.pendingLimitMin != null) put("pending_limit_min", rule.pendingLimitMin)
            else putNull("pending_limit_min")
            put("pending_delete", if (rule.pendingDelete) 1 else 0)
            put("strict_lock", if (rule.strictLock) 1 else 0)
            put("allow_emergency_pass", if (rule.allowEmergencyPass) 1 else 0)
            put("category", rule.category.name)
            put("created_at", rule.createdAt)
        }
        writableDatabase.insertWithOnConflict("app_rules", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteRule(packageName: String) {
        writableDatabase.delete("app_rules", "package_name = ?", arrayOf(packageName))
    }

    fun applyPendingRuleChanges() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM app_rules WHERE pending_delete = 1")
            db.execSQL("UPDATE app_rules SET daily_limit_min = pending_limit_min, pending_limit_min = NULL WHERE pending_limit_min IS NOT NULL")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // --- Daily Usage ---
    fun getUsage(dateKey: String, packageName: String): DailyUsage {
        readableDatabase.rawQuery(
            """
            SELECT date_key, package_name, used_ms, usage_stats_floor_ms,
                   emergency_pass_used, emergency_pass_end_elapsed,
                   emergency_pass_remaining_ms, emergency_pass_boot_count,
                   blocked_attempts
            FROM daily_usage WHERE date_key = ? AND package_name = ?
            """.trimIndent(),
            arrayOf(dateKey, packageName)
        ).use { c ->
            if (!c.moveToFirst()) return DailyUsage(dateKey = dateKey, packageName = packageName)
            return DailyUsage(
                dateKey = c.getString(0),
                packageName = c.getString(1),
                usedMs = c.getLong(2),
                usageStatsFloorMs = c.getLong(3),
                emergencyPassUsed = c.getInt(4) == 1,
                emergencyPassEndElapsed = c.getLong(5),
                emergencyPassRemainingMs = c.getLong(6),
                emergencyPassBootCount = c.getInt(7),
                blockedAttempts = c.getInt(8)
            )
        }
    }

    fun upsertUsage(usage: DailyUsage) {
        val cv = ContentValues().apply {
            put("date_key", usage.dateKey)
            put("package_name", usage.packageName)
            put("used_ms", usage.usedMs)
            put("usage_stats_floor_ms", usage.usageStatsFloorMs)
            put("emergency_pass_used", if (usage.emergencyPassUsed) 1 else 0)
            put("emergency_pass_end_elapsed", usage.emergencyPassEndElapsed)
            put("emergency_pass_remaining_ms", usage.emergencyPassRemainingMs)
            put("emergency_pass_boot_count", usage.emergencyPassBootCount)
            put("blocked_attempts", usage.blockedAttempts)
        }
        writableDatabase.insertWithOnConflict("daily_usage", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllUsageForDate(dateKey: String): Map<String, DailyUsage> {
        val map = mutableMapOf<String, DailyUsage>()
        readableDatabase.rawQuery(
            """
            SELECT date_key, package_name, used_ms, usage_stats_floor_ms,
                   emergency_pass_used, emergency_pass_end_elapsed,
                   emergency_pass_remaining_ms, emergency_pass_boot_count,
                   blocked_attempts
            FROM daily_usage WHERE date_key = ?
            """.trimIndent(),
            arrayOf(dateKey)
        ).use { c ->
            while (c.moveToNext()) {
                val u = DailyUsage(
                    dateKey = c.getString(0),
                    packageName = c.getString(1),
                    usedMs = c.getLong(2),
                    usageStatsFloorMs = c.getLong(3),
                    emergencyPassUsed = c.getInt(4) == 1,
                    emergencyPassEndElapsed = c.getLong(5),
                    emergencyPassRemainingMs = c.getLong(6),
                    emergencyPassBootCount = c.getInt(7),
                    blockedAttempts = c.getInt(8)
                )
                map[u.packageName] = u
            }
        }
        return map
    }

    fun getTotalUsedForDate(dateKey: String): Long {
        readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(MAX(used_ms, usage_stats_floor_ms)), 0) FROM daily_usage WHERE date_key = ?",
            arrayOf(dateKey)
        ).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    fun getTotalUsedForPackageOnDate(dateKey: String, packageName: String): Long {
        readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(used_ms, usage_stats_floor_ms), 0) FROM daily_usage WHERE date_key = ? AND package_name = ?",
            arrayOf(dateKey, packageName)
        ).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    fun getTotalBlockedAttemptsForDate(dateKey: String): Int {
        readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(blocked_attempts), 0) FROM daily_usage WHERE date_key = ?",
            arrayOf(dateKey)
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun pruneOldUsage(keepDateKeys: Set<String>) {
        if (keepDateKeys.isEmpty()) return
        val placeholders = keepDateKeys.joinToString(",") { "?" }
        writableDatabase.delete(
            "daily_usage",
            "date_key NOT IN ($placeholders)",
            keepDateKeys.toTypedArray()
        )
    }

    companion object {
        private const val DB_NAME = "still_focus.db"
        private const val DB_VERSION = 1

        @Volatile
        private var instance: StillDatabase? = null

        fun get(context: Context): StillDatabase =
            instance ?: synchronized(this) {
                instance ?: StillDatabase(context).also { instance = it }
            }
    }
}
