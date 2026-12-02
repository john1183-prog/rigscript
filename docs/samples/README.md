# Sample scripts

## v2_showcase.json

One script that exercises every field V2 has added so far (acting motion, expressions and mood idles, locomotion, the `act` verbs with `actTarget`, `emote`, `pose` left out). Paste it into the script editor of any project; with narration you also see the speech mouth and the talk sway, without it you still see everything else. It runs 125 seconds, and a caption on screen names the section being shown. It is checked by `ShowcaseSampleTest` (parses, validates with no warnings, covers every verb, emote and expression, runs at all four acting levels). **Extend it whenever a phase adds a field**, and keep that test passing.

| Time | Section | What to look at |
|---|---|---|
| 0 to 19 s | 1. Settle | forearm and head trail the body, anticipation, overshoot, the tiny hold drift |
| 19 to 48 s | 2. Moods | soft expression changes, eye drift, breathing rate and depth per mood |
| 48 to 63 s | 3. Walk | the mood idles pause while it walks and return after |
| 64 to 101 s | 4. Intent verbs | all ten `act` verbs; a circle at the top right (84 to 101 s) is the target for `layer:logo` |
| 103 to 123 s | 5. Emotes | all nine `emote` marks |
| 123 to 148 s | 6. Kinetic text | block, then words, then letters entering one by one |
| 148.5 to 172 s | 7. Behaviors | a swing, a spin, a pulse, an orbit, a drift and a chain of followers |
| 172.5 to 184.5 s | 8. Audio reactions | needs narration audio: a circle that pulses on the bass, one that swells with the voice, a bar that flicks on the treble, a title whose glow follows the sound; a circle at the top left reads the background music and stays still without any |
| 185.5 to 200 s | 9. Transitions and emitters | six scene-change styles one after another (a wipe in from each side, a white flash, a dip to black), rising gold sparks bottom left (186 to 193 s) and drifting pale dots top right (193.5 to 199.5 s) |
| 200.5 to 212 s | 10. Camera reactions | needs audio: the camera zooms in on the narration's bass hits (201 to 206 s) and shakes with the background music (206.5 to 211.5 s); without audio the camera stays still |

It also uses named beats (WP3.3): a `markers` table (`settle`, `wave`, `logo`), event times and the logo window written as `"@settle"`, `"@wave"`, `"@wave+2.5"`, `"@logo"`, `"@logo+17"` (they resolve to the times the script always had), and one deliberate blink at `"@wave+0.4"` (10.9 s).

How to compare (Acting Off against Normal) is in `TEST_CHECKLIST.md`, section 3.
