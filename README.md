# Mellow by Olyxit

Calm, offline-first personal target & habit tracking powered by **Milo**, a consent-gated hybrid AI companion built with **Kotlin Multiplatform**, **Compose Multiplatform**, **Ktor**, and **Firebase AI Logic**.

- **Package ID:** `com.olyxit.mellow`
- **Web App:** `https://mellow.olyxit.com`
- **Sync API:** `https://api-mellow.olyxit.com`

---

## Repository Layout

| Module | Purpose |
|---|---|
| `:shared` | Pure Kotlin Multiplatform domain models, `TargetEvaluator`, AI prompt/routing/action layer, and local store (`android`, `jvm`, `ios`, `wasmJs`). |
| `:composeApp` | Compose Multiplatform UI & platform entry points for Android, iOS (`ComposeApp.framework`), and Web (`wasmJs`). |
| `iosApp/` | SwiftUI host shell (`com.olyxit.mellow`) with XcodeGen `project.yml` for iOS 18+ and `firebase-ios-sdk` SPM integration. |
| `:server` | Lean Ktor 3 backend (`/health`, `/sync`, `/devices`, and FCM reminder scheduler) reusing `:shared`. |

---

## Prerequisites & Build Commands

> **Note:** On macOS, ensure `JAVA_HOME` points to **JDK 21** (e.g., `/Users/shubhasai/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home`).

```bash
export JAVA_HOME=/Users/shubhasai/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home

# Run :shared JVM unit tests and :server tests
./gradlew :shared:jvmTest :server:test

# Compile Android and Web (WasmJS) targets
./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:compileKotlinWasmJs

# Run Ktor server locally (http://localhost:8080/health)
./gradlew :server:run
```

---

## Firebase Configuration (Templates Included)

Live Firebase credentials are gitignored. Copy the provided `.example` templates and populate them from your Firebase project (`mellow-by-olyxit`):

- `.firebaserc.example` → `.firebaserc`
- `composeApp/google-services.json.example` → `composeApp/google-services.json`
- `iosApp/iosApp/GoogleService-Info.plist.example` → `iosApp/iosApp/GoogleService-Info.plist`
- `composeApp/src/wasmJsMain/resources/firebase-config.js.example` → `composeApp/src/wasmJsMain/resources/firebase-config.js`
- `server/service-account.json.example` → `server/service-account.json`
- `.env.example` → `.env`

---

## License

Licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) (which reserves the Olyxit, Mellow, and Milo trademarks and mascot artwork).
