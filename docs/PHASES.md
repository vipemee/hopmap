# PHASES - phase and activity contract (phone writes, viewer reads)

Status: CONTRACT v1, FINAL, 2026-12-20. Owner answers 2026-12-20: ph-q1 A (`phase_id` = start epoch ms), ph-q2 A (refined labels only with a new base: daily, or the owner's tap), ph-q3 A (day summaries off: the viewer groups by `phase_id`, no numbers). Implemented on the phone in 0.1.0-beta36-dev15 and later (section 12). Owner decisions of 2026-12-12: the app computes phases and activities itself, with refinement; the desktop viewer must NOT compute them, it only reads what the app supplies (1A: labels on each point; 2B: documents first; 3B: re-upload of already uploaded days only on the owner's tap).

Readers: the phone app, the desktop viewer (hopmap-viewer WORKPLAN V-C1 to V-C10, CR-X2, CR-X3, CR-X4, CR-X6). Mirror this document in the hopmap-viewer WORKPLAN (manager). Conventions as in DAYS.md and UPLOAD-LAYOUT.md: JSON inside the existing sealed payloads, optional fields, unknown fields ignored, a reader never fails on an unknown value.

## 0. Where things live (what the viewer copy really holds)

The viewer copy is sealed with the viewer passphrase (UPLOAD-LAYOUT.md section 5): a BASE (`keystore.sealed.viewer`) and DELTA files (`viewer-delta/<baseId>-<seq>.sealed`). Each holds `filtered`, an array of GeoJSON FEATURES, not flat points:

```
{ "type":"Feature", "geometry":{"type":"Point","coordinates":[lon,lat]},
  "properties":{ "timestamp":"2026-12-20T10:40:11.823Z", "accuracy_m":15.1, "movement":"stopped", ... } }
```

`properties.timestamp` is ISO-8601 UTC TEXT with milliseconds. Trace EVENT features (`geometry` null) are in the same array. All new per-point fields below are keys of `properties`. Phase records (section 3) are in the day files `days/<yyyy-mm>.sealed` (DAYS.md section 9), which exist only when the owner switched day summaries on (default OFF).

## 1. Point fields (inside `properties`)

| field | type | values | meaning |
|---|---|---|---|
| `activity` | string | `walk`, `run`, `bike`, `vehicle`, `rest`, `parking`, `unknown` | what the phone says the owner was doing at this point |
| `phase_id` | integer | `0` = no phase, otherwise the phase key (section 2) | the phase this point belongs to |
| `activity_conf` | integer | 0 to 100 | optional confidence of the label |
| `refined` | boolean | true / false | the refinement pass confirmed or changed this label |

These four form ONE label group. A feature without any of them reads as `activity` `unknown`, `phase_id` 0, no confidence, `refined` false.

### 1.1 Carry-forward (per FILE, resolved by the reader BEFORE any merge)

1. Carry-forward works inside ONE file (the base, or one delta file), over its non-event features in array order (time order). Event features (null geometry) are skipped: they neither carry nor break the chain.
2. A feature that has NONE of the four keys takes the whole group from the previous non-event feature of the same file. The first non-event feature of a file that has none of them reads as the default group (`unknown`, `phase_id` 0).
3. A feature that differs from the previous one in ANY of the four values states ALL FOUR explicitly (a default value is then written too, for example `"activity":"unknown","phase_id":0,"refined":false`), so omission never has to mean "back to default". `activity_conf` is written only when it is known; when unknown after a known one, the group is stated again without it.
4. A delta never depends on the base or on another delta: its first feature always states its group when that is not the default.
5. The viewer resolves rules 1 to 4 for each file ON ITS OWN, producing a fully labelled feature list per file, and only then merges files by timestamp (V-C4, `combineSets` / `trace-merge`). It never carries a label from one file into another and never derives a label from a neighbour.

Example (delta excerpt, abridged; `...` = the usual properties and geometry):
```
{"type":"Feature","geometry":{...},"properties":{"timestamp":"2026-12-20T10:00:00.000Z",...,"activity":"walk","phase_id":1797760800000,"activity_conf":80,"refined":false}}
{"type":"Feature","geometry":{...},"properties":{"timestamp":"2026-12-20T10:00:30.000Z",...}}              <- carries walk, phase 1797760800000, conf 80
{"type":"Feature","geometry":null,"properties":{"timestamp":"2026-12-20T10:05:00.000Z","event":"..."}}    <- event, skipped
{"type":"Feature","geometry":{...},"properties":{"timestamp":"2026-12-20T10:10:00.000Z",...,"activity":"vehicle","phase_id":1797761400000,"activity_conf":90,"refined":true}}
```
Size: a label group is written once per phase change, a few dozen bytes per phase, about nothing per point. To be measured on the real exports before the format is frozen (PH-5).

