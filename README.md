<div align="center">

<img src="./docs/cover.jpg" alt="Still — Amareh Labs" width="820" />

# Still — Daily App Limiter & Anti-Bypass Shield

**A calm, strict Android app limiter built by [Amareh Labs](https://github.com/Amareh-Labs) to help you stop doomscrolling and actually stick to your daily screen-time limits.**

[![Latest Release](https://img.shields.io/github/v/release/Amareh-Labs/Still?label=Download%20APK&color=f9d824&style=for-the-badge)](https://github.com/Amareh-Labs/Still/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--34)-2f4a3e?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Amareh-Labs/Still/releases/latest)
[![Privacy](https://img.shields.io/badge/100%25-Offline%20%26%20Private-0d0d0d?style=for-the-badge)](https://github.com/Amareh-Labs/Still)

</div>

---

## Why Still

Most screen-time apps ask nicely and hand you a *"15 more minutes"* button the moment impulse kicks in. **Still** takes the opposite approach:

- **Per-app daily limits for any app** — works across all installed apps (Instagram, TikTok, YouTube, X, Reddit, games, browsers, and more) with live search and category filters.
- **Hard instant lockout** — the second your daily allowance hits zero, a calm dark-charcoal lock screen appears immediately over the app with a live countdown until tomorrow's reset.
- **One-time 5-minute emergency pass** — strictly capped at once per app per day (max 5 minutes, with an intentional 3-second pause before activating). You can also disable passes completely for maximum strictness.
- **Strict rule locking** — tightening a limit applies immediately; increasing a limit or removing a rule is queued until tomorrow.
- **Anti-uninstall & anti-tamper Shield** — blocks uninstalling Still, opening Still's App Info / Force Stop / Clear Data, disabling Device Admin, toggling Accessibility, and editing Date & Time while your limits are active.
- **Clock-cheat resistant** — daily resets, 5-minute emergency passes, and the 24-hour cool-off timer are anchored to monotonic elapsed time (`SystemClock.elapsedRealtime()`) and `BOOT_COUNT`, so changing your phone's clock won't bypass locks.
- **Mature exit path (24-hour cool-off)** — if you genuinely need to remove Still, start a real-time 24-hour cool-off inside the `Shield` tab; when it finishes, protections pause for 15 minutes.
- **Warm editorial UI with Dark Mode** — tactile Linen & Botanical light theme plus a warm Espresso dark theme (`System` / `Light` / `Dark` switch right inside `Shield`).
- **Zero internet, zero tracking** — Still requests **no `INTERNET` permission** at all. Every statistic stays strictly on your device.

---

## Download & Install (Android APK)

1. Head to **[Releases](https://github.com/Amareh-Labs/Still/releases/latest)** and download **`Still-v1.2.0.apk`**.
2. Install the APK on any Android 8.0+ device.
3. On first launch, enable the 4 one-time Android guards so enforcement works reliably:
   - **Usage Access** — reconciles today's real screen time per app
   - **App Guard Service** (`Accessibility`) — detects app launches and blocks tampering in Settings
   - **Display Over Apps** — shows the full lock message instantaneously over any app
   - **Uninstall Lock** (`Device Admin`) — stops casual uninstallation
   *(On Android 13+, if Accessibility shows "Restricted setting", enable it once via `Settings → Apps → Still → ⋮ → Allow restricted settings`.)*
4. Pick your apps in the **Apps** tab, set your daily limit, and let Still hold the line.

---

## Architecture

- **Language & SDK:** Native Kotlin · Android SDK 34 (`minSdk 26`) · ViewBinding · SQLite (WAL)
- `data/StillDatabase.kt` — zero-dependency local persistence for rules, daily usage, and state
- `data/ClockGuard.kt` — monotonic anti-tamper day rollover, 5-min pass, and 24-hour cool-off timers
- `data/AppRepository.kt` — installed app discovery, categorization, `UsageStatsManager` reconciliation, and strict-rule queueing
- `service/StillAccessibilityService.kt` — real-time foreground watcher and Settings tamper guard (zero sticky status-bar notification)
- `service/OverlayBlocker.kt` — interactive `TYPE_APPLICATION_OVERLAY` blocker screen for both daily limits and uninstall lockouts
- `service/StillDeviceAdminReceiver.kt` — minimal Device Admin receiver preventing impulsive uninstallation
- `service/SystemEventReceiver.kt` — handles boot, package updates, clock/timezone changes, and daily reset alarms
- `ui/` — `SplashActivity` (`Amareh Labs` → `Still`), `OnboardingActivity`, `MainActivity`, `TodayFragment`, `AppsFragment`, `ShieldFragment`, `LockActivity`, and custom Canvas views (`DailyRingView`, `RuleProgressView`, `WeeklyBarChartView`)

---

## Honest Platform Note

On non-rooted Android devices, no app can block OS-level **Safe Mode**, **ADB**, or a **Factory Reset**. Still closes every everyday impulsive bypass (uninstall, Force Stop, Clear Data, Device Admin, Accessibility, clock jumps, reboots, and mid-day limit edits).

---

<div align="center">

Crafted with care by **Amareh Labs**

</div>
