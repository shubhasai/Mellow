# Phase 5: the Mellow UI

Phases 1 to 4 built the engine (`:shared`), Milo, the native bridges, sync and sign-in. The app
itself is still `DebugHarness`. Phase 5 replaces it with the real UI, designed in the Stitch
project "Mellow by Olyxit" (`10578010965774488523`).

## What the design is

- One Home, no tab bar. A full-screen clay scene with the character and Milo; very little
  frosted-glass UI on top: a day pill, a menu button, one headline ("Eleven left today"),
  Milo's speech bubble, one Next card and the "Tell Milo…" bar.
- Every other screen is the same scene with a glass sheet rising from the bottom, a back
  button top left, the menu button top right and Milo floating bottom right.
- The menu opens as a straight column of round icons with label pills: Tasks, Search,
  Quick log, New target, Progress, Settings.
- Milo is reachable everywhere. On Home and Today it is the bar; elsewhere the floating Milo
  opens the same bar, scoped to the task on screen.
- Six scenes: home, gym, bedroom, office, outdoor, club. A task's scene is picked by rules.
- Tokens: sage `#5D7A68`, amber `#E5B869`, ink `#1C1917`, cream `#FAF8F5`; Newsreader for
  headlines, Plus Jakarta Sans for everything else; pills and 24–32 dp radii.

The Stitch mocks set layout and tone. They are not a pixel spec, and their sample data is not
the app's data: every screen renders from `LocalStore` / `TargetEvaluator`.

## Architecture

All new code is in `composeApp/src/commonMain/kotlin/com/olyxit/mellow/ui/`.

| Piece | File | Notes |
|---|---|---|
| Tokens, type | `ui/theme/Theme.kt` | `MellowColors`, `MellowTheme.type` |
| Glass, buttons, rows, fields | `ui/components/Glass.kt` | the only place glass is defined |
| Icons | `ui/components/Icons.kt` | stroke icons from the mocks' SVG paths |
| Scenes | `ui/components/Scene.kt` | `Scene`, `SceneBackground`, `sceneFor(target)` |
| Sheet layout | `ui/components/SheetScaffold.kt` | `SceneSheetScaffold` for every non-Home screen |
| Milo bar, floating Milo | `ui/components/MiloBits.kt` | visual only; tapping navigates |
| Routes | `ui/nav/Nav.kt` | `Route`, `Navigator`, `LocalNavigator` |
| State | `ui/AppState.kt` | wraps store, Milo, sync; `LocalAppState` |
| Formatting | `ui/Format.kt` | numbers, clock times, day parts |
| Router | `App.kt` | maps each `Route` to its screen |

Rules every screen follows:

1. Read through `LocalAppState.current`. Read `app.evaluator` (it re-reads when data changes).
   Write through `app.mutate { … }` or the helpers on `AppState`, never the store directly,
   so the UI recomposes.
2. Navigate through `LocalNavigator.current`. Do not add a navigation library.
3. Use the shared components. Do not redefine colours, glass or type locally.
4. No new Gradle dependencies without checking with the lead.
5. Home stays uncluttered: new abilities go behind the Milo bar or on task screens.

## Workstreams

Each workstream owns its files and nobody else's. The stubs already exist with fixed
signatures so the app compiles from the start.

### 0. Foundation (lead)
Theme, components, scenes, navigation, `AppState`, router, bundled fonts and scene images,
stub screens. Final integration, compile on Android and Web, visual check in the browser.

### A. Home, Today, Menu, Tasks — `ui/home/`
| Screen | Stitch | Route |
|---|---|---|
| Home (scene, headline, Next card with one-tap log, Milo bubble, Milo bar) | 1 · Home `7711a54af6af4bfc908bb2e1bc701ded`, Milo 1 `71ae5b430e074a2b9bf91d52716d8598`, Menu 1 `4d190faa55df4f5c9abbde93d4b53013` | `Route.Home` |
| Today sheet (sections by time of day, tick / add / open per row, New) | 2 · Today sheet `7f072fc5959d4e89871635723fb5b4ec` | `Route.Today` |
| Menu (column of round icons with labels) | Menu 2 `e0bc6d87971541c8b7660501154870ce`, Menu 3 `54152337b5574baca8561ed6406da30e` | overlay, `nav.menuOpen` |
| Tasks (every target, grouped, incl. paused) | no mock; same sheet language | `Route.Tasks` |

Also `TodayModel.kt`: what is due today, counts, sections, the Next item.

### B1. Task screens — `ui/target/TargetScreen.kt`, `LogEntryScreen.kt`
| Screen | Stitch | Route |
|---|---|---|
| Plan / day with subtasks | 3 · Pull day `d82bcc8ecee349369e014c99566ee278`, After a week 1 `e63d018525ba451bbf52453a91100f99`, 2 `93b0b065e947484b92952496a5c31ce8`, Example 2 `c741f393951e4721ab6f80fbb5a0d05a`, 3 `c81bdd63ef424cd7a3ee7e39be79185c`, 4 `b982072189724b8089e71477ec7e1614`, 5 `7ae621af1c724997beae89c9a118a5a5` | `Route.Target(id)` |
| Leaf detail (counted, sets, latest-value, checklist, overdue) | 4 · Lat pulldown `bebf219e5c5e4e89871635723fb5b4ec`, Example 1 `36fa497a79b24794abd59086bbc31f38`, 6a `3e9aeb81db3e4fd3a5ff89762c6b09e1`, 6b `60bc9d375e724315b3e9b91c2535c84d`, 6c `ebfd73af1bd64bb8aeb1a10e00e621d1`, 6d `f73aac058f3240319657bed2151a4b2b` | `Route.Target(id)` |
| Add amount / edit a log entry | 5 · Add amount `0723006ef3af4c15af4d8acade6f6f43`, After a week 5 `65575fb90ff84396aff55dde307623c6` | `Route.LogEntry(targetId, logId?)` |

