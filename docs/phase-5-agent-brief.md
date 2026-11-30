# Brief for Phase 5 screen work

You are building part of the Mellow UI (Kotlin Multiplatform + Compose Multiplatform; targets
Android, iOS, Web/Wasm). Several engineers are working in this same checkout at the same time,
each on their own files. Read `docs/phase-5-plan.md` first: it has the design summary, the
architecture, the rules, and the table of screens with their Stitch ids.

## Read before writing
- `docs/phase-5-plan.md`
- `composeApp/src/commonMain/kotlin/com/olyxit/mellow/ui/` : `AppState.kt`, `Format.kt`,
  `nav/Nav.kt`, `theme/Theme.kt`, everything in `components/` (Glass, Icons, Scene,
  SheetScaffold, MiloBits). Use these; they are the design system.
- In `shared/src/commonMain/kotlin/com/olyxit/mellow/shared/`: `model/Target.kt`,
  `model/TargetLog.kt`, `model/Enums.kt`, `engine/TargetEvaluator.kt` (`EvaluationResult`),
  `engine/ChartBuilder.kt`, `store/LocalStore.kt`, `store/DemoSeedData.kt` (the data you will
  see on screen), plus whatever your area needs.

## The designs
Stitch project `10578010965774488523`. Load the tools with ToolSearch
`select:mcp__stitch__get_screen,mcp__stitch__download_file`. For each screen id in your rows of
the plan: `get_screen` with `projects/10578010965774488523/screens/<id>`, then `download_file`
with the returned `htmlCode.name`. The HTML is small hand-written CSS; read it for layout,
spacing, copy tone and which elements exist. Read-only: never call a Stitch tool that edits.
The mocks give layout and tone, not data: render real data from the store. Where the engine
cannot supply something a mock shows, leave it out rather than fake it.

## Rules
- Edit only the files listed as yours. You may add new files inside your own folder/prefix.
  Do not touch `ui/components/`, `ui/theme/`, `ui/nav/`, `AppState.kt`, `Format.kt`, `App.kt`,
  Gradle files, or `:shared`. If you need something added there, finish without it and say so
  in your report (exact signature you wanted).
- Keep the existing public signatures of your stub composables: `App.kt` calls them.
- Read data via `LocalAppState.current` (`app.evaluator`, `app.targets`, `app.target(id)`,
  `app.today()`); write via `app.mutate { }` or its helpers so the UI recomposes. Navigate via
  `LocalNavigator.current`.
- Colours from `MellowColors`, text styles from `MellowTheme.type`, surfaces from `Glass.kt`.
  No Material buttons/cards/text fields, no hard-coded colours or font sizes in screens.
- Non-Home screens use `SceneSheetScaffold` with `sceneFor(target, app.evaluator)`.
- A target id may no longer exist (deleted, undone): show a calm empty state with a way back.
- Calm copy: sentence case, short, no exclamation marks, no emoji, no streak-shaming.
- commonMain only: no java.*, no String.format, no platform APIs. kotlinx-datetime 0.8
  (`date.day`, `date.month`, `kotlin.time.Clock/Instant`).
- No new dependencies. No git commits, no branch changes.

## Compiling
```
cd /Users/shubhasai/Desktop/mellow && JAVA_HOME=/Users/shubhasai/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home ./gradlew :composeApp:compileKotlinWasmJs --console=plain -q 2>&1 | grep -E "^e: " | head -40
```
Run it when your files are complete, not after every edit (others share the build). Fix every
error in your files. Errors in files you do not own belong to someone mid-edit: ignore them,
wait a minute and re-run; never edit their files. You are done when no error points at your
files. Do not start dev servers or emulators.

## Report (short)
Files written, what each screen does, anything from the mocks you left out and why, anything
you needed from shared code, and any behaviour you are unsure about.
