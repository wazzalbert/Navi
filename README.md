# NAVI 2.0

NAVI 2.0 is a native Android app built with Kotlin. The main screen uses Jetpack Compose and Material 3 for a dark navy dashboard and Beranda/Chat navigation. The existing home-screen widget, boot sequence, saved operator name, and network status are retained.

The Chat screen sends messages through the NAVI FastAPI backend to an AI provider. Groq is the default provider; OpenAI can be selected through backend environment configuration. Chat history is stored locally in app-private preferences; the backend does not keep conversation state. Provider API keys belong only in the backend host's environment variables and are never included in the Android app.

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

The app requests `ACCESS_NETWORK_STATE` to display online/offline status and `INTERNET` to call the HTTPS NAVI backend. It does not request `RECORD_AUDIO`. The saved name, core status, latest message, and a bounded chat history (up to 40 messages) are stored in app-private `SharedPreferences`. Android backup is disabled. The app sends at most the latest 20 messages per request; backend validation limits each message, total history size, and response length.

## NAVI AI backend

The FastAPI service is in `backend/`. It accepts `POST /v1/chat`, validates and rate-limits requests, then calls the selected provider through a small `AIProvider` abstraction. Groq is the default and uses the OpenAI Python SDK with Groq's OpenAI-compatible Responses API; OpenAI uses its standard Responses API endpoint. Provider errors are returned as safe user-facing messages; logs include only provider name and error class, never API keys or conversation text. The in-memory rate limit is per backend process, so use a shared rate-limit store before scaling to multiple instances.

Groq documents its Responses API as beta and does not support the `store` parameter, so the Groq adapter omits it while OpenAI requests use `store=false`. The default Groq model is `openai/gpt-oss-120b`; change it with `GROQ_MODEL` if needed. See [Groq OpenAI compatibility](https://console.groq.com/docs/openai), [Groq Responses API](https://console.groq.com/docs/responses-api), and [Groq supported models](https://console.groq.com/docs/models).

### Deploy to Render

1. Push this repository to a Git provider and create a Render Blueprint from it, using the root `render.yaml` file. The Blueprint creates a web service from the `backend/` directory and uses `/health` as its health check.
2. Keep `AI_PROVIDER=groq` and add `GROQ_API_KEY` as a secret in the Render service environment. `GROQ_MODEL` defaults to `openai/gpt-oss-120b`. To use OpenAI instead, set `AI_PROVIDER=openai`, add `OPENAI_API_KEY` as a secret, and set `OPENAI_MODEL` to a model enabled for your OpenAI API project. Only the selected provider's key is needed. The repository's `backend/.env.example` contains blank key values; never put a real key there or in Git.
3. Deploy the service and copy its real HTTPS service address from Render. No deployment address is checked into this repository.
4. In GitHub repository **Settings → Secrets and variables → Actions → Variables**, add `NAVI_BACKEND_URL` with that HTTPS address. This is a public service address, not a credential. The Android workflow uses the variable to configure the APK. For a local build, pass the same address as `NAVI_BACKEND_URL` or `-PnaviBackendUrl=...` to Gradle.
5. Build and install the debug APK, open Chat, and send a short test message. Chat remains unavailable until a real backend URL is configured and the Render service has a valid key and model configuration.

The Android app has no shared secret for authenticating to the backend. The basic IP rate limit and strict request limits reduce accidental or simple abuse but are not per-user quotas. Monitor API usage and configure appropriate project spending controls.

### Run backend tests locally

```sh
cd backend
python -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements-dev.txt
python -m pytest -q
```

Tests mock both Groq and OpenAI Responses API calls and do not require an API key or send real messages.

## Project layout

```text
app/src/main/java/com/navi/assistant/
  data/NaviState.kt             local name, status, and latest-message state
  data/ChatMessage.kt           bounded local chat message model
  network/NetworkManager.kt     connectivity status
  network/ChatRepository.kt     HTTPS request to NAVI backend
  ui/MainActivity.kt            activity host and existing app actions
  ui/NaviComposeApp.kt          Compose theme, dashboard, and Chat navigation
  ui/ChatActivity.kt            widget-compatible entry point to Compose Chat
  ui/Insets.kt                  retained View-based inset helper
  widget/NaviWidget.kt          AppWidgetProvider
  widget/WidgetRenderer.kt      widget RemoteViews and refresh logic
app/src/main/res/                retained layouts, widget, icons, theme, and assets
gradle/wrapper/                  Gradle Wrapper scripts, JAR, and checksum settings
.github/workflows/               Android debug APK workflow
backend/                         FastAPI service and mocked unit tests
render.yaml                      Render Blueprint for backend deployment
```