## 2. Phase identity (CR-X3)

`phase_id` IS the phase's start: the UTC epoch milliseconds of the first point of the phase (the same number as the phase record's `start_ts`, section 3). So:
- it is unique across days, across midnight, across devices of one account, and across re-runs of the refinement as long as the phase still starts at the same point;
- the viewer needs no time zone and no day to key a phase: key = `phase_id`;
- the first point's ISO `properties.timestamp` converted to epoch ms equals `phase_id` exactly (both carry milliseconds);
- a phase whose start moved, or that was split or merged by refinement, takes the new start as its new id; the old id then simply no longer occurs in the new data;
- `0` means "no phase" (a point outside any phase, for example before the first analysis).

A phase may contain a data hole (a train with a GPS gap): the point after the hole carries the existing property `gap_reason` (DAYS.md section 2; optional `gap_movement`), and the viewer draws NO line into a point that has `gap_reason`. That is the only drawing rule the viewer keeps for holes; it reads a field, it measures nothing (V-C7).

## 3. Phase record (no coordinates)

Carried in the day file (`days/<yyyy-mm>.sealed`, DAYS.md section 9) as a `phases` list inside each day, sorted by `start_ts`. A phase belongs to the local day in which it STARTS (like trips and stays) and is kept whole even if it crosses midnight.

| field | type | meaning |
|---|---|---|
| `phase_id` | integer | equal to `start_ts` (section 2) |
| `start_ts`, `end_ts` | integer, UTC ms | timestamps of the first and last point of the phase |
| `activity` | string | same enum as section 1 |
| `activity_conf` | integer 0-100 | optional |
| `refined` | boolean | optional, default false |
| `refined_by` | string | `auto` (default) or `user` |
| `user_activity` | string | optional; what the owner set; wins over everything and is never overwritten by the algorithm; same enum as `activity` |
| `distance_m` | integer | optional |
| `moving_ms` | integer | optional |
| `point_count` | integer | optional; the number of points of the phase in the filtered trace |
| `parking_ref` | string | optional; id of the parking record (`parking.sealed`) when the phase ends in a parking |

Example:
```
{"phase_id":1797761400000,"start_ts":1797761400000,"end_ts":1797002400000,"activity":"vehicle","activity_conf":90,"refined":true,"distance_m":18400,"moving_ms":1500000,"point_count":61,"parking_ref":"p-20261212-0842"}
```
The activity a viewer shows for a phase is `user_activity` if present, else `activity`. The existing trip/stay records (DAYS.md section 4) stay as they are; a stay is a phase with `activity` `rest` or `parking`, a trip is a phase with `walk`, `run`, `bike` or `vehicle` (PH-4: the day view reads the same phase records).

### 3.1 When day summaries are OFF (the default)

There is no phase record then, and the viewer must not compute one. It builds its phase list ONLY by reading, in the merged, fully labelled trace: the maximal runs of consecutive non-event features with the same non-zero `phase_id`. For each run it shows what the points themselves say: `activity` (and `activity_conf`, `refined` when present), the first and last timestamp, the number of its points. It shows NO distance, speed or duration-while-moving (those come only from a phase record). Points with `phase_id` 0 are "no phase" and are drawn plainly. Grouping by an id the phone supplies is reading, not analysis. With day summaries ON the record of the same `phase_id` adds its numbers.

## 4. File-level fields (base, delta and month file)

| field | type | meaning |
|---|---|---|
| `phases_version` | integer | version of THIS contract; 1 for the first release |
| `refine_version` | integer | version of the refinement algorithm that last wrote the labels in this file; starts at 1, only increases |
| `phases_complete_until_ts` | integer, UTC ms | every point before it has been through refinement for `refine_version`; later points carry live labels only (`refined` false) and may still change at the next base |
| `tz_offset_min` | integer | optional; the phone's UTC offset in minutes when the file was written, only so a viewer can show local clock times; no key and no logic depends on it |

In the base and in each delta these are keys of the envelope next to `exportedAt` and `filtered`; in the month file next to `month` and `seq`.

## 5. How refined labels reach the viewer copy (CR-X4)

