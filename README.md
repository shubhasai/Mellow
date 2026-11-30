# Mellow by Olyxit

Calm, offline-first tracking for habits, tasks, budgets, health and plans, with **Milo**: an assistant that runs on the device's own model first and uses the cloud only with the user's consent.

Built with **Kotlin Multiplatform**, **Compose Multiplatform**, **Ktor** and **Firebase AI Logic**. One shared codebase runs on iOS, Android and the web.

- **Live web app:** https://mellow.olyxit.com
- **Sync and media API:** https://api-mellow.olyxit.com
- **Package ID:** `com.olyxit.mellow`

## Contents

- [Try it in two minutes](#try-it-in-two-minutes)
- [Architecture](#architecture)
- [How Milo chooses between the device and the cloud](#how-milo-chooses-between-the-device-and-the-cloud)
- [How an on-device turn runs](#how-an-on-device-turn-runs)
- [How we improved the on-device model's output](#how-we-improved-the-on-device-models-output)
- [Platforms](#platforms)
- [Run it locally](#run-it-locally)
- [Repository layout](#repository-layout)
- [License](#license)

---

## Try it in two minutes

No login is needed.

1. **Open https://mellow.olyxit.com** in desktop Chrome. Firebase App Check (reCAPTCHA Enterprise) runs automatically; there is no debug token or login wall.
2. **Complete the three onboarding steps.** Choose when Milo may use the cloud (**Ask each time**, **Always allow**, or **Never, on-device only**) and how much Milo speaks, then tap **Not now, stay as a guest**.
3. **Load a sample week.** On Home, tap **Pick a template**, then **Try a sample week**. This adds a gym plan, interview practice, a monthly budget, medications, daily steps, sleep, weight and an overdue one-off task.
4. **Talk to Milo** in the **Tell Milo…** box:

| Try | What to look for |
|---|---|
| "Spent 15 on lunch and took my vitamin d" | Both are logged, with **Undo**, under an **On-device** badge when the browser has a built-in model |
| "What's left today" | A **Left today** card worked out from your data, with no model call |
| "How am I doing?" | Findings from your logs, worked out on the device |
| "Lab today" | A draft that waits for a tap; a vague phrase never creates a task by itself |
| Tap the **Build a plan with Milo** row, then type "13-week interview plan, 14 questions a week" | With **Ask each time**, a card shows what would be sent before anything goes to the cloud |
| **Menu → Settings → Milo → Never, on-device only** | Every turn is locked to the device |

Every reply carries a badge that says where it ran: **On-device · Apple Intelligence**, **On-device · Gemini Nano**, **Cloud**, **Cloud · fallback** or **Cloud · deep**. The badge is read from what the SDK reports, not from what was planned.

On-device replies need a browser or phone with a built-in model (see [Platforms](#platforms)). In a browser without one, such as Safari, Milo's model turns go to the cloud if you allowed it; the answers worked out from your data still run locally.

---

## Architecture

```mermaid
flowchart TB
    subgraph Clients["Clients: one Compose Multiplatform UI"]
        IOSUI["iOS app"]
        ANDUI["Android app"]
        WEBUI["Web app (Wasm)"]
    end

    subgraph Shared[":shared (Kotlin Multiplatform, runs on every client)"]
        Engine["TargetEvaluator · TodayPlan · InsightEngine<br/>progress, what is due, findings"]
        Milo["Milo<br/>HybridRouter · NarrowPrompts · TurnVerifier · ActionExecutor"]
        Store["LocalStore<br/>offline-first data, undo journal, local-only chat history"]
        Sync["SyncClient · MediaSync"]
    end

    subgraph Bridges["Platform bridges (Firebase AI Logic)"]
        AFM["Apple Foundation Models<br/>on the iPhone"]
        Nano["Gemini Nano<br/>Android AICore / Chrome built-in"]
        Cloud["Cloud Gemini<br/>behind Firebase App Check"]
    end

    subgraph Backend["Backend"]
        Server["Ktor sync server<br/>/sync · /media · /devices"]
        DB[("SQLite + media folder")]
        FCM["Push reminders (FCM)"]
    end

    Clients --> Shared
    Engine --> Milo
    Store --> Engine
    Milo -->|"on-device first"| AFM
    Milo -->|"on-device first"| Nano
    Milo -->|"only with consent"| Cloud
    Sync <-->|"HTTPS, last write wins"| Server
    Store --> Sync
    Server --> DB
    Server --> FCM
```

Three ideas shape the design:

- **The shared module owns the behaviour.** Evaluating progress, deciding what is due, building prompts, checking the model's output and applying changes all live in `:shared`, so the three clients behave the same. Platform code is limited to bridges: the model SDK, voice, health data, notifications and storage.
- **The data is local first.** Everything is stored on the device and works offline. Sync is optional, incremental and last-write-wins. Milo's conversation history never leaves the device.
- **The model proposes; the app decides.** No model output is applied directly. It is parsed, checked against the user's message and their data, and then planned by `ActionExecutor`, which applies safe changes with Undo and holds risky ones for a tap.

---

## How Milo chooses between the device and the cloud

`HybridRouter` decides how a turn may run **before any model is called**. The decision depends on the user's consent setting, whether the device is online, and whether the turn is a quick one or a deep one (Plan Builder).

```mermaid
flowchart TD
    Msg["User message"] --> Local{"Can the app answer<br/>from its own data?"}
    Local -->|"yes: what is left, logs,<br/>totals, reviews"| Data["Answered on the device<br/>no model call"]
    Local -->|no| Kind{"Deep turn?<br/>(Plan Builder)"}

    Kind -->|"quick turn"| Consent1{"Cloud consent"}
    Consent1 -->|"Never / Ask each time,<br/>or offline"| OnlyDevice["ONLY_ON_DEVICE"]
    Consent1 -->|"Always allow, online"| Prefer["PREFER_ON_DEVICE<br/>the SDK falls back to cloud<br/>only if the device has no model"]

    Kind -->|"deep turn"| Consent2{"Cloud consent"}
    Consent2 -->|Never| Blocked["Blocked: says the cloud is switched off"]
    Consent2 -->|"Ask each time"| Ask["Shows what would be sent<br/>Allow once · Always allow · Not now"]
    Consent2 -->|"Always allow"| CloudOnly["ONLY_IN_CLOUD"]
    Ask -->|"Allow once"| CloudOnly
```

### The consent setting

| Setting | Quick turns (log, ask, edit) | Plan Builder |
|---|---|---|
| **Never, on-device only** | On the device only | Switched off |
| **Ask each time** (default) | On the device only | Asks first, showing what would be sent |
| **Always allow** | Device first, cloud as a fallback | Cloud |

The user can also pick the model for a chat from a chip in Milo's sheet: **Auto**, **This device** or **Cloud**. Choosing Cloud counts as consent for that chat, but **Never** still wins.

### How the on-device model runs

Milo reaches each platform's built-in model through Firebase AI Logic's hybrid inference, so no model weights ship with the app and nothing is downloaded by Mellow itself.

| Platform | On-device model | How it is called |
|---|---|---|
| **iOS** | Apple Foundation Models (Apple Intelligence) | `FirebaseAILogic` `SystemLanguageModel`, with guided generation into Milo's reply shape for action turns ([SwiftFirebaseAiBridge.swift](iosApp/iosApp/SwiftFirebaseAiBridge.swift)) |
| **Android** | Gemini Nano through AICore | `firebase-ai` with `OnDeviceConfig` ([AndroidFirebaseAiBridge.kt](composeApp/src/androidMain/kotlin/com/olyxit/mellow/AndroidFirebaseAiBridge.kt)) |
| **Web** | Chrome's built-in Gemini Nano | `firebase/ai` hybrid mode ([firebaseBridge.mjs](composeApp/src/wasmJsMain/resources/firebaseBridge.mjs)) |

All three sit behind one interface, `InferenceBridge`, so the shared code does not know which model it is talking to. Each request carries a mode (`ONLY_ON_DEVICE`, `PREFER_ON_DEVICE` or `ONLY_IN_CLOUD`), a prompt, and whether the answer is plain text or Milo's JSON reply.

The on-device prompt is kept inside a per-platform token budget (2,500 tokens on iOS and Android, 6,000 on the web), set through Remote Config.

### How the cloud model is used

- **When:** Plan Builder (a multi-level plan from one sentence), a chat where the user picked Cloud, and the fallback for quick turns when consent is **Always allow** and the device has no model.
- **Which model:** one cloud model for every cloud turn, at a configured thinking level. The model IDs and thinking level come from Firebase Remote Config ([remote_config.json](remote_config.json)), so they can change without an app release.
- **If the cloud model is rate limited:** Milo retries once on a lighter stand-in model.
- **If it is slow or the connection drops:** Milo says the cloud model was busy and that nothing was changed, instead of a bare failure.
- **Protection:** every cloud call goes through Firebase App Check (reCAPTCHA Enterprise on the web, Play Integrity on Android, App Attest on iOS).

### What leaves the device

Only the prompt for a cloud turn: the user's message and the task lines the turn needs. Conversation history is stored on the device and is never synced. Health readings are held back from sync unless the user opts in to sharing them across devices.

---

## How an on-device turn runs

A small on-device model is fast and private, but it cannot be trusted with one large prompt. So an on-device turn is split into narrow steps, and the app checks the result before anything is saved.

```mermaid
flowchart LR
    M["Message"] --> D{"Answerable<br/>from data?"}
    D -->|yes| A1["Answer + card<br/>no model"]
    D -->|no| R["1 · Classifier<br/>one word, plain text<br/>about 0.3 s"]
    R --> C["CHAT<br/>reply only"]
    R --> Q["ASK<br/>facts in, answer out"]
    R --> L["LOG<br/>add a log only"]
    R --> N["NEW<br/>create a task only"]
    R --> E["EDIT<br/>change, pause, delete"]
    C & Q --> T["Clean reply<br/>cannot change data"]
    L & N & E --> V["2 · TurnVerifier<br/>drop anything the user<br/>did not say"]
    V --> X["3 · ActionExecutor<br/>apply with Undo,<br/>or wait for a tap"]
    X --> Rep["Reply written from<br/>what was actually saved"]
```

1. **Answer from data when possible.** "What's left today", "show my logs", "how much did I spend" and "how am I doing" have exact answers in the app's own data, so they never reach a model. The **Left today** answer uses the same rows as the Home screen (`TodayPlan`), so the two always agree.
2. **Classify.** A short plain-text call sorts the message into chat, question, log, new task or edit. Anything unreadable is treated as chat, the one path that cannot change data.
3. **One narrow prompt.** Each job gets a prompt with only its own rules and only the tasks it needs. Logging sees a compact list of tasks that can take a log; a question sees facts the app worked out; chat sees no task list at all.
4. **Verify.** `TurnVerifier` compares the model's proposal with the user's actual words and data (rules below).
5. **Apply or ask.** `ActionExecutor` applies safe changes with Undo. Deletions, status changes and anything unclear wait for a tap, or come back as a one-tap choice ("Which part of Medications?").
6. **Reply honestly.** Log replies are written by the app from what was saved, so a reply never claims more than happened.

Cloud turns keep a single full prompt, because a large model handles it well.

### What the verifier checks

| Rule | Why |
|---|---|
| A task reference must be one the prompt listed | The model invents plausible task names |
| A time slot must belong to the task and match a time the user said | It emitted placeholder and invented slots |
| A number must appear in the user's message | It invented amounts (a bill "paid" became 100) |
| "Yesterday" comes from the message, not the model | It mis-dated entries |
| A task measured in a unit is never logged without an amount | "I drank milk" was matched to a money category |
| A new task is created without a tap only when the message asks for one | A misheard "left today" became a task called "Lab today" |
| A reminder for one named day is a one-off on that day | "…at 9 pm tomorrow" became a daily habit |
| An answer may not contain a number or time missing from the facts | It invented totals |
| Chat and question turns discard any actions | "Hi" once archived a task |

All of these are generic: nothing in the code is specific to medicines, workouts, budgets or any other kind of task.

---

## How we improved the on-device model's output

### The starting point

Milo first sent the on-device model the same prompt as the cloud model: about 5,600 characters of rules for nine action types plus the whole task list, with a JSON reply expected. We replayed that prompt against Apple's on-device model with the sample data:

| Message | What the model did |
|---|---|
| "Hi" | Archived a task and rewrote its note |
| "Can u talk in Hindi" | Archived another task |
| "I have drank milk" (no such task) | Logged a dose under Medications |
| "walked 2000 steps and took my iron tablet" | Logged one of the two, said it logged both |

On a real iPhone, "what is left today" got "No tasks left to report. Everything is up to date." while nine tasks were open.

### How we worked

- **Real conversations as test cases.** We pulled Milo's saved conversations off an iPhone and a Pixel 9 and treated every wrong turn as a failing case.
- **A direct line to the model.** A small Swift command-line runner sends a prompt file to Apple's on-device model (Foundation Models) and prints the reply with its timing. That made prompt changes measurable in seconds, without building the app.
- **End-to-end replay.** A test harness ran the real Kotlin pipeline against that model, so we measured what the user would see after the checks, not only the raw output.
- **Regression tests for each fix.** Every failure found on a device became a unit test using the exact message.

### What changed

1. **Split one big prompt into a classifier and five narrow prompts.**
2. **Moved exact questions out of the model** and answered them from the app's data.
3. **Gave questions facts instead of raw data**, with an instruction to answer only from them.
4. **Added the verifier** between the model and the executor.
5. **Made replies honest**: written from what was saved, with a plain sentence when nothing matched.
6. **Set an explicit output length on Android.** Without one, Gemini Nano fell back to a short default and replies stopped mid-sentence.
7. **Replies in the user's language** for chat and questions (English, Hindi, Hinglish).

### Measured results

Measured on Apple's on-device model on a Mac, which is a close stand-in for the iPhone's model but not identical.

| | Before | After |
|---|---|---|
| "Hi" | Archived a task | A greeting; nothing can change |
| Logging, 13 test messages | Wrong task or missing actions on several | 12 of 13 correct after checks; the miss logged nothing and said so |
| Classifier, 35 tuning messages | n/a | 35 of 35 |
| Classifier, 27 held-out messages | n/a | 25 to 26 of 27 across runs |
| Time per turn | 1.9 to 4.6 s | about 1.4 to 2.0 s (classifier about 0.3 s) |
| "What's left today" | Wrong or empty on the iPhone | Exact, from data, with no model call |
| Android replies | Cut off mid-sentence | Whole |

Checked on devices: the iOS 26.4 simulator (logging, greeting, left-today), an iPhone (logging, new tasks) and a Pixel 9 (whole replies after the output-length fix).

### Known limits

- Hinglish and Hindi replies are understandable but can be clumsy; that is the small model's limit.
- Log replies are written by the app in English, even for Hindi input.
- The answer check catches invented numbers and times, not a wrong yes or no.
- "What should I do next" is still worded by the model and can be wrong.

---

## Platforms

| Platform | On-device model | Needs | Platform features |
|---|---|---|---|
| **iOS** | Apple Foundation Models | The app runs on iOS 18+; on-device Milo needs iOS 26 with Apple Intelligence | On-device speech with pull-to-talk, HealthKit, local notifications, App Check |
| **Android** | Gemini Nano (AICore) | Android 8+ (API 26); on-device Milo needs a device with AICore, tested on a Pixel 9 | Health Connect (read only), App Check |
| **Web** | Chrome's built-in Gemini Nano | Any modern browser; on-device Milo needs desktop Chrome with the built-in model | Responsive two-column layout, IndexedDB photo cache, reCAPTCHA Enterprise App Check |

### Firebase services

- **Firebase AI Logic:** hybrid inference on all three platforms.
- **App Check:** guards every cloud model call.
- **Remote Config:** model IDs, thinking level and per-platform token budgets ([remote_config.json](remote_config.json)).
- **Authentication:** anonymous guests, and Google sign-in that links a guest to an account in place.
- **Cloud Messaging:** push reminders scheduled by the sync server.

The live web app is served by an nginx container built from [web/Dockerfile](web/Dockerfile); [firebase.json](firebase.json) also carries a Firebase Hosting configuration for the same bundle.

---

## Run it locally

### Prerequisites

- **JDK 21.** On macOS: `export JAVA_HOME=$(/usr/libexec/java_home -v 21)`
- **Android:** Android Studio, or the Android SDK with platform 36.
- **iOS:** a Mac with Xcode. [XcodeGen](https://github.com/yonaskolb/XcodeGen) is only needed to regenerate the Xcode project.
- **A Firebase project** for Milo's model turns and sign-in. The trackers, the look-backs and "what's left today" work without one.

### 1. Clone and run the tests

```bash
git clone https://github.com/shubhasai/Mellow.git
```

```bash
./gradlew :shared:jvmTest :server:test :composeApp:testDebugUnitTest
```

That runs 263 unit tests (229 shared, 24 server, 10 Android). They need no Firebase project, no device and no network: the model is replaced by a fake bridge.

The tests that cover the on-device pipeline are in [OnDevicePipelineTest.kt](shared/src/commonTest/kotlin/com/olyxit/mellow/shared/ai/OnDevicePipelineTest.kt) , [TypedPlanAndOfferTest.kt](shared/src/commonTest/kotlin/com/olyxit/mellow/shared/ai/TypedPlanAndOfferTest.kt) and [LeftTodayTest.kt](shared/src/commonTest/kotlin/com/olyxit/mellow/shared/ai/LeftTodayTest.kt).

### 2. Add Firebase configuration

Credentials are not in the repository. Copy each template and fill it in from your Firebase project:

| Template | Copy to | Used by |
|---|---|---|
| `composeApp/src/wasmJsMain/resources/firebase-config.js.example` | `…/firebase-config.js` | Web |
| `composeApp/google-services.json.example` | `composeApp/google-services.json` | Android |
| `iosApp/iosApp/GoogleService-Info.plist.example` | `iosApp/iosApp/GoogleService-Info.plist` | iOS |
| `server/service-account.json.example` | `server/service-account.json` | Server, push reminders only |
| `.env.example` | `.env` | Server |
| `.firebaserc.example` | `.firebaserc` | Firebase CLI |

In the Firebase console, enable **AI Logic** (Gemini Developer API), **Authentication** (Anonymous and Google) and **App Check**, and publish [remote_config.json](remote_config.json) as the Remote Config template.

### 3. Web

```bash
./gradlew :composeApp:wasmJsBrowserDevelopmentRun
```

This serves the app on `http://localhost:8080`. For a production bundle:

```bash
./gradlew :composeApp:wasmJsBrowserDistribution
```

The output is in `composeApp/build/dist/wasmJs/productionExecutable`.

- **App Check on localhost:** add `?appCheckDebug=1` to the URL to use a debug token; it is printed to the browser console and must be registered in the Firebase console.
- **On-device model:** use desktop Chrome with the built-in model available. Replies then carry the **On-device · Gemini Nano** badge.

### 4. Android

```bash
./gradlew :composeApp:installDebug
```

On-device Milo needs a phone with AICore and Gemini Nano. On an emulator there is no on-device model, so quick turns need **Always allow** to fall back to the cloud.

### 5. iOS

Open `iosApp/Mellow.xcodeproj` in Xcode, choose a device and run. To build for the simulator from the command line:

```bash
xcodebuild -project iosApp/Mellow.xcodeproj -scheme Mellow -sdk iphonesimulator -configuration Debug -destination 'platform=iOS Simulator,name=iPhone 17' CODE_SIGNING_ALLOWED=NO build
```

On-device Milo needs Apple Intelligence: a supported iPhone on iOS 26, or a simulator on a Mac that has Apple Intelligence switched on. A simulator without it shows "The on-device model isn't available right now".

### 6. Sync server (optional)

The apps work fully offline without it. To run one locally:

```bash
PORT=8081 ./gradlew :server:run
```

Then open the web app with `?localSync=1` so it uses `http://localhost:8081` instead of the live server. Check it with:

```bash
curl http://localhost:8081/health
```

Server settings, all optional: `PORT`, `MELLOW_DB` (SQLite file), `MELLOW_MEDIA_DIR` (photo folder), `FIREBASE_PROJECT_ID` (to verify sign-in tokens) and `GOOGLE_APPLICATION_CREDENTIALS` (push reminders only).

### Seeing what the model did

In a debug build (on the web, when served from localhost), **Menu → Settings → Developer tools** opens a test bench that runs a message through the real router, bridge and executor and prints the route, the badge, the model's raw text and any error. It is the quickest way to see whether a turn ran on the device.

---

## Repository layout

| Path | Purpose |
|---|---|
| `shared/` | Kotlin Multiplatform core: models, `TargetEvaluator`, `TodayPlan`, `InsightEngine`, Milo (`HybridRouter`, `NarrowPrompts`, `PromptBuilder`, `ActionExecutor`), `LocalStore`, sync and media. Targets Android, JVM, iOS and Wasm. |
| `composeApp/` | Compose Multiplatform UI and the platform bridges for Android, iOS and the web. |
| `iosApp/` | SwiftUI host app and the Swift bridges (model, voice, HealthKit), with an XcodeGen `project.yml`. |
| `server/` | Ktor sync server: `/health`, `/sync`, `/devices`, `/media/{id}` and the push reminder scheduler. Reuses `shared/`. |
| `web/` | nginx container that serves the web bundle. |
| `docs/` | Design notes from the build. |

Where to look for the on-device work:

- [Milo.kt](shared/src/commonMain/kotlin/com/olyxit/mellow/shared/ai/Milo.kt): the turn flow.
- [HybridRouter.kt](shared/src/commonMain/kotlin/com/olyxit/mellow/shared/ai/HybridRouter.kt): device or cloud, and the badge.
- [NarrowPrompts.kt](shared/src/commonMain/kotlin/com/olyxit/mellow/shared/ai/NarrowPrompts.kt): the classifier, the narrow prompts and `TurnVerifier`.
- [LookBack.kt](shared/src/commonMain/kotlin/com/olyxit/mellow/shared/ai/LookBack.kt) and [TodayPlan.kt](shared/src/commonMain/kotlin/com/olyxit/mellow/shared/engine/TodayPlan.kt): answers worked out from data.

---

## License

Licensed under the **Apache License, Version 2.0**; see [LICENSE](LICENSE) and [NOTICE](NOTICE), which reserves the Olyxit, Mellow and Milo trademarks and mascot artwork. The bundled fonts (Newsreader and Plus Jakarta Sans) are under the SIL Open Font License (`composeApp/src/commonMain/composeResources/files/licenses/`).