### B2. Progress, log, notes — `ui/target/ProgressScreen.kt`, `LogScreen.kt`, `NotesScreen.kt`
| Screen | Stitch | Route |
|---|---|---|
| Progress for a task, Week / Month | After a week 3 `91244af26644404d9116febd59880429`, 6 `c7e1dbf1d50144afb92a558947b4d7c9`, Over time 1 `f1422d1185ad41c8a64b414554dbf5e9`, 2 `3ba638ff3ff84d0b999a8b84befd59e5` | `Route.TargetProgress(id)` |
| Log for a task, Week / Month | After a week 4 `b48cb82804184c46b17e0db8d6cd2762`, Over time 3 `629d4218d25a44f48a82092702e7dfe4`, 4 `f52b246795a84e018e9bf8ca492a621b` | `Route.TargetLog(id)` |
| Notes, links, photos; add one | Notes 1 `815c56bd21204950850044db2a198419`, 2 `35eddcdc539d4a8892d4cc46ace360f4`, 3 `1e0006af190e44e39be6ac7264a0f1dd` | `Route.TargetNotes(id)`, `Route.NoteEditor(id)` |
| Progress across everything (menu) | no mock; same language | `Route.Progress` |

### C. Create and edit — `ui/create/`
| Screen | Stitch | Route |
|---|---|---|
| Name and kind, how often, parts, add a part, review | Create 1 `a17c15c344f447b8ad17d9dcb5a58c20`, 2 `4f20e00bf9d94830a3f5f141a53aea5f`, 3 `e2c2dd31cc304d219993645f39a27fda`, 3b `85385a78fd0f48729e48eb56cafa92d3`, 4 `6ed124eaf5f44eb99467ca9996feeec9` | `Route.Create(parentId?)` |
| Edit plan (rename, schedule, goal, pause, archive, delete) | After a week 7 `88b44c6960354f9dafe34d2a89424cc1` | `Route.EditTarget(id)` |

Everything written must pass `TargetValidator`.

### D. Milo — `ui/milo/`
| Screen | Stitch | Route |
|---|---|---|
| Milo bar opened: quick logs, both ways to make a plan; typing turns into search | Milo 2 `2484ebf0abb64d908eff4eb36acf544d`, 3 `ad4b423968674b3abb516749a62af788` | `Route.Milo(targetId?, prefill?)` |
| Chat: replies, applied changes with Undo, previews to confirm, plan preview | 6 · Milo replies `b096374d89db437ab59418abece7d6b4`, 7 · Plan preview `c237c158d2934c2e811634503b9033f3`, Ask 1 to 8 `b2a2c2ebf7ba4aec8c6a653a717b7215` `792ca9a3f5114ab2b726cc0e842f3f91` `97a4180dd53d42e7b57f669f207264e5` `2930acbd143c4684ab29735a4c8a83e0` `68bb3e222472412f9d7072705dc88410` `7241abff5ae949a499f3cb1a9e08ac1c` `ba4b2f30ee4c4be1b3f0b27e82160bdc` `034f73febf824e86b3ace5300488e452` | same |
| Milo on a task, save a reply to notes | Milo 4 `13388195fc514d9fb3a197be95ab7979`, 5 `9c7b1deadc3d4bd0a7135b1e24f8a604` | same, `targetId` set |
| Milo's thought for the Home bubble | Milo 1 | `miloThought(app)` in `MiloThought.kt` |

Voice (`startVoice` / `stopVoice`), cloud consent prompt, offline and blocked states.

### E. Settings — `ui/settings/`
| Screen | Stitch | Route |
|---|---|---|
| Settings: account, sync, health, reminders, privacy, about | 8 · Settings `42d78d6556434211a6d24e8b4039c10a` | `Route.Settings` |
| How much Milo speaks, cloud consent | Milo 6 `9c4f2438a4134c48a3f1a3fab371d426` | `Route.MiloSettings` |
| Debug harness, kept behind Settings | none | `Route.Debug` |

## Order of work

1. Foundation, compiled. (lead)
2. A, B1, B2, C, D, E in parallel, one agent each.
3. Integration: compile Android and Web, walk the flow in the browser against the Stitch
   tap notes (Home → Today → Pull day → Lat pulldown → Add amount; Home → Milo; menu → each
   item), fix what breaks.

## Known gaps after Phase 5

- No real backdrop blur: Compose Multiplatform has none built in. Glass is a more opaque
  white instead. `Modifier.glass` is the single place to add a blur library later.
- Scenes are bundled in the app, not served from the backend, and are picked by tag rules,
  not tagged by Milo.
- Settings that are not part of the synced data (how much Milo speaks, cloud consent) live in
  memory until there is a small key-value store per platform.
- Photos in notes are links only; there is no picker or upload.
- Light theme only.
- First launch shows the onboarding flow and an empty Home; the demo plans are only a reset away
  in Settings or Developer tools.
