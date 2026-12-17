# Unscroll

An Android app that keeps Instagram and TikTok from being the first and last thing you open each day.

- **Morning lock:** after you wake up, a "get out of bed" checklist and a 1-hour lock on both apps
- **Night budget:** 30 minutes total after 11 PM, then locked until morning
- **Daily limit:** 1 hour per app, plus a Study mode that can't be cancelled (with optional Do Not Disturb)
- No loopholes while locked: its settings and uninstall screens close themselves

**Built with:** Kotlin · Jetpack Compose · AccessibilityService · UsageStats

## Build

```
./gradlew assembleRelease
```

Needs JDK 17 and the Android SDK (or open the folder in Android Studio).

After installing, grant Usage access and turn on the Accessibility service. Limits live in `Rules.kt`.
