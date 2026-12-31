# Days, trips, stays, parking and statistics (shared contract, phone and viewer)

Status: SPEC v1, written by the phone agent (D0-1, D0-2), 2026-12-12. Readers: the phone app (Days, Stats, Parking,
GPX) and the desktop viewer (hopmap-viewer, tasks V-D1 to V-D6). Anything marked MUST is part of the contract.
All example values below are synthetic. The screens and their wording are in `DAYS-UX.md` (a PROPOSAL).

Owner decisions this document relies on (WORKPLAN.md, Priority 1): everything is computed on the phone from the
FILTERED trace; NO long-term data (summaries live only as long as the trace they come from); speeds are shown as
percentiles, never the single maximum; the upload of summaries to the viewer copy depends on the owner decision
q7 (open, proposed yes) and is OFF by default.

## 1. Principles

1. The phone owns the data. The viewer only reads (including `mode_user`: the viewer never writes a correction).
2. A summary holds NO coordinates and no address: durations, distances, speeds, steps, mode only.
3. A summary lives exactly as long as the trace of that day (section 8). Nothing outlives the recording period.
4. Never claim more than known: a guess carries a confidence, a day with a gap says "at least".
5. Unknown fields and unknown versions are ignored by every reader (section 9.4).

## 2. Common conventions

- Times: epoch milliseconds (phone clock), as in the other contracts. Durations in whole seconds (`_s`), distances
  in whole metres (`_m`), speeds in km/h with one decimal (`_kmh`).
- A DAY is a local calendar day of the phone: `date` = `"YYYY-MM-DD"` in local time, `tz_offset_min` = the UTC
  offset in minutes at 12:00 local time that day (example 60). The day boundaries are local midnight; on a
  daylight-saving day a day lasts 23 or 25 hours and readers MUST use the times, never "24 h".
