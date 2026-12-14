# Movement, parking, gap and upload fixes (PRIORITY 0c, branch mv-fixes)

Short note for the session that works on the phases plan (docs/PHASES.md) and for the viewer agent. What changes in what the phone STORES about movement. No coordinates in this file.

## Movement states

- The stored `movement` property of a point stays `stopped`, `walking` or `vehicle`. MV4 adds a fourth value, `unknown`, written while no usable GPS fix exists (see below). A reader that does not know a value MUST treat it as `walking`-like "no information" and never as proof of movement.
- Transitions to `vehicle` come earlier: one credible reading plus one extra fix 12 s later (probation), a bike speed of 2.5 m/s with few steps, a coarse fix proven by its displacement (MV1). Transitions from `vehicle` to `stopped` come earlier too (MV2, below). Phases built from the state labels will see rides start and end up to several minutes closer to the real times than in beta32.
- The cycles of a ride can contain one extra stored point (the probation fix), about 12 s after the cycle fix.

## Settings added (all Advanced, Reset restores them)

MV1: probation on/off, probation accuracy and delay, bike speed and step limit, coarse-fix accuracy, speed and displacement factor, the GPS teleport limit, the continuous-GPS station grace. See `auth/MvSettings.kt`.

MV2: slow readings (speed, count, window) and the shortened downgrade delay.

## Downgrade (MV2)

A ride is labelled `vehicle` until two good GPS readings under 0.5 m/s are seen about 2 minutes apart (before: 5 minutes after the first slow reading, and not at all while fused fixes without speed kept arriving, up to the 15 minute hold). Phases that end a ride at the first non-vehicle point will end it earlier.

## Parking and gap flags (MV3)

- `gap_reason` values `timer_late`, `service_overdue` and `alarm_late` are not written on the first point of a cycle that ran late when the continuous GNSS stored fixes less than 120 s apart in between (36 such false flags in the owner's day). The contract is unchanged: the property stays optional and a reader that sees one still treats it as a gap.
- The parking record contract (docs/DAYS.md section 5) is unchanged; records appear sooner (3 minutes after the car stopped, or at the first accepted walking point), and for rides whose walk started up to an hour after the stop.

(MV4 to MV6 are added to this note as they are done.)