The viewer keeps the first copy of a timestamp (base wins over a delta), so a delta can never relabel a point already sent. Contract (written for ph-q2 A):
1. A delta carries the labels as they are when its points are uploaded (live labels, `refined` mostly false). A delta NEVER re-sends a point that an earlier file already holds, so it never relabels one.
2. Refined labels reach the viewer only with a NEW BASE (a new `baseId`): the regular base re-seal (setting `viewer_base_interval_ms`, default 24 h), or the owner's "Re-analyse and share". A new base replaces the whole copy (the viewer already drops the deltas of other bases and the cached points of the old base).
3. A new base never changes the labels of days that were uploaded under a LOWER `refine_version` unless the owner tapped "Re-analyse and share" (3B): the phone keeps, per day, the `refine_version` that day was last uploaded with, and the base writes those days with their uploaded labels until the tap.
4. Reader tolerance (so option B, section 10, needs no new reader code): if a timestamp occurs in several files, its label group comes from the file with the higher `refine_version`, then (same version) from the later file (higher `seq` of the same base); every other property comes from the first copy as today.
5. Within one file `refine_version` is one number: a file never mixes versions.

## 6. Vocabulary and time conventions (CR-X6)

One lookup. The viewer reads `activity`; the other words stay as they are (nothing is renamed, nothing migrates) and are NEVER turned into an `activity` by the viewer.

| where | field | values | relation to `activity` |
|---|---|---|---|
| point, live | `properties.movement` | `stopped`, `walking`, `vehicle` | the movement state machine at acquisition (raw evidence). NOT the label: `stopped` is not `rest` (a short stop in a drive stays `vehicle`), `walking` does not say run or bike. The viewer does not use it for colours or phases. |
| point, after a hole | `properties.gap_movement` | `vehicle`, `walking` | hint about the hole only (DAYS.md section 2); not an activity. |
| point, after a hole | `properties.gap_reason` | F5 codes | why there is a hole; drives "no line into this point". |
| status | `status.state` | `still`, `walking`, `vehicle`, `unknown` | the live status of the phone (STATUS-REPORT.md); stays as it is. Reading guide only: `still` ~ `rest`, `walking` ~ `walk`, `vehicle` ~ `vehicle`; `run`, `bike`, `parking` do not exist there. |
| point / phase | `activity` | `walk`, `run`, `bike`, `vehicle`, `rest`, `parking`, `unknown` | THE label. An unknown or new value is shown as `unknown`. |
| day trip | `mode_guess` | `walk`, `run`, `bike`, `vehicle` (`unknown` for a gap-only trip) | the same word as the phase activity of that trip. |
| day trip | `mode_user` | `walk`, `run`, `bike`, `vehicle`, `car`, `train`, `bus`, `tram`, `other_vehicle`, `other`, null | the owner's correction. For a PHASE the owner's correction is `user_activity` (enum of `activity`): `car`, `train`, `bus`, `tram`, `other_vehicle` map to `vehicle`, `other` to `unknown`. `car` and `other_vehicle` are old words, no longer written (docs/DAYS.md section 2, FB6). |

Timestamps:

| where | form |
|---|---|
| `properties.timestamp`, `replaced_timestamp`, `last_fix_ts`, envelope `exportedAt` | ISO-8601 UTC text with milliseconds |
| `phase_id`, `start_ts`, `end_ts`, `phases_complete_until_ts`, day-file times, status times, parking times | UTC epoch milliseconds (integer) |
| `baseId` | decimal string of epoch ms (as today) |
| `date`, `month` | local calendar day / month text (DAYS.md); `tz_offset_min` gives the offset |

Conversion rule: `Date.parse(properties.timestamp)` equals the phase key of the first point of its phase, to the millisecond.

## 7. Versioning and old data (what a viewer shows)

1. A file without `phases_version` (or 0) is OLD. Nothing in it is a label: the viewer draws the plain points, hides the "motion colours" toggle, shows no phases and no motion line in the popup, and writes one line: "This trace has no phases from the app (recorded by an older version)". It must NOT compute phases or activities itself, not even as a fallback, also for imported old backups and GeoJSON.
2. A file with `phases_version` >= 1 whose point has no label group reads as `unknown` / no phase (for example a point recorded before the first analysis): drawn in the neutral colour, no phase.
3. A reader ignores unknown fields and shows unknown `activity` values as `unknown`. A change that breaks old readers raises `phases_version`; adding an optional field does not. A viewer receiving a higher `phases_version` than it knows reads the fields it knows.
4. An old phone never writes the fields: same as rule 1. An old viewer ignores them: it keeps showing plain points.
5. Mixed copies (an old base with newer deltas): each file is read by its own rules (section 1.1 per file); the viewer shows the labels it has and says nothing more.

