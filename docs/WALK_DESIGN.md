# Figure model and walking: the port (approved by John, 29 Dec 2026)

Approved: the walk as in the prototype video, feet drawn on walking or turned figures, old projects unchanged (turn 0 and
not walking draws today's pixels). The reference for every number is `tools/acting_proto/walk_proto.py`
(`python3 walk_proto.py` measures and renders; `--sheet 1,2,3` writes frames). Read the script, do not re-derive.

## F1, the figure model
- A skeleton that is data (joints, parents, lengths), so any character fits; any number of figures.
- Units are the figure scale dimension: torso 0.22, neck 0.08, head radius 0.072, arm 0.12 + 0.10, leg 0.14 + 0.14,
  foot 0.07, line 0.06. Standing hip height 0.2773; half stance 0.0365; `_r` limbs are screen right at turn 0.
- World x right, y up, z toward the viewer; `turn` 0 faces the viewer, +90 faces screen right; orthographic.
- Old pose angles lie in the front plane (z = 0), so at turn 0 the draw order and pixels are today's.
- Draw order by segment depth, ties by today's order. Far limbs shade toward the background, one tone per whole limb
  (0 at z = 0, half at z = -0.03).
- Face on a sphere: eyes at azimuth 20 degrees either side, mouth 23.6 degrees below; yaw shown = yaw - 13 sin(yaw) so
  a profile stays readable; drop an eye when cos(azimuth) < 0.28. The eyes lead the head, the head leads the body (0.11 s).

## W, walking
- Plan footsteps first: n = round(distance / (stride x leg)). The leading foot is on the side walked toward; the last two
  steps land in the standing stance, facing the end turn. A planted point never moves.
- Hip distance along the path is closed form: v T (F(ua) - F(ub)), F the integral of smoothstep. Seek equals play.
- Step time T = 1 / cadence, swing = (1 - duty) 2T; the first and last two swings are capped at 0.92 T, so a run starts
  and stops on the ground.
- Hips: rest - crouch + bob cos(2 pi (phase - peak)), then softly capped so both legs reach (blend the cap in only while
  walking, so standing is today's pose). Legs: two-bone solve, knee pole forward and 0.22 out. Arms swing against the
  legs, forearms later than upper arms.
- Feet: heel strike, heel rise about the toe, swing arc with lift and peak; a run kicks back; a march reaches early so the
  knee comes up. A figure without feet only lifts the leg end straight up.
- Start with anticipation, stop with a damped settle. Turn in place by small steps. A turn goes as far as asked (360
  means 360, do not wrap the angle); a walk turns the short way.
- A path gives position and heading at a distance, so curves work.
- Styles are plain numbers (`BASE`, `STYLES`): normal, brisk, stroll, tired, happy, sneak, march, run. A custom style is
  those numbers saved by name in the project, editable by JSON and by hand.

## Port order
1. Pure `engine/figure/` (model, projection, draw list) and `engine/walk/` (planner, pose at time t, styles), pinned to
   rows the prototype emits (add `--emit-reference`, times k/64; count the rows).
2. JSON: `walk` on an event (where to, style name or numbers, end turn), `turn` per event, project `walkStyles`;
   validator, settings, prompt (byte-identical mirror). `walk_a` / `walk_b` keep working as today.
3. Canvas, then GLES, draw the same list.
4. Tests: planted point 0 px, no leg short, no knee backwards, seek equals play, turn 0 goldens unchanged; checklist and
   self-test.
