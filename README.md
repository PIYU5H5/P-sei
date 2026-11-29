# Shoki

A minimalist, ultra-fast, distraction-free Android home launcher built in native Kotlin.

Designed to stay lightweight, 100% offline (`INTERNET` permission omitted), and responsive across Android 8.0+ devices (Samsung One UI, Google Pixel, Xiaomi MIUI/HyperOS, Oppo/Realme ColorOS, OnePlus OxygenOS, vivo Funtouch OS, Motorola, Nothing, etc.).

---

## Specifications & Constraints

| Metric / Parameter | Value |
| :--- | :--- |
| **Application ID** | `com.shoki.launcher` |
| **Language** | Kotlin (JVM 17) |
| **UI Framework** | Plain XML Views + ViewBinding |
| **Network Permission** | **None** (`android.permission.INTERNET` is omitted, 100% offline) |
| **Min SDK / Target SDK** | `minSdk 26` (Android 8.0), `targetSdk 34` (Android 14) |
| **Allowed Dependencies** | `androidx.core:core-ktx:1.12.0`, `androidx.appcompat:appcompat:1.6.1`, `androidx.recyclerview:recyclerview:1.3.2`, `com.android.billingclient:billing-ktx:7.1.1` |
| **Forbidden Libraries** | No Jetpack Compose, No Material Components |
| **Release Optimization** | R8 full mode shrinking + resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`) |

---

## Project Architecture & File Tree

```
Launcher/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── app/
│   ├── build.gradle.kts
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/shoki/launcher/
│       │   ├── ShokiApp.kt
│       │   ├── MainActivity.kt
│       │   ├── LauncherActivity.kt
│       │   ├── SettingsActivity.kt
│       │   ├── HiddenAppsActivity.kt
│       │   ├── billing/
│       │   │   └── BillingManager.kt
│       │   ├── data/
│       │   │   ├── AppModel.kt
│       │   │   ├── AppRepository.kt
│       │   │   ├── CalendarEventModel.kt
│       │   │   ├── CalendarRepository.kt
│       │   │   ├── DailyFocusItem.kt
│       │   │   ├── Prefs.kt
│       │   │   └── UsageHelper.kt
│       │   ├── service/
│       │   │   ├── AppLimitMonitorService.kt
│       │   │   ├── BootReceiver.kt
│       │   │   └── DuolingoNotificationListener.kt
│       │   └── ui/
│       │       ├── AppLimitDialogHelper.kt
│       │       ├── AppListAdapter.kt
│       │       ├── BreathingBackdropView.kt
│       │       ├── GestureHandler.kt
│       │       ├── HiddenAppsAdapter.kt
│       │       └── InsetsUtils.kt
│       └── res/
│           ├── drawable/
│           ├── layout/
│           ├── mipmap-*/
│           ├── values/
│           └── values-night/
└── README.md
```

---

## Features

### 1. Home Screen
- **Curated Themes**: AMOLED Pure Black Dark, Light, Sepia, Forest, Charcoal, Cyber, plus optional system dark mode following and live device wallpaper display.
- **Large Native Clock & Date**: Powered by Android's `TextClock`.
- **Daily Screen-Time Glance**: Optional screen-time summary beneath the date (`UsageStatsManager` aligned with device local midnight).
- **Daily Focus / Intent**: Optional up to 3 priority daily focus items directly on the home screen.
- **Configurable Home Slots**: 0 to 8 app slots with adaptive sizing for tall and compact screens, tap-to-launch, and long-press reassignment.
- **Bottom Shortcuts**: Configurable bottom-left (Phone), bottom-right (Camera), and `•••` Settings button.
- **Shoki Pro Widgets**:
  - **Google Calendar Daily Events**: Displays today's events beneath the date (`READ_CALENDAR`).
  - **Duolingo Streak Widget**: Displays your streak count and flame status next to the date, with optional automatic notification sync (`Shoki Duolingo Sync`).

### 2. App Drawer & Focus Guardrails
- **Text-Only Design**: Fast, distraction-free typography list with `RecyclerView`.
- **Instant Search & Keyboard Options**: Real-time filtering, optional auto-open keyboard, and optional auto-launch on a single search result.
- **App Management (Long-Press)**: Rename, Hide/Unhide (`HiddenAppsActivity`), App Info, Uninstall, and **App Screen-Time Limits** (Shoki Pro) enforced with `AppLimitMonitorService`, mindful pause delays, and gentle lockouts.

### 3. Gestures
- **Swipe Up**: Open app drawer.
- **Swipe Down**: Expand notification shade (`EXPAND_STATUS_BAR`).
- **Swipe Left / Right**: Launch configured custom shortcut apps.

---

## Build Instructions

### Prerequisites
- JDK 17
- Android SDK with Platform 34

### Building via Gradle
```bash
cd e:\Coding\Launcher
.\gradlew.bat assembleRelease
```

The release APK is generated at:
```
app\build\outputs\apk\release\app-release.apk
```

### Installing via ADB
```bash
adb install -r app\build\outputs\apk\release\app-release.apk
```