## 8. Re-analysis and re-upload (3B)

When `refine_version` increases (new app version), the phone re-labels its LOCAL trace only. Days already uploaded are NOT re-uploaded automatically (section 5 rule 3). The owner taps "Re-analyse and share": the screen says how many days and roughly how many KB will be uploaded; one new base is written (a new `baseId`) with the new labels. An unchanged day never produces an upload.

## 9. What the viewer must STOP computing (the list for V-C2 to V-C8)

Everything below is removed or reduced to reading the fields above; the old names must not come back (guard test, V-C8).
1. The motion verdict: `motionVerdict`, `motionThresholds`, `vehicleSpeedMps`, the "motion check" popup line, the verdict counts in the phase cards, the use of the backup-settings thresholds. Read nothing instead.
2. Phase building: `analyzePhases` grouping, carry-over, "unknown" inheritance. Replace with: the phone's phase records (day summaries on) or the runs of `phase_id` (section 3.1).
3. Per-point speed and dt, per-phase medians, phase mean speed, phase distance, events-per-phase matching. Distance, `moving_ms` and `point_count` are shown only when a phase record supplies them.
4. `motionsOf` deriving a motion for a hop from previous points: replace by a lookup of the point's resolved `activity` (after per-file carry-forward, section 1.1). Colours and legend follow the `activity` list; the toggle is hidden when the trace has no labels.
5. `src/phase-accuracy.mjs` and its test (per-category medians of `accuracy_m` over locally built phases). A per-phase accuracy is shown only if a later contract version adds the field.
6. Stays and gaps: `findStillPeriods`, the speed rule of `findGaps`, `pointClass`, the derived average speed in `gapLabel`. A stay is a phase with `activity` `rest` or `parking`; a hole is a point with `gap_reason` (no line into it). The GPX export cuts segments with the same rule (`segmentsOf` no longer uses the speed rule).
7. `computeRejectedCauses` / `rejectionCause` (rebuilding the phone's filter decision): kept, if at all, for old backups only; not for the viewer copy, which never carries rejected points.
8. Anything that calls a point "walking", "driving", "stopped" or "still" by itself: the viewer shows the phone's word.

What the viewer MAY still do: draw, order, merge by timestamp (first copy wins, section 5 rule 4 for labels), count the points of a supplied phase, convert units, and show the phone's `activity_conf` and `refined` as text.

## 10. Decisions (answered by the owner, 2026-12-20: ph-q1 A, ph-q2 A, ph-q3 A)

- ph-q1 (phase key). A, CHOSEN: `phase_id` = the phase's start in epoch ms (this text). B: keep a small per-day counter and add the day to the key: `tz_offset_min` becomes mandatory in every file and the viewer keys (local day, `phase_id`); more code on both sides, ids short.
- ph-q2 (refined labels). A, CHOSEN: only with a new base (daily, or the owner's tap), this text. B: also small "relabel" delta files that re-send changed points (higher `refine_version` wins, section 5 rule 4): refined colours appear within minutes, but the phone re-uploads points already sent, against 3B, and costs more key derivations.
- ph-q3 (day summaries OFF). A, CHOSEN: the viewer reads the runs of `phase_id` from the points, with no numbers (section 3.1). B: the phone also writes a small `phases` list (the section 3 record, no coordinates) in the base envelope even when day summaries are off: distance and counts are available by default, about 100 bytes per phase more in each base, and phase records would then leave the phone without the day-summary switch (privacy text of section 11 changes).

## 11. Privacy

Labels add no coordinates and no addresses. A label per point tells a reader of the viewer copy what the owner was doing when (walking, driving, at rest): the same class of data as `movement` already is, and it is inside the sealed copy only the owner's viewer can open. Phase records hold times, distances and the activity only; they live as long as the trace they come from and are removed by "Delete all my trace" and by the recording-period purge, like the day summaries (DAYS.md section 10). In MINIMUM data mode (M3) no phase data leaves the phone. The refinement and every label are computed on the phone, with no server and no Google service.

## 12. Phone implementation notes and a sample (dev15, 2026-12-20)

What the phone writes, and where:
- Files: the BASE `keystore.sealed.viewer`, every DELTA `viewer-delta/<baseId>-<seq>.sealed`, and the month file `days/<yyyy-mm>.sealed` (only when day summaries are on). Nothing else changes; the group payload and `status.sealed` carry no labels.
- Labels are computed from the FILTERED trace only, on the phone, from the existing segmentation (stays, trips, activity guess, parking). A stay is `rest`, or `parking` when a parking record says the drive before it ended there; a trip is its effective activity (the owner's correction is `user_activity` on the phase record and wins on the points). A gap-only trip has no point and no phase. A phase is final (`refined` true) when it is not the last phase of the window; the last phase is live (`refined` false) and `phases_complete_until_ts` is its start (omitted when the window has one phase).
- A delta labels its new points over the whole window it was cut from, and a phase that goes on from the previous upload keeps its id (the phone keeps the last phase of each upload).
- 3B marker: the phone keeps, per UTC day, the `refine_version` the day was last uploaded with and the label runs it sent. A base writes those stored runs for a day uploaded under a lower `refine_version`, until the owner taps Settings > "Re-analyse and share" (one new base with every day re-labelled). `refine_version` is 3 since beta50 (a car right after a drive no longer guessed as a bike; 2 since beta38: vehicle rides no longer guessed as runs, late checks no longer split a walk, removed places): days sent under a lower version keep their labels until that tap.
- A place the owner removed on the phone (between two trips of the same activity): the three phases are one phase, with the id of the first, and the month file holds one trip and no stay for it. No field was added; a viewer needs no change.
- Settings: `phases_upload_enabled` (default on). When off, no label and no file field is written; a viewer then reads the file as old (section 7).
- Month file phase records come from the same stays and trips as the day view, so a phase record's `phase_id` equals the id on the points, except when the day view merged two trips (TripMerge): then the record carries the merged trip's start and the points carry the ids of the parts. `point_count` is therefore not written in the month file; the viewer counts the points itself (allowed: it counts what the phone supplied).
- `parking_ref` is not written yet (the parking record has no separate id); `activity` `parking` is written.
- "Delete all my trace" removes the stored label runs and the cursor with the trace; the empty base written afterwards carries no labels.

Sample (no real data; geometry replaced by 0,0; abridged). BASE `keystore.sealed.viewer` after sealing:
```json
{
  "v": 2, "kind": "hopmap-trace", "exportedAt": "2026-12-20T11:50:00Z",
  "deviceName": "Samsung SM-G973F", "baseId": "1797764000000",
  "phases_version": 1, "refine_version": 1, "phases_complete_until_ts": 1797762600000, "tz_offset_min": 60,
  "filtered": [
    {"type":"Feature","geometry":{"type":"Point","coordinates":[0.0,0.0]},"properties":{"timestamp":"2026-12-20T10:00:00.000Z","accuracy_m":12.0,"movement":"stopped","activity":"rest","phase_id":1797760800000,"refined":true}},
    {"type":"Feature","geometry":{"type":"Point","coordinates":[0.0,0.0]},"properties":{"timestamp":"2026-12-20T10:05:00.000Z","accuracy_m":11.0,"movement":"stopped"}},
    {"type":"Feature","geometry":{"type":"Point","coordinates":[0.0,0.0]},"properties":{"timestamp":"2026-12-20T10:10:00.000Z","accuracy_m":9.0,"movement":"walking","activity":"walk","phase_id":1797761400000,"activity_conf":80,"refined":true}},
    {"type":"Feature","geometry":null,"properties":{"timestamp":"2026-12-20T10:12:00.000Z","event":"movement_state"}},
    {"type":"Feature","geometry":{"type":"Point","coordinates":[0.0,0.0]},"properties":{"timestamp":"2026-12-20T10:13:00.000Z","accuracy_m":9.0,"movement":"walking"}},
    {"type":"Feature","geometry":{"type":"Point","coordinates":[0.0,0.0]},"properties":{"timestamp":"2026-12-20T10:30:00.000Z","accuracy_m":8.0,"movement":"vehicle","activity":"vehicle","phase_id":1797762600000,"activity_conf":90,"refined":false}}
  ]
}
```
Reading it per file (section 1.1): points 1 to 2 are `rest` / phase 1797760800000, points 3 to 5 are `walk` / phase 1797761400000 (the event is skipped), point 6 is the live `vehicle` phase. A DELTA has the same envelope with `"v": 3, "kind": "hopmap-trace-delta"`, `baseId`, `seq`, and the same optional fields; its first feature states its group. A month file phase record: `{"phase_id":1797761400000,"start_ts":1797761400000,"end_ts":1797761580000,"activity":"walk","activity_conf":80,"refined":true,"distance_m":1200,"moving_ms":1000000}` inside `days[].phases`, with `phases_version` and `refine_version` next to `month` and `seq`.
