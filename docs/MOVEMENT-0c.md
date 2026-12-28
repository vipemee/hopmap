# Movement, parking, gap and upload fixes (PRIORITY 0c, branch mv-fixes)

Short note for the session that works on the phases plan (docs/PHASES.md) and for the viewer agent. What changes in what the phone STORES about movement. No coordinates in this file.

## Movement states

- The stored `movement` property of a point stays `stopped`, `walking` or `vehicle`. MV4 adds a fourth value, `unknown`, written while no usable GPS fix exists (see below). A reader that does not know a value MUST treat it as `walking`-like "no information" and never as proof of movement.
- Transitions to `vehicle` come earlier: one credible reading plus one extra fix 12 s later (probation), a bike speed of 2.5 m/s with few steps, a coarse fix proven by its displacement (MV1). Transitions from `vehicle` to `stopped` come earlier too (MV2, below). Phases built from the state labels will see rides start and end up to several minutes closer to the real times than in beta32.
- The cycles of a ride can contain one extra stored point (the probation fix), about 12 s after the cycle fix.

- DS1 to DS4: `vehicle` starts sooner again. A check can hold two extra stored points (12 s apart) instead of one; two checks at a vehicle speed with the distance to match switch at once; steps older than 20 s no longer count as walking; moving without steps asks for an extra fix. No new value, no contract change.

## Settings added (all Advanced, Reset restores them)

MV1: probation on/off, probation accuracy and delay, bike speed and step limit, coarse-fix accuracy, speed and displacement factor, the GPS teleport limit, the continuous-GPS station grace. See `auth/MvSettings.kt`.

MV2: slow readings (speed, count, window) and the shortened downgrade delay.

## Downgrade (MV2)

A ride is labelled `vehicle` until two good GPS readings under 0.5 m/s are seen about 2 minutes apart (before: 5 minutes after the first slow reading, and not at all while fused fixes without speed kept arriving, up to the 15 minute hold). Phases that end a ride at the first non-vehicle point will end it earlier.

## Steps end the vehicle state (VE1 to VE3)

- Two consecutive checks with walking steps and a walking GPS speed from a good fix change `vehicle` to `walking` at once. Unknown steps change nothing. Once walking steps were seen, a pause no longer restarts the 5 minute downgrade delay; without steps (red light, jam) that delay works as before.
- The points stored between the first steps and that change keep `movement` = `vehicle` (raw evidence, never rewritten). The phone keeps the times of each such walk (stored value `vehicle_walks`, times only, deleted with the trace) and applies them when it computes the days, the parking and the `activity` labels. No contract change: a reader uses `activity` and the day summaries, as before.

## Parking and gap flags (MV3)

- `gap_reason` values `timer_late`, `service_overdue` and `alarm_late` are not written on the first point of a cycle that ran late when the continuous GNSS stored fixes less than 120 s apart in between (36 such false flags in the owner's day). The contract is unchanged: the property stays optional and a reader that sees one still treats it as a gap.
- The parking record contract (docs/DAYS.md section 5) is unchanged; records appear sooner (3 minutes after the car stopped, or at the first accepted walking point), and for rides whose walk started up to an hour after the stop.

- DS5: the record is deleted when a drive leaves from within `mv_parking_leave_m` (100 m) of it (event `parking_left` in the phone's own log). A reader already handles a missing record. DS6: the parking detection also reads drives that the `movement` label missed; the stored labels are not rewritten.

## No GPS signal (MV4)

- New gap reason `no_gps_fix` (docs/DAYS.md section 2): on the first usable fix after at least 3 cycles with only coarse or non-GPS fixes. Old readers show it as "unknown" (the contract already says so).
- New status reason `no_gps_fix` and status `state` value `unknown` (docs/STATUS-REPORT.md); sentence key `status_no_gps_fix` with {since}. The viewer mirrors these later (see the report).
- While the state is `unknown` the movement state machine is NOT fed (no accelerometer guess, no state change): the stored class stays what it was, only the status, the raw points of those cycles (property `movement` = `unknown`, rejected points) and the events `no_gps_fix` / `gps_back` say it. Filtered points never carry `unknown`: a rejected fix is not in the filtered trace.
- Cycles back off to 3 minutes while there is no signal (never faster than the state's own interval). GPS cost: the cycles used to run every 64 to 119 s and each tried the GPS for up to the fix timeout; at 180 s about 40 to 60 percent fewer GPS attempts during a hole (a 23 minute hole: about 8 attempts instead of 15 to 20). Nothing more is spent.

## Upload (MV5)

No contract change. The offline queue leaves in one history batch file (before: one file per queued point, each trying `HHMM-0`, `-1`, `-2` ... until a free name; 251 of the 424 requests of one day were 412 answers). docs/UPLOAD-LAYOUT.md has a line about it. The hourly counters line gains `hist_batches` and `hist_names_taken`.

## Logging (MV6)

No contract change. Phone-side diagnostics only: the hourly counters line starts with `battery=NN% plugged=no|usb|ac|wireless`; the export header (`deviceState`) has battery, plugged, the status reason code, the failing-upload start and the queue size; `cycleOutcomes` is one line per cycle (time, provider, accuracy bucket, verdict, state, no coordinates, 1500 lines by default) that outlasts the text log; a GPS wait that ends without a GPS fix logs the satellites used and seen and the time to first fix; the repeated alarm lines are shown once per 5 minutes with a count.

(Nothing more is added to this note as they are done.)
