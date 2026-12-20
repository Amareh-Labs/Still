package app.still.focus.util

import java.util.Locale

object TimeFormat {

    fun minutesShort(totalMinutes: Int): String {
        val m = totalMinutes.coerceAtLeast(0)
        val h = m / 60
        val rem = m % 60
        return when {
            h > 0 && rem > 0 -> "${h}h ${rem}m"
            h > 0 -> "${h}h"
            else -> "${rem}m"
        }
    }

    fun msShort(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val totalMin = totalSec / 60L
        val h = totalMin / 60L
        val m = totalMin % 60L
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            totalMin > 0 -> "${totalMin}m"
            totalSec > 0 -> "${totalSec}s"
            else -> "0m"
        }
    }

    fun msCompactCountdown(ms: Long): String {
        val totalSec = ((ms.coerceAtLeast(0L) + 999L) / 1000L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun msLongCountdown(ms: Long): String {
        val totalSec = ((ms.coerceAtLeast(0L) + 999L) / 1000L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun clockTime(hour: Int, minute: Int): String {
        return when {
            hour == 0 && minute == 0 -> "midnight"
            else -> String.format(Locale.US, "%02d:%02d", hour, minute)
        }
    }

    fun resetLabel(hour: Int, minute: Int): String {
        return if (hour == 0 && minute == 0) "00:00"
        else String.format(Locale.US, "%02d:%02d", hour, minute)
    }
}
