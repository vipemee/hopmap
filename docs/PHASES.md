# PHASES - phase and activity contract (phone writes, viewer reads)

Status: CONTRACT PROPOSAL, 2026-12-12, no implementation yet (implementation after WORKPLAN F1-F10, deploy hold). Owner decisions: the app computes phases and activities itself with refinement; the desktop viewer must NOT compute them, it only reads what the app supplies (1A: labels on each point; 2B: documents first; 3B: re-upload of already uploaded days only on the owner's tap).

Mirror this document in the hopmap-viewer WORKPLAN (manager). Conventions as in DAYS.md and UPLOAD-LAYOUT.md: JSON inside the existing sealed payloads, optional fields, unknown fields ignored.

## 1. Point fields (filtered trace and delta files)

| field | type | values | default (omitted when equal) |
|---|---|---|---|
| `activity` | string | `walk`, `run`, `bike`, `vehicle`, `rest`, `parking`, `unknown` | `unknown` |
| `phase_id` | integer | >= 1, counter per local day, see section 3 | absent (no phase) |
| `activity_conf` | integer | 0 to 100 | absent (no confidence given) |
| `refined` | boolean | the refinement pass confirmed or changed this point's label | `false` |

Size rules (keep files small):
1. A field equal to its default is OMITTED.
2. Carry-forward: a point whose `activity` and `phase_id` equal those of the previous point in the same file may omit both; a reader takes them from the previous point. The first point of a file always states them when not default.
3. `activity_conf` is written only on the first point of a phase and when it changes by 10 or more.
4. Expected growth: a few bytes per point on average (a label per phase, not per point). To be measured on the real exports before the format is frozen.

Example (delta file excerpt, other point fields as today, abridged):
```
{"ts":1797000000000,"lat":..,"lon":..,"activity":"walk","phase_id":1,"activity_conf":80}
{"ts":1797000030000,"lat":..,"lon":..}                      // carries walk, phase 1
{"ts":1797000600000,"lat":..,"lon":..,"activity":"vehicle","phase_id":2,"activity_conf":90,"refined":true}
```

## 2. Phase record (no coordinates)

Carried in the day file (days/yyyy-mm.sealed, see DAYS.md) as a `phases` list per day.

| field | type | meaning |
|---|---|---|
| `phase_id` | integer | same id as on the points; unique within the local day, reused never inside that day |
| `start_ts`, `end_ts` | integer, UTC ms | timestamps of the first and last point; the viewer maps phase to points with them, no geometry needed |
| `activity` | string | same enum as section 1 |
| `activity_conf` | integer 0-100 | optional |
| `refined` | boolean | optional, default false |
| `refined_by` | string | `auto` (default) or `user` |
| `user_activity` | string | optional; what the owner set; wins over everything and is never overwritten by the algorithm |
| `distance_m` | integer | optional |
| `moving_ms` | integer | optional |
| `parking_ref` | string | optional; id of the parking record (parking.sealed) when the phase ends in a parking |

Example:
```
{"phase_id":2,"start_ts":1797000600000,"end_ts":1797002400000,"activity":"vehicle","activity_conf":90,"refined":true,"distance_m":18400,"moving_ms":1500000,"parking_ref":"p-20261212-0842"}
```
The viewer's displayed activity of a phase is `user_activity` if present, else `activity`.

## 3. Phase ids and rewriting

`phase_id` is a counter per local day (timezone of the DAYS.md day summary), starting at 1, never reused in that day. Refinement may re-write a phase (change its range or activity) or merge/split phases; a split or merge takes new ids and the old ids disappear. The viewer replaces by (day, `phase_id`) and, between two copies of the same file, prefers the higher `refine_version`.

## 4. File-level fields

| field | type | meaning |
|---|---|---|
| `phases_version` | integer | version of THIS contract; 1 for the first release |
| `refine_version` | integer | version of the refinement algorithm that last wrote the labels; starts at 1, only increases |
| `phases_complete_until_ts` | integer, UTC ms | everything before it has been through refinement; later points carry live labels only (`refined` false) |

## 5. Versioning and old data

1. A file, point or phase without these fields reads as `phases_version` 0, `activity` `unknown`, `refined` false. The viewer then shows the plain points as today and says "not analysed by the phone". It must NOT compute phases or activities itself.
2. A reader ignores unknown fields and unknown `activity` values (shown as `unknown`). A change that breaks old readers raises `phases_version`; adding an optional field does not.
3. A viewer receiving `phases_version` higher than it knows reads the fields it knows and ignores the rest.
4. An old phone simply never writes the fields: same as rule 1.

## 6. Re-analysis and re-upload

When `refine_version` increases (new app version), the phone re-labels its LOCAL trace only. Days already uploaded are NOT re-uploaded automatically. The owner taps "Re-analyse and share": the screen says how many days and roughly how many KB will be uploaded; only the files that changed are written, within the normal upload path. New days carry the labels from the start. An unchanged day never produces an upload.

## 7. Privacy

Labels add no coordinates and no addresses. Phase records hold times, distances and the activity only. They live as long as the trace they come from and are removed by "Delete all my trace" and by the recording-period purge, like the day summaries (DAYS.md section 10). In MINIMUM data mode (M3) no phase data leaves the phone.
