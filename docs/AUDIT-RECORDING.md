# Audit of the recording code: alarms, motion detection, transitions, refinement (2026-12-30)

Code read: branch `gps-wait` (0.1.0-beta50-dev1). No code was changed.
Proof levels: **log** = seen in the phones' diagnostic backups; **test** = reproduced on the real classes with a throwaway unit test;
**code** = read in the code only.

## Verdict

The parts are sound: small pure classes with tests, one movement state machine, one alarm scheduler, one position acceptance rule.
The assembly is not. The recording cycle exists in three hand-kept copies (service loop, sync alarm, map refresh) that have drifted
apart, and none of the three has a test. Fixes made in the first copy often never reached the second.

## A. Faults in the live path

- **A1 (log). A motion trigger delays the next check instead of advancing it.** `LocationForegroundService.loop`, end of the loop: after a
  trigger it waits until 60 s after the start of the last cycle (`motion_cycle_min_interval`), whatever the due time, and does not listen to
  the alarm meanwhile. In a vehicle a 15 s check becomes 60 s, about every 3 minutes. Backup of 29 Dec: 47 of 47 triggered vehicle checks,
  median 59 s. Backup of 30 Dec (overlaps the former): 40 of 40. The continuous GPS usually fills the trace; the state changes and the closing of a ride come late.
  Side effects: "the recording loop did not answer in 10 s" (48 to 55 times per backup), and false `recording_gap` events (75 of 75, 82 of 82).
  Fix: wait until the earlier of the due time and the debounce; ignore the trigger outside "stopped".
- **A2 (test). A ghost drive after parking.** The normal downgrade out of `vehicle` keeps `lastVehicleSpeedAtMs`; VE1 and
  `forceStopped` clear it. Two speedless fixes within the 5 minute hold (indoors after parking) bring `vehicle` back.
  Not found in the backups read. Fix: clear the hold on every exit from `vehicle`.
- **A3 (log, test). A car start confirmed as a walk by a non-GPS fix, without a step.** `walkProbation` / `zeroDisp` accept a fused fix and do not look
  at the steps. 30 Dec 05:23:49: 0 steps, 514 m in 254 s, reported speed 9.4 m/s, result `walking`. Fix: GPS fix needed, and known zero steps refuse a walk.
- **A4 (code). A refused non-GPS fix while stopped counts as a usable check** (`NoGpsFix.usable` lists only two refusals), so the "no GPS" explanation
  and the slower pace never start although nothing is recorded.

## B. The alarm copy (`SyncReceiver.publishCurrentIfSharing`) is weaker than the service

It ran 260 of 267 evaluations on the Samsung on 29 December, when the service was off.

| Rule | Service | Alarm copy |
|---|---|---|
| Accelerometer | read all the time | never read in the default upload mode: `moving=true` in 260 of 260 evaluations (log), so "still phone leaves vehicle" cannot work |
| Steps per second in the first evaluation | yes | missing: 3 m/s without steps gives `stopped` instead of `vehicle` (test) |
| "No GPS signal" mode (MV4), drive without GPS (GW2) | yes | missing |
| Continuous GPS in a vehicle | yes | missing |
| Extra probation fix stored in the trace | yes | missing |
| Parking after a stop, retries (ParkingTrigger) | yes | old rule: once, only on the change to walking |
| Retry and quick checks after a poor fix | yes | only the single coarse retry |
| Per-cycle ring log | yes | missing |

The map refresh is a third copy: no old-fix check (R3), no thinning, and it consumes the step reading, which lowers the step rate the next cycle sees.

## C. Concurrency

- **C1 (code).** Nothing prevents two cycles at once (service, alarm, map refresh). The movement state is read, changed and written in the preferences without a lock.
- **C2 (log).** The takeover of a late service after 25 s (MV11) is cancelled by the 60 s duplicate filter: 55 of 55 and 48 of 48 takeovers were skipped.

## D. Refinement afterwards (days, activities, phases)

- **D1 (test). A bike ride within 5 minutes of a car trip becomes a vehicle** (`nextToVehicle`, R4). Its proof is "the phone saw a vehicle for half of the time",
  but the live state calls every bike above 2.5 m/s `vehicle`; `ActivityGuess.guess` itself says that this proves nothing there. An owner's correction is respected.
  **Decided by the owner on 2026-12-30: this is the intended rule, not a fault.** A bike ride within 5 minutes of a car trip becomes a vehicle; a manual correction wins.
- **D2 (test). Two rules for "parking".** After the owner corrects a car trip to bike, the day says `rest`, the point labels still say `parking`.
  `DayPhases` also looks past a gap-only trip and past an earlier stay; `PhaseLabeler` does not (code).
- Otherwise coherent: the raw labels are never rewritten, the days and the phases share one segmentation, corrections survive a rebuild.

## E. Clutter

- About 119 settings in `MvSettings`, 49 values in `VehicleGate`, one `evaluate` of about 330 lines with 30 parameters, called with the full list in three places.
- Dead code: `PositionFilter`, `loadLastSpeedAtMs`, `lastEvalAtMs` (stored, never used). The older rules (`gate == null`) are reachable from tests only.
- Six separate mechanisms choose the next delay (interval, coarse retry, motion retry, follow-up, after-trip, no-GPS), plus the watch cap.
- The 500-line event list is about half `significant_motion`, plus the false gaps of A1: real events are pushed out within a day or two.

## Proposed order

1. **Small fixes, each with a test:** A1, A2, A3, D2, with GW1/GW2 already in this branch.
2. **One recording cycle** shared by the service and the alarm (then the map refresh), under one lock: section B, C1, C2, A4. Before the switch, replay the backups
   through the old and the new code and compare the state changes.
3. **Clean-up:** dead code, one planner for the next delay, fewer visible settings, the event list. D1 is decided (kept as it is).