- A stay or trip belongs to the day in which it STARTS and is kept whole in the summary even if it crosses
  midnight; a display may cut it at midnight (the phone's day timeline does).
- Modes (`mode_guess`, one of): `walk`, `run`, `bike`, `vehicle`. Corrections (`mode_user`, one of): `walk`,
  `run`, `bike`, `vehicle`, `car`, `train`, `bus`, `tram`, `other_vehicle`, `other`, or `null` (not corrected). The EFFECTIVE
  mode is `mode_user` if not null, otherwise `mode_guess`; every statistic and export uses the effective mode. (UI-A1, 2026-12-15: `vehicle` is also a valid correction: the owner confirms the detector's own word without choosing a sub-type; it counts as the Car colour family. FB6, 2026-12-28: `car` and `other_vehicle` are read as `vehicle` everywhere, in `mode_user` and as keys of `byMode` (add their seconds, metres, trips and histograms): one activity, "Vehicle". The phone no longer writes nor uploads them; days stored or uploaded before may still hold them, and a reader MUST accept them. UI-A2: a viewer shows the activity as a plain word, without "?"; bold only when `mode_user` is set.)
  A reader MUST accept an unknown mode string and show it as "Other" (never fail).
- Gap reasons are the F5 codes (`process_restarted`, `alarm_late`, `service_overdue`, `timer_late`, `location_off`,
  `permission_missing`, `recording_off`, `no_fix`, `no_gps_fix` (MV4: only coarse or non-GPS fixes for several cycles), `unknown`); `gap_movement` is the F11 value stored on the first
  point after the gap (string, optional). Unknown reason strings are shown as "unknown".

## 3. Day summary

```json
{
  "v": 1,
  "date": "2026-12-11",
  "tz_offset_min": 60,
  "rev": 3,
  "builtAt": 1797000000000,
  "final": false,
  "atLeast": true,
  "steps": 8412,
  "totals": { "moving_s": 3900, "still_s": 61000, "gap_s": 9000, "distance_m": 12300 },
  "byMode": {
    "walk":    { "s": 1500, "m": 1900, "trips": 3, "hist": [[3, 120], [4, 900], [5, 480]] },
    "vehicle": { "s": 2400, "m": 10400, "trips": 1, "hist": [[12, 300], [30, 1200], [48, 900]] }
  },
  "stays":  [ ],
  "trips":  [ ],
  "parking": { "start": 1796995000000, "tripStart": 1796993000000 }
}
```

| Field | Meaning |
|---|---|
| `v` | 1. A reader MUST ignore a day with `v` above 1. |
| `rev` | counter, increases at every rebuild of this day (a reader keeps the highest). |
| `builtAt` | when the phone built it. |
| `final` | true once the day is over and finalised (section 8); a day with `final` false may still change (today, yesterday). |
| `atLeast` | true if the day has any gap: every total of the day is then "at least" (a reader MUST show "at least" or an equivalent mark next to totals and never present them as exact). |
| `steps` | hardware step counter total for the day (D2). `null` or absent when the counter is unavailable: show nothing, never 0. |
| `totals` | `moving_s` time in trips; `still_s` time in stays; `gap_s` time with no data; `distance_m` over all trips, gaps excluded. |
| `byMode` | per EFFECTIVE mode: `s` moving seconds, `m` metres, `trips` count, `hist` the speed histogram (section 6). Only modes present. |
| `parking` | optional: ONLY the times of the parking (no position): `start` when the walk after the drive began, `tripStart` start of the vehicle trip. The position is in the parking record (section 5). |

## 4. Trip record and stay record

```json
{
  "id": 1796993000000,
  "start": 1796993000000,
  "end": 1796994500000,
  "mode_guess": "vehicle",
  "confidence": 0.82,
  "mode_user": null,
  "distance_m": 10400,
  "moving_s": 1450,
  "mean_kmh": 25.8,
  "p5_kmh": 9.0,
  "p50_kmh": 31.4,
  "p95_kmh": 48.6,
  "hist": [[9, 60], [31, 600], [48, 300]],
  "steps": 40,
  "gaps": [ { "start": 1796993800000, "end": 1796994100000, "reason": "no_fix", "movement": null } ]
}
```

Trip: `id` = `start` (unique within the phone). `confidence` 0 to 1 (two decimals) is the phone's own estimate for
`mode_guess`; the original guess is always kept next to `mode_user`. `moving_s` = seconds spent moving (gaps and
pauses excluded). `mean_kmh` = `distance_m` / `moving_s` (section 6.2). `p5_kmh`, `p50_kmh`, `p95_kmh` are the
slow, typical and fast speed of that trip (section 6.1); there is NO maximum field and a reader MUST NOT compute or
show a single maximum. `hist` is the trip's own histogram (kept on the phone; not in the upload file, section 9).
`steps` optional. `parts` optional (absent = 1): the number of recorded trips this trip stands for after a correction merged
them (section 12 item 32); a viewer displays the trip it receives and NEVER merges trips itself. `gaps` lists the flagged gaps INSIDE the trip: a gap is never silently merged; a trip with a gap
is `partial` for display ("at least" distance and duration). Distance is the sum over continuous parts only, the
straight line over a gap is never counted.

```json
{
  "start": 1796950000000,
  "end": 1796985000000,
  "place": 1,
  "gaps": [ { "start": 1796960000000, "end": 1796970000000, "reason": "process_restarted", "movement": null } ]
}
```

Stay: `place` is a LOCAL PLACE INDEX, a small integer (1, 2, 3...) assigned by the phone to stays that are close to
each other. It is stable for the stays still in the recording period and is not reused for another place while any
stay of the first place remains. No street address, no name and no coordinates are in the summary; the phone may
let the owner give a name to a place on the phone only (stored with the places, inside the trace retention, never
uploaded). A viewer shows "Place 1" and finds it on the map from the trace points inside `start`..`end`.

## 5. Parking record (phone only unless the owner switches sharing on)

Written when a vehicle trip ends and walking starts within a few minutes (setting); otherwise it was a stop in
traffic. Kept: the latest one (setting: how many, default 1). How the phone decides is in section 12, items 12 to 16.

```json
{ "v": 1, "kind": "parking", "at": 1796995000000, "lat": 0.0, "lon": 0.0, "accM": 8.0, "tripStart": 1796993000000, "manual": false }
```

It is the only place (besides stays, which are not coordinates) where a coordinate is stored apart from the
trace. It lives inside the trace retention (section 8) and is deleted by "Delete all my trace". The viewer copy
(section 9.3) is a separate small file with its own switch, OFF by default.

## 6. Statistics rules (MUST, phone and viewer)

### 6.1 Speed histogram and percentiles

- A speed sample is the implied speed between two successive good fixes of the same continuous part (F11), weighted by
  the seconds between them. Intervals that span a gap, and intervals below the "moving" threshold (setting,
  `moving_min_kmh`, default 1.0), are NOT samples. So `hist` is a time-weighted distribution of the speed while
  moving.
- Bins are 1 km/h wide: bin `i` holds speeds in [i, i + 1). Bin 150 holds everything from 150 km/h up. `hist` is
  sparse: a list of `[bin, seconds]`, bins ascending, seconds as whole numbers.
- Merging days or trips = adding the seconds bin by bin (exact; it is why the histogram is kept instead of a
  percentile, which cannot be merged).
- Percentile p of a histogram: total W = sum of seconds, target T = p x W; walk the bins in ascending order to
  the bin b where the cumulative seconds reach T; result = `b + (T - cumBefore) / seconds_of_b` (linear inside the
  bin), in km/h. Percentiles used: 5, 50, 95 (the 95th is a setting, `stats_fast_percentile`).
- TOLERANCE (the test in D7-4 MUST assert it): the merged percentile differs from the exact time-weighted
  percentile of the raw samples by at most 1.0 km/h (one bin) for speeds below 150 km/h. Readers do not pretend
  to more: show whole km/h in lists.
- The slow figure is p5 of the moving speed, never 0. The fast figure is p95. There is NO maximum speed anywhere:
  not stored, not computed, not shown (a single GPS outlier or a train would define it).

### 6.2 Other statistics

- Mean speed while moving = total metres / total moving seconds of the group (a trip, a mode over a period); never
  the mean of the percentiles and never including stays or gaps.
- Time spent and distance per effective mode: sums of `s` and `m` of `byMode`. Number of trips: sum of `trips`.
- Steps: daily value, "daily mean" = mean over the days that have a value (days without `steps` do not count as 0),
  "best day" = the largest day value.
- A period (week, month, whole recording period) covers only days present; the screen states the period
  ("last 30 days"). Days with `atLeast` true are counted and the period is shown "at least" if one such day is in it;
  the screen also gives the count of days with gaps and the number of trips whose mode is only guessed.
- Rebuilding: past days (`final` true) are never recomputed from thinned data in a way that changes totals.

## 7. GPX export (phone; the viewer does the same from the trace it has, V-D2)

- GPX 1.1, one `<trk>` per trip (name = effective mode and local date and start time, for example "Walk
  2026-12-11 08:42"), a whole day or a range = one `<trk>` per trip in order. Stays are not exported as tracks.
- One `<trkseg>` per continuous part. A flagged gap (and any gap in the points) ends the segment and starts a new
  one; the points are never joined across a gap.
- Points from the FILTERED trace only (the raw trace is never exported). `<time>` in UTC (ISO 8601) always;
  `<ele>` only if the point has one; coordinates rounded like the diagnostic export (6 decimals). No other
  extension and no account data. A reversed track (D8) is the same format with the order of points reversed (time
  stamps are then omitted, not invented).

## 8. Retention and deletion (MUST)

- Day summaries, the place table and the parking record are kept exactly as long as the trace: the retention
  setting (recording period, 30 days by default). The purge that deletes the trace of a local day deletes the
  summary of that day in the same operation; changing the retention setting changes both.
- Nothing is kept for statistics beyond that: "this month" and "all" mean "within the recording period".
- A summary of a day is finalised once, after the day is over (`final` true). Today and the day before are rebuilt
  when the Days screen opens or after a change.
- "Delete all my trace" and unpair delete the summaries, places, the parking record, and the uploaded `days/` files
  and `parking.sealed` (section 9), like the base and `viewer-delta/` today.
- Stored on the phone encrypted like the trace (the F4 data key), about 1 to 3 KB per day.

## 9. Optional upload to the viewer copy (owner decision q7; OFF by default)

### 9.1 Switch and rhythm

- Phone setting `days_upload_enabled` (default OFF; the owner's answer to q7 decides the product default).
  When OFF nothing below is written and nothing is deleted except by the rules of section 8.
- At each upload slot (`UPLOAD-LAYOUT.md` section 2) the phone writes a month file ONLY if a day of that month
  changed since the last write (a `rev` increased or a day was finalised) and at most once per
  `days_upload_min_interval_ms` (default 60 minutes: a seal costs one key derivation, as for the deltas). A day
  changing only because time passed costs nothing: no change, no request.

### 9.2 File

```
HopMap/solo/<deviceId>/days/<yyyy-mm>.sealed
```

The seal: `SEAL-V2.md`. When the phone moves to version 2 it writes these files and `parking.sealed` again, at once.

`<yyyy-mm>` is the LOCAL month of the days it holds. One small file per month (at most about 31 days x 3 KB),
written with a plain `PUT` (overwrite, one writer per device folder, `days/` created with MKCOL, 405 = exists).
Sealed like the viewer copy (`PAIRING-V2.md`: the same passphrase and seal as `viewer-delta/` files). Envelope:

```json
{ "v": 1, "kind": "hopmap-days", "month": "2026-12", "seq": 12, "exportedAt": "2026-12-11T20:00:00Z",
  "days": [ { "...": "day summaries of section 3, without the per-trip hist and without the parking times" } ] }
```

- `seq` increases at every write (a reader keeps the highest and ignores an older replay). The file always holds
  EVERY day of that month still in the retention (a full snapshot of the month, so the viewer needs no delta logic).
- The per-trip `hist` is left out of the upload (the per-mode `byMode.hist` stays: it is what statistics merge).
  `place` indices stay; names and coordinates never leave in this file.
- A month whose days are all purged: the phone deletes the file in the same purge (section 8), best effort at the
  next slot.

### 9.3 Parking file (separate, own switch)

`HopMap/solo/<deviceId>/parking.sealed`: the parking record of section 5 in the same seal, overwritten when it
changes, deleted with the record. Phone setting `parking_upload_enabled`, default OFF, independent of the days
switch, because it carries a coordinate (the viewer copy of the trace already does, but the owner decides this
separately). It is what V-D3 reads.

### 9.4 What old software ignores

- An OLD viewer never lists `days/` nor reads `parking.sealed`: it works as before. An unknown file in the device
  folder MUST be ignored by every reader (it already is today).
- An OLD phone writes neither file: the new viewer says in one line "this phone does not send day summaries"
  (V-D6) and still builds trips, GPX and a basic Days screen from the trace it has (V-D1, V-D2).
- A reader MUST ignore a file or a day with `v` above 1, unknown fields, and `kind` values it does not know.
- Versioning: `v` is bumped only for a change an old reader cannot ignore; adding fields does not bump it.

## 10. Privacy summary

| Item | Coordinates | Where | Leaves the phone |
|---|---|---|---|
| Day summary, trip, stay | none | phone database, encrypted | only if q7 yes, as `days/<yyyy-mm>.sealed` (sealed) |
| Place table (centroid per place) | yes | phone, inside the trace retention | never |
| Parking record | yes | phone, inside the trace retention | only if `parking_upload_enabled`, sealed |
| GPX export | yes | share sheet, owner's choice | only where the owner sends it |
| GPX of the way back, hand-off to a navigation app (D8, geo: link or web directions link) | yes | owner-triggered, after a warning | to the app the owner chooses, never automatic; no Google library or API in HopMap |

What a reader of `days/` learns: when the owner is at a place and for how long, how they moved and how far, steps.
It is behaviour data: this is why it is a separate, off-by-default switch whose text says so.

## 11. What the viewer agent must do (mapping to hopmap-viewer/WORKPLAN.md V-D1 to V-D6)

- V-D1 Days screen: build the list and the day timeline from `days/<yyyy-mm>.sealed` (sections 3, 4); a click on a
  row centres the map on the trace points between `start` and `end` (the viewer holds the trace). Without the file
  it MAY derive stays and trips itself, with the same rules; then it MUST NOT show the phone's `mode_user`.
- V-D2 GPX: section 7 from the trace it already has; works without day summaries.
- V-D3 Parking marker: read `parking.sealed` (section 9.3); hide it when absent; distance to the current position.
- V-D4 Stats: section 6 from `byMode`, merging histograms; period = recording period only; never a maximum; "at
  least" and the counts of section 6.2.
- V-D5 Correction: the viewer shows `mode_user` and `mode_guess` read-only. This contract defines NO write path
  (a write path would need a signed request file like `watch.req`; out of scope). V-D5 can stay "read-only" as
  written.
- V-D6 Old phones: tolerate absence of `days/`, ignore `v` above 1, one line of explanation.
- Changes needed in the viewer workplan: V-D3 should name the file (`parking.sealed`) and its own switch; V-D1 and
  V-D4 should name `days/<yyyy-mm>.sealed` and say "needs the owner's answer q7; until then the viewer derives
  nothing and shows the one-line message".


## 12. Phone implementation notes and contract changes (D1 to D4, 2026-12-12)

Written while building D1 to D4 on branch `d1-days`. Anything a viewer reader must know:

1. GAP-ONLY TRIP (new). Two stays on either side of a flagged gap that are farther apart than the place radius are
   joined by a trip that holds only the gap: `moving_s` 0, `distance_m` 0, `hist` empty, exactly one entry in `gaps`,
   `mode_guess` taken from the gap's `movement` (`vehicle`, `walk`) or `unknown`. A reader shows it as a muted "Not
   recorded" row, never as a trip, and never counts it in `byMode` or `trips`. Mode `unknown` joins the modes of
   section 2 (a reader already shows an unknown mode as "Other").
2. `confidence` is `null` and `steps` of a trip is absent until D6 and a later step task: a reader MUST accept both.
3. Time and distance of a trip come only from intervals between the points of the move itself. The long interval
   from the last still point to the first moving one (mostly waiting) is neither time nor distance; intervals below
   `moving_min_kmh` (pauses, red lights, GPS jitter) are neither. So `moving_s` is a little under the clock time of
   the trip and `mean_kmh` is a mean while moving.
4. A day total (`totals`, `byMode`) is the sum over the stays and trips that START in that day, each kept whole
   (section 2 already said so). The phone's day timeline still cuts a stay at midnight for display ("00:00 - 07:40"
   from the previous day's overnight stay).
5. Stored phone-only field `empty` (true): a day that has trace points but no stay and no trip is stored so it is not
   rebuilt at every opening; it is never listed and MUST NOT be uploaded.
6. `final` becomes true `finalize_after_h` (setting, default 24) after the end of the local day: a day is rebuilt at
   every opening of the Days screen until then (today and the day before), and never afterwards.
7. Steps (D2): a read of the hardware counter adds the difference since the previous read to the local day of the
   read; after a reboot (the counter went down) the new value itself is added (the counter restarted at 0) and
   becomes the baseline, so nothing is negative or doubled; a read that spans midnight is split in proportion to the
   time on each side; the first read ever only stores a baseline. `steps` is absent (null) when no step total is
   stored for the day and a total of 0 is treated as absent: a reader MUST NOT show "0 steps".
8. Place table: indices only grow; a place is deleted when the last day that used it has left the recording period;
   a name given on the phone is stored in the same encrypted row and never leaves the phone.
9. All thresholds of the segmentation are Advanced settings (defaults): shortest stay 5 min, place radius 150 m,
   shortest trip 100 m, silence counted as a gap without reason 3 h (reason `unknown`), moving from 1.0 km/h, moving
   without a stored state from 4 km/h, shortest change of mode 120 s, day closed after 24 h.
10. Unpair does not delete the summaries today: unpair keeps the local trace, and the summaries follow the trace.
    Nothing is uploaded yet (q7 not built), so there is no `days/` file to delete either. "Delete all my trace"
    deletes the summaries, the daily steps, the place table (names included) and the GPX files in the app cache.
11. GPX (D4): an exported trip uses the filtered points between `start` and `end`; the segment also breaks at any
    silence longer than the gap setting. The name is "<Mode> <local date> <local time>"; the mode word comes from the
    effective mode ("Vehicle" until the owner or D6 says Car, Train...).
12. STEPS PERMISSION (D2-3). The hardware step counter is delivered to an app only if it holds the Android runtime
    permission ACTIVITY_RECOGNITION (shown to the owner as "Physical activity"); the system log of the dev phone said
    so ("Tried enabling a sensor (Step Counter) ... without holding android.permission.ACTIVITY_RECOGNITION"), so
    before this change no day had steps. A reader MUST therefore expect days WITHOUT `steps` (field null or absent)
    from phones where the owner did not allow it: show nothing, never "0 steps". The phone asks only when the owner
    taps the Steps line of the Days screen or the Steps row of Settings, after an explanation; the permission is used
    for nothing but the step count (stored as a daily total, on the phone) and the walking hint of the movement state.
    Without the permission the phone does not read the counter at all and forgets its baseline, so steps walked
    while it was off are never added to a day later.
13. PARKING DETECTION (D5-1). The phone applies `ParkingRule` to the filtered trace of the last `parking_lookback_min`
    minutes (default 120) at the moment the movement state becomes "walking"; it adds no GPS request and no notification.
    A parking is the end of the latest drive (a run of consecutive "vehicle" points, no gap inside) that is followed by
    a "walking" point with NO gap between them. The drive must last at least `parking_min_drive_s` (120 s) and cover
    `parking_min_drive_m` (300 m). `at` is the moment the car came to rest: the first point of the trailing stretch of
    the drive whose speed between points stays under `parking_rest_kmh` (5 km/h), because the stored "vehicle" label
    lags by minutes behind the stop. Walking must be seen within `parking_walk_within_s` of `at` (default 600 s: the
    state machine itself needs about 5 minutes to leave "vehicle"); otherwise it was a stop, not a parking. The position
    is the first point from the rest point to the end of the drive whose accuracy is at most the good-fix setting
    (20 m); with no such point nothing is recorded (the owner can mark by hand). VE4: a walk faster than
    `parking_rest_kmh` that is still labelled "vehicle" does not move the rest point, when its points carry steps
    (`mv_parking_walk_steps`, 15) at foot speed; without steps the rule is unchanged. DS5: a `no_gps_fix` gap whose two
    ends are less than `mv_parking_near_m` apart is no gap. DS6: a stretch of `mv_parking_drive_leg_m` (100 m) or more
    between two points at `parking_min_median_kmh` or more, with fewer than `mv_parking_drive_steps_100m` (30) steps per
    100 m, is read as a drive whatever its label.
14. A stop in traffic is a stop after which the drive goes on: no walking follows, so no record. A drive followed by a
    gap (train underground, phone off) gives no record. A train or a bus with continuous GPS that is left on foot
    looks like a car: it is recorded too (D6 will let the owner correct a trip; the record can be forgotten with the
    "Forget" button of the Parking card).
15. Two parkings in a row: the later one replaces the earlier one when `parking_keep` is 1 (default). The records are
    keyed by `at`; a record is written once (a repeated detection of the same parking is ignored, and a parking the
    owner forgot does not come back). DS5: a record, also a manual one, is deleted when the trace goes away from within
    `mv_parking_leave_m` (100 m) of it and the first `parking_min_drive_m` are a drive with few steps. A bus or train
    taken that close to the car looks the same. A way with a gap in it deletes nothing.
16. Storage: table `parking` of the encrypted store (database version 4), content encrypted with the F4 data key, one
    JSON text per record exactly as in section 5 (`manual` true and `accM` 0 for a long-press mark, `tripStart` 0). It
    is deleted by the purge that deletes the trace older than the recording period and by "Delete all my trace". The
    upload (`parking_upload_enabled`, default OFF, section 9.3) is NOT built: the setting does not exist yet and
    nothing is ever sent. The Parking card can hand the coordinate to another app (a `geo:` link, the Android chooser),
    only when the owner taps "Open in another app".

Written while building D6 (activity guess and correction) and D7 (Stats), branch `d6-d7`, 2026-12-12:

17. ACTIVITY GUESS (D6-1). `mode_guess` is now one of `walk`, `run`, `bike`, `vehicle` (and `unknown` for a gap-only
    trip, item 1). `confidence` (0 to 1, two decimals) is filled for every trip that has moving time and stays `null` for
    a gap-only trip; item 2 is superseded. A trip is guessed from the TYPICAL speed (p50) and the FAST speed (p95) of its
    histogram, the share of its moving time whose stored movement state was "vehicle", and, only when the phone has at
    least 60 s of step data inside the trip, the step rate. Without steps the guess still works from speed alone:
    typical speed up to 6.5 km/h is a walk; 6.5 to 11 km/h without steps is a run at confidence 0.45 (it can be a slow
    bike: speed alone cannot tell); 11 to 30 km/h is a bike (0.55 to 0.8, lower toward the car border); a typical speed
    of 30 km/h or more, or a fast speed (p95) of 40 km/h or more, is a vehicle (0.8 to 0.9). With steps: a step rate of
    0.8 per second or more at a speed under 16 km/h is on foot (walk below about 6.5 km/h, run above; 0.7 to 0.9), a rate
    under 0.3 per second means no steps (a bike at a bike pace, a crawl in a jam stays vehicle). A gap in the trip lowers
    the confidence by 0.1, fewer than 60 s of moving time caps it at 0.4. "vehicle" stays one class: train, bus, tram and
    car are told apart only by the owner (item 19). Every threshold is an Advanced setting (`guess_*`, with the reset
    of the Advanced settings), none is a contract value: a viewer MUST NOT recompute the guess, it reads `mode_guess`
    and `confidence`. Since 0.1.0-beta50 (R4): a `bike` that the phone's own state called "vehicle" for at least half of its moving
    time, without steps, and that touches a vehicle trip with no stay between them, becomes `vehicle` (0.5) whatever its confidence
    (a car in town has the speeds of a bike); a trip the owner corrected is never touched. A step reading covers the time since the
    previous reading (up to `guess_steps_span_s`, 300 s), so `step_rate` is 0, not absent, on a short drive with a working counter.
18. NEW OPTIONAL TRIP FIELDS (D6-1), all ignorable by a reader: `steps` (steps counted inside the trip, absent without
    step data), `step_rate` (steps per second of moving time, absent without step data), `vehicle_share` (0 to 1),
    and `guess_fp` (a number, PHONE ONLY: it says which guess settings made the guess, so the phone can recompute a
    stale guess from the stored evidence; it MUST NOT be uploaded). A trip stored before D6 has none of them: the phone
    re-guesses it once from its stored speeds with `vehicle_share` taken from its old label (walk 0, vehicle 1); a day
    that was final stays final, `rev` increases, distance and time are unchanged, only the per-mode lines can move.
19. CORRECTION (D6-2). The owner touches and holds a trip row (FB5), or taps the activity on the trip card, and picks one of `walk`,
    `run`, `bike`, `vehicle`, `train`, `bus`, `tram`, `other` (FB6), or "Use the app's guess" (back to
    `mode_user` null). The change is stored in the day summary at once (`rev` + 1) and `byMode` is recomputed by
    EFFECTIVE mode (a corrected trip leaves its guessed mode and joins the chosen one, with its histogram). The
    original guess and its confidence stay in the trip. On the rows the phone shows the picture of the activity, with a tick for a choice.
    A final day is never rebuilt, so a correction on it cannot be lost; when today or yesterday is rebuilt the
    correction is carried to the new trip with the same `start`, else to the previous trip it overlaps most (at least
    half of the shorter one), each previous trip used once. A trip split in two keeps the correction on its first part.
20. SPEED SAMPLES AT A CHANGE OF MODE (refines section 6.1). The interval that ends on the first point of the next mode
    (a walk followed by a drive) counts in `moving_s` and `distance_m` of the earlier trip but is not a speed sample of
    its histogram: it is mostly the change itself, and it would make a walk look fast.
21. STATS (D7). Computed on the phone from the day summaries only: per effective mode the sum of `s` and `m`, the sum of
    `trips`, the merged `hist` (section 6.1) for the typical (p50), fast and slow speeds, and `m / s` for the mean speed
    while moving. Fast and slow are Advanced settings (`stats_fast_percentile` default 95, `stats_slow_percentile`
    default 5); no maximum anywhere. Periods: week = the last 7 days, month = the last 30 days, all = every day of the
    recording period; each is cut to the days since the first summary and labelled with that real number ("last 12
    days", "today"). A period containing a day with `atLeast` shows "at least" before its times and distances and a
    count of such days. "Guessed" = trips with `mode_user` null. Steps: mean over the days that have a value and the
    best day; shown only if some day has steps, never "0". A viewer applies the same rules (V-D4).

Written while building D8 (the way back), branch `d8-return`, 2026-12-12:

22. THE WAY BACK (D8). Phone only, no contract change, nothing new is stored or uploaded. The path is the FILTERED trace of
    a trip (or, for the Parking button, of the walk since the parking when the parking was not marked by hand, else one
    straight line to the parking point), reversed and lightly simplified (Douglas-Peucker, `return_simplify_m`, default
    5 m, the shape is kept, never a few waypoints). The arrow screen aims at the next point; the point is reached when
    the position is within max(`return_advance_m` (default 15 m), the accuracy of the fix), and up to `return_lookahead`
    (default 4) points further are tried so a skipped point does not stall the guidance. "Left" = distance to the next
    point plus the rest of the path; "off the path" = distance to the closest nearby segment, said from
    `return_off_path_m` (default 30 m, never less than the accuracy). The heading is the rotation-vector sensor (else
    accelerometer plus magnetometer) corrected by the magnetic declination (platform GeomagneticField, offline); with
    no heading sensor the GPS course is used while the phone moves (speed above 0.5 m/s), else the screen says "Walk a
    few steps so I can find the direction." While the screen is open a fix lease asks for one fix every
    `return_fix_interval_ms` (default 5 s); every fix is judged by the F2 rule (PositionGate, not committed, so the
    shared state of the recorder is not touched); nothing is recorded by this screen; the lease, the sensors and the
    screen-on flag exist only while the screen is open and resumed. The lease ends at arrival.
    GT (2026-12-31): the same screen can point straight at one target (parking, place of the map, member of the group):
    the trace is then never read, the lease goes on after the arrival (still only while the screen is resumed).
23. GPX of the way back (D8-3): `ReturnGpx`, the D4 segments (a flagged gap or a silence over `day_hard_gap_s` starts a
    new segment) in reverse order, each reversed, lightly simplified, WITHOUT `<time>` (times would run backwards),
    `<ele>` only when present, track name "Back to <the start of the trip | the parking>". Shared through the share sheet.
24. HAND-OFF (D8-4), only when the owner opens the menu "Open in another navigation app" and picks an option in the
    dialog that first says "This app will compute its own route over roads and may not follow your steps. The
    coordinates are handed to the app you choose.": (a) default, a `geo:lat,lon?q=lat,lon` link to the destination (the
    start of the way back or the parking); (b) a clearly labelled web directions link (https, walking mode, destination =
    the same point, at most `return_max_waypoints` = 9 evenly spaced intermediate points of the reversed path). Both
    go through the Android chooser; the web link opens in a browser or a maps app the owner picks. HopMap holds no
    Google library, key or API: the link is plain text. Nothing is handed over automatically. The privacy table
    (section 10) lists it.

Written while fixing the first look at the screens (branch p1-fixes, 2026-12-12):

25. STILL DAYS (new, FX-C). A phone that sits still indoors gets the same network position again and again; the F2 rule
    rejects it (stale repeat, duplicate), so after the last accepted point NO filtered point exists for days. The phone now
    also reads the RAW fixes rejected for "stale_repeat" or "duplicate" while the state was "stopped" and lying within the
    place radius of the previous point: they extend the stay (they are never shown on the map, never exported to GPX, never
    uploaded). A day with no stay or trip of its own that lies inside a stay begun earlier gets ONE stay cut at local
    midnight, with the optional field `cont: true` ("the stay began in an earlier day"): the day then reads "Place 1 all
    day" and no trip. A reader MUST accept `cont`, show such a stay like any other (its times are the part inside that day) and
    MUST NOT add its duration to the whole stay of the earlier day (`totals.still_s` of a continued day counts only its own part).
    Days between the first day of the trace and today are all built, so an `empty` marker can exist for a day without a point.
26. NOISE (FX-B). A move whose measured distance is below the shortest trip (`tripMinDistM`, 100 m) is no longer a trip:
    without a gap it is dropped (the stays around it are joined when they are the same place), with exactly one gap it
    becomes a gap-only trip (item 1). `empty` markers are written at `rev` 2 or more; an older marker is rebuilt once.

Written while building the upload (FX-D, owner decision q7 = yes), branch `p1-fixes`, 2026-12-12. Supersedes the "not built" remarks of items 10 and 16:

27. UPLOAD BUILT. Two independent Settings switches, both OFF by default: `days_upload_enabled` ("Send day summaries to the
    desktop viewer") and `parking_upload_enabled` ("Send the parking position to the desktop viewer"; its text says it is a
    real position). Both need a paired desktop viewer (they are sealed with the viewer passphrase, the same seal as
    `viewer-delta/`: `FNDMKEY1`, PBKDF2, AES-GCM; since 0.1.0-beta54 also `FNDMKEY2`, see `SEAL-V2.md`). The files ride the F9 upload slots; they never cause a connection of their own
    except the removals below.
28. DAYS FILE exactly as section 9.2: `days/<yyyy-mm>.sealed` (local month), envelope `{v:1, kind:"hopmap-days", month, seq,
    exportedAt, days:[...]}`, plain PUT overwrite, `days/` created with MKCOL on the first 409. Each day is the summary of
    section 3 as stored, WITHOUT the per-trip `hist`, the phone-only `guess_fp` and the phone-only `empty` (the per-mode
    `byMode.hist` stays); no coordinate, no place name. Days listed in a file are the non-empty ones (a still day is a day with
    one stay, item 25, and is listed). `seq` starts at 1 per month file and grows by one at each write; a reader keeps the
    highest. A month file is written only when the CONTENT of one of its days changed (the phone compares a signature that
    ignores `rev` and `builtAt`, so a rebuild without a real change costs nothing) and at most once per
    `days_upload_min_interval_ms` (Advanced setting, default 60 min; all changed months go in the same write). The phone
    rebuilds today and yesterday itself at that rhythm when the switch is on, so the viewer does not depend on the owner opening
    the Days screen. A month whose days have all left the recording period is deleted at the next slot.
29. PARKING FILE as section 9.3: `parking.sealed`, the record of section 5 plus `seq` and `exportedAt`, overwritten when the
    record changes (a new parking or a manual mark), no rate limit, deleted when the record is forgotten.
30. REMOVAL (best effort, retried at the next slot while the phone still believes the file exists): switching a switch off
    deletes its remote files (`days/` folder with its month files, or `parking.sealed`); "Forget" deletes `parking.sealed`
    at once when there is a connection; "Delete all my trace", unpair and the purge of the last day of a month delete them too.
    The Settings text says "best effort". A reader that finds the file gone shows nothing (V-D3, V-D6).
31. COUNTERS. Requests are counted by kind in the usage statistics (`PUT:days`, `PUT:parking`, `DELETE:days`...), and in the
    daily upload line as `days` and `parking` (bytes out, number of requests).

Written while building D6-5 (merge after a correction), branch `p1c-batch`, 2026-12-12:

32. MERGED TRIPS (D6-5). Two CONSECUTIVE trips of the same day summary are shown, counted and uploaded as ONE trip when
    (a) their EFFECTIVE modes are equal (`mode_user`, else `mode_guess`, after any correction), (b) no stay lies between them,
    no flagged gap lies at the junction (a gap-only trip is never merged) and the silence between the end of the first and the
    start of the second is at most `day_stay_min_s` (the same setting as the pause rule, default 300 s), and (c) they are in the
    same day summary (a trip is never merged across midnight: a trip belongs to the day it starts in). A whole run is merged
    (walk, vehicle corrected to walk, walk = ONE trip), and merging is recomputed from the stored trips every time, so setting
    the correction back splits them again. NOTHING stored is changed: the phone keeps the recorded trips, each with its own
    guess and its own `mode_user` (so the correction is carried through the rebuilds of today and yesterday exactly as before,
    item 19). The merged trip is a view: `id` and `start` of the first part, `end` of the last, `distance_m` and `moving_s`
    summed, `hist` merged (so `p5_kmh`, `p50_kmh`, `p95_kmh` and `mean_kmh` come from the merged data), `steps` summed,
    `gaps` the union, `confidence` the lowest one, `mode_user` set when any part was corrected (else null and the guess),
    and the optional `parts` (number of recorded trips, above 1 only). `byMode` counts the merged trip ONCE. A tap on the
    activity label of a merged trip changes every part (each keyed by its own start). The trip card says "N trips of the same
    activity shown as one". One timeline row, one GPX track (the filtered points between the merged start and end), one
    "Go back this way" path. The upload (section 9) carries the merged trips. VIEWER: display the trips as received, show
    `parts` if you want a hint, never merge and never split.

Written while building U3 (shared activity palette), branch `p1c-batch`, 2026-12-12:

33. U3-3 ACTIVITY PALETTE (MUST for the phone and the viewer; source of truth on the phone: `days/ActivityStyle.kt`). Six
    families on the Okabe-Ito colour-blind-safe palette. The colours are Okabe-Ito hues ADJUSTED in lightness so that every
    one has at least 3:1 contrast against the backgrounds of its theme (the phone: screen, card and variant surface of the
    "Pond" theme; the viewer must check its own backgrounds with the same rule) and so that the six stay apart under protanopia,
    deuteranopia and tritanopia (Machado 2009 simulation, CIE76 colour difference at least 10 between any two; the phone's
    tests check this). The Okabe-Ito base values are given for reference only.

    | Slot | Family id | Title | Okabe-Ito base | Light theme | Dark theme | Activities (effective mode) |
    |---|---|---|---|---|---|---|
    | 0 | `walk` | Walk | bluish green #009E73 | #008662 | #08A177 | `walk` |
    | 1 | `run` | Run | vermillion #D55E00 | #833A00 | #DD7C2F | `run` |
    | 2 | `bike` | Bike | blue #0072B2 | #004C76 | #7FB8D8 | `bike` |
    | 3 | `car` | Vehicle | orange #E69F00 | #A97500 | #ECB73F | `vehicle`, and the old words `car`, `other_vehicle` (FB6) |
    | 4 | `public` | Public transport | reddish purple #CC79A7 | #915677 | #CF80AB | `train`, `bus`, `tram` |
    | 5 | `other` | Other | grey | #4E4E4E | #BFBFBF | `other`, `unknown`, anything not listed |

    Rules. The slot is FIXED: a legend, a picker or a calendar cell always lists the families in slot order, so an activity
    can be read by position and not only by colour. The text label always stays next to a colour (statistics keep the exact
    names vehicle, train, bus...; the family colour only groups them). The picker lists the eight activities in this order: walk,
    run, bike, vehicle, train, bus, tram, other. Dark theme = the viewer's dark mode (`prefers-color-scheme` or its
    own switch). A value above this table is never invented by a reader: an unknown mode is `other`. On the phone it is used by
    the trip card, the timeline rows, the Stats bars and the picker; the calendar (U2) will reuse it.

## D-SPLIT (2026-12-15): trips are split at long data holes

A move that contains a data hole longer than `day_split_gap_s` (default 20 minutes, setting, 0 = never) is two trips, never one: the phone builds no trip across the hole, so each part has its own start, end, distance, moving time and mode. The hole itself stays in the day summary as a gap-only trip (no distance, one gap with its reason, as before for a hole between two places), so the day's gap flags and "at least" figures do not change; the phone's timeline does not draw it (OD-3). Contract for a reader: no field changes, the summary simply has more and shorter trips. A hole shorter than the threshold stays inside one trip as a flagged gap. Example: the 15 December drive over an 85 minute hole used to be one 98 minute vehicle trip and is now: trip, gap-only trip, trip.
