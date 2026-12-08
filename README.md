# NAVI 2.0

NAVI 2.0 is a native Android app built with Kotlin. The main screen uses Jetpack Compose and Material 3 for a dark navy dashboard and Beranda/Chat navigation. The existing home-screen widget, boot sequence, saved operator name, and network status are retained.

The Chat screen currently keeps messages locally and updates the widget's last-message preview. It does not connect to an AI service or any chat backend.

## Build requirements

- JDK 17
- Android SDK Platform 36
- Android SDK Build Tools 35.0.0
- Gradle Wrapper 8.11.1 (included in the repository)
- Android Gradle Plugin 8.10.1 and Kotlin 2.2.20 (declared in Gradle files)
- Android `minSdk` 26, `compileSdk` 36, and `targetSdk` 36

The application ID and Android namespace remain `com.navi.assistant`.

The first build downloads the Gradle distribution and Maven dependencies. The project does not require a local Gradle installation.

### Android Studio

1. Open this repository folder in Android Studio.
2. Set the Gradle JDK to JDK 17.
3. Install Android SDK Platform 36 and Build Tools 35.0.0 if prompted.
4. Run **Build > Build APK(s)**.

### Command line

Set `ANDROID_HOME` or `ANDROID_SDK_ROOT` to your Android SDK location. You may also create a local `local.properties` file with `sdk.dir=/path/to/Android/Sdk`; that file is ignored by Git.

```sh
./gradlew --version
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## GitHub Actions

The **Build NAVI debug APK** workflow runs for pushes and pull requests targeting `main`, and can also be started manually from the repository's **Actions** tab. It configures JDK 17, Android SDK Platform 36, and Build Tools 35.0.0, then builds the debug APK.

Download the `navi-2-debug-apk` artifact from the completed workflow run. The APK is debug-signed and can be installed for testing. A release build still needs a release signing key before distribution.

## Home-screen widget

- Open NAVI and enter a name under **IDENTITAS PENGGUNA** to personalize the widget greeting.
- Choose **Pasang widget**, or add NAVI from the launcher's widget picker.
- The widget shows a clock, greeting, online/offline status, AI core status, and the latest saved message.
- Its status refreshes when NAVI opens, when the widget is tapped outside its button, and on the Android widget update schedule (about every 30 minutes).
- Tapping **BUKA LINK** opens the Compose Chat screen.

The widget reads local state and does not run an AI process. Android restores the widget after reboot; the app does not use a permanent service or boot permission.

## Permissions and data

The app requests `ACCESS_NETWORK_STATE` to display online/offline status. It does not currently request `INTERNET` or `RECORD_AUDIO`. The saved name, core status, and latest message are stored locally with `SharedPreferences`.

## Project layout

```text
app/src/main/java/com/navi/assistant/
  data/NaviState.kt             local name, status, and latest-message state
  network/NetworkManager.kt     connectivity status
  ui/MainActivity.kt            activity host and existing app actions
  ui/NaviComposeApp.kt          Compose theme, dashboard, and Chat navigation
  ui/ChatActivity.kt            widget-compatible entry point to Compose Chat
  ui/Insets.kt                  retained View-based inset helper
  widget/NaviWidget.kt          AppWidgetProvider
  widget/WidgetRenderer.kt      widget RemoteViews and refresh logic
app/src/main/res/                retained layouts, widget, icons, theme, and assets
gradle/wrapper/                  Gradle Wrapper scripts, JAR, and checksum settings
.github/workflows/               Android debug APK workflow
```
