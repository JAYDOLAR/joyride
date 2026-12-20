# Joyride PR #1 — change review & validation

**Reviewed:** `JAYDOLAR/joyride#1` (`bfd41520bff6d48678cbe5432743b845f89d99ed`), compared with `origin/main` (`27703b0`).  
**Diff:** 16 files changed; 1,375 insertions and 46 deletions.  
**Working tree:** PR branch `pr-1`; clean at review time. No code changes made by this review.

## What this PR changes

| Area | Changes |
|---|---|
| Provider/setup | Adds OpenAI/Gemini provider selection and switching, Gemini key entry/edit/removal, Gemini-specific setup/status, and profile/options UI. Existing OpenAI login and session path remain. |
| Gemini credentials/settings | Adds AES-GCM encryption using Android Keystore for the saved API key; persists model, screen update pace, and image detail. Adds last-session token usage storage and profile display. |
| Live provider | Adds `GeminiLivePeer`: connects to Gemini Live over the GenAI SDK, streams microphone audio and periodic JPEG screenshots, receives audio/transcription, and exposes tap/swipe/type/key/scroll function calls. |
| Android integration | Starts Gemini sessions as microphone foreground services; captures screenshots through AccessibilityService; adds screen-size/detail-aware capture sizing and cleanup/lifecycle handling. |
| Packaging/docs/tests | Adds `google-genai:2.12.0`, ProGuard keep rule, README/strings, and unit tests for provider parsing and settings parsing. |

Changed paths: `README.md`; `app/build.gradle.kts`; `app/proguard-rules.pro`; `AiProvider.kt`; `GeminiApiKeyStore.kt`; `GeminiScreenSettings.kt`; `GeminiUsageStore.kt`; `MainActivity.kt`; `art/SetupViews.kt`; `strings.xml`; `AiProviderTest.kt`; `GeminiScreenSettingsTest.kt`; `GeminiLivePeer.kt`; `SkydiveForeground.kt`; `SkydiveVideo.kt`; `SkydiveWindows.kt`.

## Findings

### 1. [P1 — security/design] A user API key is still exposed to a distributed Android client

`GeminiApiKeyStore` encrypts the key at rest, but the app decrypts it on-device and passes it to the SDK (`GeminiLivePeer.kt`, startup path). That protects the preferences file from casual inspection; it does **not** prevent extraction from a rooted/compromised device, instrumentation, or a reverse-engineered APK while the key is in use. Anyone who extracts a user's key can consume that user's Google quota/billing outside Joyride. Google explicitly discourages embedding Gemini API keys in public mobile apps and recommends Firebase AI Logic with App Check or a secure backend for mobile clients. [Google Gen AI Kotlin SDK security guidance](https://github.com/googleapis/kotlin-genai)

**Recommendation:** Before distributing this as a public APK, document the remaining key-extraction/billing risk prominently and consider a backend/short-lived credential design (or Firebase AI Logic if it supports the required Live API/model path). “Encrypted on-device” should not be presented as making the key safe from extraction.

### 2. [P2 — behavior] Gemini 4 Live tools were left at the API's non-blocking default — **addressed in the working tree**

The default model is `gemini-4-live` (`GeminiScreenSettings.kt`). Google's Live API docs say Gemini 4 Live defaults to `NON_BLOCKING`; a function declared `BLOCKING` makes the model wait for its result (supported in the default/minimal thinking mode). [Gemini Live tool behavior documentation](https://ai.google.dev/gemini-api/docs/live-api/tools)

**Fix applied:** `GeminiLivePeer.functions()` now declares every phone-control function `BLOCKING` when using Gemini 4 Live. It leaves the behavior field unset for Gemini 3.1 Live Preview, whose tool calls are synchronous already. Added a unit test for the model-specific policy in `GeminiScreenSettingsTest.kt`.

This aligns Gemini 4's tool protocol with the peer's single-action-at-a-time `actionPending` guard. Android compilation/tests remain unverified here because no Android SDK is configured; see validation below.

## Validation performed here

- `git diff --check origin/main...pr-1` — **passed** (no whitespace errors).
- `./gradlew testDebugUnitTest` — **blocked before compilation**: Android SDK is not installed/configured (`ANDROID_HOME`/`local.properties` missing). This environment therefore cannot confirm the Android/Kotlin build or unit tests.
- `node --test tests/*.test.mjs` — **not a valid project-runtime test here**: Node is `v20.20.2`, while the README requires Node 24+. It reported 48 passing and 70 failing tests, with failures including `Promise.withResolvers is not a function` (a Node-version mismatch). Treat those failures as environment-incompatible, not as evidence that this PR broke those tests; rerun under Node 24+.
- No device/emulator or live Gemini API session was available, so microphone/screenshot streaming, model access, tool behavior, and Android lifecycle behavior were not exercised end-to-end.

## Bottom line

The PR's scope and code changes are coherent, and the available whitespace check passes. I would **not call it fully validated**: the Android build was not runnable here. Address or explicitly accept the API-key exposure risk, and configure Gemini 4's tool behavior to match the peer's single-action-at-a-time implementation before relying on its control flow.
