# RigScript V3: release notes (the Live Document campaign)

Closed 27 Dec 2026 at build `be2bdbd` (CI run 52114111334: 904 tests, 0 failed; emulator: Canvas 20/20, GLES 6/6). **Nothing in V3 has been tried on a phone.** `TEST_CHECKLIST.md` lists what to try, steps 73 to 92; the screens named below have been compiled and never seen.

## What is new

- **One document.** A project is one JSON document (script, appearance, export, music, reference, audio, media, motion settings, app look). The AI and the in-app controls edit the same thing, with shared undo and redo.
- **Every setting from JSON.** 93 of 93, and the controls are generated from the same list, as is the Settings Sheet the AI is given.
- **Live.** A Live tab applies pasted or typed patches while the preview plays, with a history you can jump through.
- **Sounds made in the app.** Recipes and music patterns are synthesized (with a step grid and audition). The 14 bundled sound files are gone; their names now play recipes.
- **Your own media on the timeline.** Pictures, sounds and video clips, placed for a chosen time, with speed, filters, colour adjust and (sounds only) reverse. An imported sound can move the mouth and drive audio reactions.
- **Drawing.** A path layer written as JSON or drawn with a finger, which can draw itself on and repeat into backgrounds.
- **App look.** Accent colour, light or dark, spacing.
- **Big projects.** Saved, reopened and edited in parts; the arbitrary creative caps were raised.

## Measured (CI and emulator, not a phone)

| What | Before | Now |
|---|---|---|
| One script field changed on 10,000 layers | 761 ms | 0.14 ms (the first change of a session still takes about 0.4 s, once) |
| Text applied to 10,000 layers | 424 ms | 59 ms |
| Debug APK / release-like APK | 17.6 MB / 2.1 MB | 11.2 MB / 1.9 MB |
| Synth render, 16 filtered voices | | 39 times real time |
| Drawing, Canvas against GLES | | mean difference 0.15 of 255 |

## Gates

| Gate | Result | Evidence |
|---|---|---|
| G1 every setting from JSON | pass | `rigcheck.py gap`, run in CI by `RigcheckGapTest` |
| G2 registry parity | pass | `SettingsRegistryTest` |
| G3 documents and old projects survive | pass | 200 random documents; `LegacyJsonTest`, `ProjectDocTest` |
| G4 patches: inverse, atomic, caps | pass | `DocPatchTest` |
| G5 one action, one apply; both views agree | pass on the JVM; screens unseen | `EditorPresenterTest`, `ControlModelTest` |
| G6 200 undo steps; a drag is one step | pass | `DocStoreTest` |
| G7 Settings Sheet and prompt | pass | sheet current; prompt 42,259 of 49,152 bytes, both copies equal |
| G8 launch safety | pass | `DocLaunchSafetyTest`; no database schema change |
| G9 budgets | **half** | document budgets asserted in CI; start-up, frame time, memory and export speed **not measured** (they need the phone, step 73) |
| G10 big scripts | **half** | 447, 2,000 and 10,000 layers import in CI; **not imported on a phone** (step 82) |
| G11 checklist | written | steps 73 to 92, none run |
| G12 no bundled audio | pass | CI step; 14 recipes; imported clips still win |
| G13 synth | pass | bit-exact, null test against the export mix, speed |
| G14 media | **half** | seek gives the same frame, missing files warn; memory with 50 pictures **not measured** (the cache is limited to 64 MB) |
| G15 drawing | pass | `PathTest` round trips; `PathSmokeTest` on the emulator |

## Not there

- **Export speed and heat were not worked on enough to claim anything.** The last phone measurement (V2, 11 Dec) was about 15 minutes for a 3:42 video at 1080p on Canvas. This is the first job of the lighter, faster phase.
- The export is always H.264 MP4. `export.outputFormat` is stored and does nothing, so there is no WebM and no transparent background.
- Video cannot run backwards, speed changes the pitch, and speed and colour cannot be keyframed.
- Drawings have no eraser or point editing, and stretch if the video's shape changes.
- No external live channel (phase L5 was not built, by choice).
- A pasted settings object in the Live tab cannot replace the whole script.
