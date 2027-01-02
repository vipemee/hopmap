# Upload layout and upload schedule (shared contract, phone and viewer)

Status: SPEC v1, written by the phone agent (F9), 2026-12-11. Readers: the phone app and the
desktop viewer (hopmap-viewer). Anything marked MUST is part of the contract. Nothing here
changes how data is encrypted (MLS blobs in `hist/`, `pos.bin`; passphrase seal for the viewer
copy, see `PAIRING-V2.md`).

All paths are relative to the device folder `HopMap/solo/<memberId>/` on the Murena WebDAV
account (one folder per phone, so two phones never write the same file).

## 1. What leaves the phone (F9-3, in force from the first release containing it)

1. Only the FILTERED trace leaves the phone: points that passed the acceptance rule
   (`PositionAcceptance`, F2). Rejected, coarse (accuracy above the limit), provisional and
   non-GPS-while-moving fixes never leave the phone.
2. No uploaded file contains a `raw` key. The v2 sealed envelope becomes
   `{ "v": 2, "kind": "hopmap-trace", "exportedAt": "<ISO>", "filtered": [ ...GeoJSON... ] }`.
   Viewer MUST accept an envelope without `raw` (treat as `raw = []`). Today
   `src/decrypt.js` `traceSets()` throws "Unknown sealed content (no trace)" when `raw` is
   missing: this must be fixed in the viewer BEFORE the owner installs a phone build with F9-3.
   The viewer's "raw" view then shows "raw measurements stay on the phone" instead of data.
3. The raw trace stays in the phone database and in the opt-in diagnostic export only.

In the data mode "minimum" (M3, `STATUS-REPORT.md` section 12) only `pos.bin` and `status.sealed` are written.

## 2. Upload schedule (F9-1)

- One upload scheduler on the phone, independent of the recording cycles. Slots are aligned on
  wall-clock multiples of the interval (default 5 minutes, setting 1 to 30 minutes).
- Each slot: (a) a cheap conditional CHECK (hook for the watch request, F6; today a no-op,
  no request); (b) an UPLOAD only if something is new: queued filtered points, or a position
  newer than the last published one, or a viewer-copy step due. Otherwise no request at all.
- Night mode (F9-6, setting, default OFF until the owner decides): after 60 minutes without
  movement the slot length becomes 15 minutes.
- Consequence for readers: the age of `pos.bin` can be up to one slot (plus Android Doze delay)
  even when the phone is alive and still. Absence of a new file does NOT mean the phone is
  dead (see F10 for the status the phone will announce).

## 3. History layout 2: small per-batch files (F9-2)

Today (layout 1): `hist/YYYY-MM-DD.bin`, one JSON file per UTC day, `{"v":1,"points":[<base64
MLS blob>, ...]}`, rewritten whole at each update (GET, add, PUT). Cost grows with the day
(over 1 MB for 900 points) and a GET error used to overwrite the day (A0-9).

Layout 2:

```
hist/<YYYY-MM-DD>/<HHMM>-<n>.bin
```

- `<YYYY-MM-DD>` is the UTC day of the UPLOAD time (not of the points: a batch may carry points
  of the previous day after an offline period; readers MUST use the point timestamps, never
  the path, to date points).
- `<HHMM>` is the UTC hour and minute of the upload, `<n>` a decimal counter starting at 0,
  per minute. Example: `hist/2026-12-11/0735-0.bin`.
- Content: exactly the layout 1 JSON, `{"v":1,"points":[<base64 MLS blob>, ...]}`, so one
  parser serves both. A batch holds the points queued since the previous successful upload
  (typically 0 to 100 points, a few KB to 140 KB; capped by the setting `fixed_upload_batch_max`).
- Atomic create: `PUT` with `If-None-Match: *`. On 412 (name taken: second device clock skew,
  retry after a crash) increment `<n>` and retry. A file is NEVER read back, modified or
  overwritten: no GET-modify-PUT, no `If-Match` loop. The day folder is created with MKCOL
  (405 = exists is fine); a PUT answering 409 means the folder is missing: MKCOL, retry once.
- MV5 (phone behaviour, the contract is unchanged): the points queued while offline leave as ONE batch (up to the batch cap), not one file per point, and the phone remembers the next free `<n>` of the current minute so a taken name is not asked for again. A 412 is a normal answer (name taken), not an error.
- A batch is removed from the phone queue only after a 2xx answer. If the answer is lost after
  the server stored the file, the next slot uploads the same points again under a new name;
  readers MUST therefore deduplicate by point timestamp (they already do: the trace is keyed
  by `properties.timestamp`).
- Retention (cooperative purge, as today): a day folder older than the retention setting is
  deleted with one `DELETE` on the folder; legacy day files are deleted individually.
- No compaction in v1 (it would rewrite). At most about 288 files per day, 8,640 per 30 days;
  listing is one PROPFIND depth 1 on `hist/` plus one per day folder that is needed.

### Reading (both layouts, MUST)

1. `PROPFIND hist/` depth 1. Entries are either legacy files `YYYY-MM-DD.bin` or day folders
   `YYYY-MM-DD/`. Ignore any other name.
2. Skip days older than the wanted window (by the day in the name). For each wanted day read
   the legacy file (if present) AND every `*.bin` in the day folder (PROPFIND depth 1).
3. Decrypt every blob, drop undecryptable ones, key the result by `properties.timestamp`
   (a point present twice keeps one copy). Sort by timestamp. A day can exist in both layouts
   (a phone switched layout in the middle of the day): the union is the answer.
4. A read error on a file is an error, not an empty file: never conclude "no data" from
   anything but a real 404 / empty listing (A0-9).

### Writer rules for layout 1 (the phone's old path, A0-9 fixed)

Only a real 404 on the GET means "no file yet" (then `If-None-Match: *`). Any other GET error
or an unparsable body aborts the append and keeps the points queued; the write is
`If-Match: <etag read>`; on 412 re-read and retry up to `hist_append_max_attempts`; never
overwrite a day file after a GET error.

### Rollout

The phone setting `hist_layout` (1 or 2) defaults to 2 (B1-3, from beta30-dev9): a phone that had the old default 1 is moved
to 2 once on update, after that the Advanced setting is the owner's choice. Phones write ONE layout at a time; readers always handle both.

### Damaged day file (B1-2)

A legacy day file that cannot be parsed twice with the same size and is the cut-off start of one of ours (an interrupted write, for example
exactly 98,304 bytes) is MOVED aside to `hist/<YYYY-MM-DD>.corrupt-<HHMMSS>.bin` (MOVE with `Overwrite: F`; nothing is deleted or overwritten) and
the day is rebuilt from the phone's local filtered trace (the phone is the source of truth). A body that does not look like ours (an error
page) is never touched. Readers MUST ignore any name other than `YYYY-MM-DD.bin`, `YYYY-MM-DD/` and `*.bin` inside it; the retention purge also
deletes a `.corrupt-` file with its day. The check runs once after the move to layout 2 (one PROPFIND of `hist/`, a read only when a legacy file of today or
yesterday exists) and in layout 1 when an append meets a damaged file. A parse error of a remote file is never retried in a loop and never reported as "no network".
Note: today the viewer does not download `hist/` at all (it reads `keystore.sealed.viewer` and
`pos.bin`); layout 2 matters to the phone's own readers (restore, second phone) and to a
future viewer. The viewer MUST NOT assume the file names beyond "ends with .bin".

## 4. Current position: `pos.bin` (F9-5)

- Always the latest DEFINITIVE position: the displayed current position that passed the
  acceptance rule. Never a provisional, coarse or rejected fix, never a point that thinning
  (F4-3) may still drop.
- Written with a plain `PUT` (one writer per device folder), only when its timestamp is newer
  than the last published one (no rewrite of an unchanged position).
- It carries no history. The history receives a point only when the point is FINAL; today no
  thinning exists, so every accepted point is final; since F4-3 (vehicle state only), the newest accepted
  point is held back from the stored trace and from the upload queue until the next one decides whether it
  stays (a corner, 25 m travelled, or 2 minutes elapsed); leaving the vehicle state releases it. The
  current position (`pos.bin`) is never held back. The legacy unpaced upload path (setting off) still
  publishes every accepted point immediately.

## 5. Viewer copy: base plus deltas (F9-4)

Today `keystore.sealed.viewer` (sealed envelope of the whole 30-day trace) is re-uploaded
whole every hour (about 3.8 MB for 3 days, with raw). New design, no raw, no hourly full
re-seal:

- The seal of the base, the deltas, `days/`, `parking.sealed` and the unpair marker: `SEAL-V2.md` (version 1 until the viewer
  says it reads version 2, then version 2 for good; at that moment a new base with a new `baseId`).
- BASE: `keystore.sealed.viewer`, same name and seal (passphrase from pairing), envelope
  `{ "v": 2, "kind": "hopmap-trace", "exportedAt": "<ISO>", "baseId": "<exportedAt as epoch ms>", "filtered": [...] }`.
  Re-sealed at most once per day (setting `viewer_base_interval_ms`, default 24 h) and at
  pairing. The `baseId` field is new and optional (viewers that do not know deltas ignore it
  and show the base: stale by up to one day).
- DELTA: `viewer-delta/<baseId>-<seq 6 digits>.sealed` (folder created with MKCOL), one per
  upload slot that has new filtered points (at most one per `viewer_delta_min_interval_ms`,
  default 15 minutes, because in seal version 1 each file costs one 600,000-iteration key derivation), created with `If-None-Match: *`, never
  rewritten. Sealed with the same passphrase. Envelope
  `{ "v": 3, "kind": "hopmap-trace-delta", "baseId": "<id>", "seq": n, "exportedAt": "<ISO>", "filtered": [new points since the previous delta] }`.
  `seq` starts at 0 for each base. Size: only the new points (a few KB).
- DEVICE NAME (optional field, all three files): `"deviceName": "<text>"` in the base, in every delta and in
  `status.sealed`. It is the readable name of the phone: "Maker Model" from the Android build (for example
  `Samsung SM-G973F`), or the name the owner typed in Settings > Device name (stored on the phone only). At most
  40 characters, no control characters, never an empty string (the phone omits the field rather than send ""). It
  is inside the sealed envelope, so the server never sees it. The phone writes it with every base, every delta,
  the empty base that replaces the viewer copy after "Delete all my trace", and every status; a changed name
  forces a new base and a new status at the next cycle. The folder name (`<deviceId>`, a hash) does not change.
  A viewer MUST ignore it when absent (older phone) and then shows the folder id; with several files it takes
  the value of the newest file it read (status by `seq`, otherwise the base or the newest delta).
- When a new base is written, the phone deletes the deltas of older bases afterwards
  (best effort). The viewer ignores any delta whose `baseId` differs from the base it read.
- Viewer algorithm (MUST when `viewer-delta/` exists): read the base; list `viewer-delta/`;
  for the files named with the base's `baseId`, download only the ones not yet cached (names
  are unique and immutable, so a name is a cache key), decrypt, merge `filtered` by
  `properties.timestamp`. `seq` gaps are tolerated (a delta that failed is retried by the
  phone under the next number, with the same points).
- Phone setting `viewer_delta_enabled`, default OFF until the viewer supports it. While OFF:
  the whole base is re-sealed at the old interval (`viewer_reseal_interval_ms`, 1 h), without
  raw, and no delta is written.
- `unpair` and "delete all my trace": see section 5.1 (they differ: only unpair ends the pairing).

### 5.1 Unpair and "Delete all my trace" (CR-B16, CR-X1, owner decision 3A, 2026-12-17)

Problem solved: the viewer treated "folder listed, `keystore.sealed.viewer` gone (404)" as "the
phone unpaired me" and forgot the passphrase `P`. "Delete all my trace" also deleted the base
while the phone stayed paired, so the viewer forgot a phone that was still paired. Old deltas
sealed with the old `P` also stayed on Murena after an unpair.

Decision: an EXPLICIT, SEALED unpair marker for unpair, and an EMPTY base (not a deleted one)
for "Delete all my trace". Rationale:
- Only the holder of `P` can write a marker that opens with `P`: the untrusted server cannot
  forge an unpair, and a marker left from an earlier pairing never opens with the new `P` (every
  pairing creates a new random `P`). The marker is bound to one pairing with no counter or id to
  keep in sync, and it says nothing to the server that the deletion of the base does not already say.
- A missing base is ambiguous (not written yet, deleted, server hiccup); a marker is not. The
  404 heuristic goes.
- An empty base is an ordinary v2 envelope: every viewer that reads F9-3 envelopes shows it as an
  empty trace and keeps the pairing, so delete-all stops looking like an unpair even for a viewer
  that is not updated.
- Both forms are harmless to a viewer that does not know them: the marker is an unknown file of
  the device folder (ignored, section 7) and the empty base is a valid base. The phone therefore
  writes them without a switch (checked against hopmap-viewer 0148eaa: `traceSets` accepts
  `filtered: []`; `src/unpair.mjs` looks only at `keystore.sealed.viewer`). A viewer without
  rule 1 below still forgets on the base 404 that follows the marker, as today.

**Unpair marker**: `viewer-unpaired.sealed` in the device folder. Same seal as the base (`FNDMKEY1`, or
`FNDMKEY2` when this pairing uses it, see `SEAL-V2.md`), sealed with the `P` being forgotten. Content (JSON, may carry the padding
field; readers ignore unknown fields):
`{ "v": 1, "kind": "hopmap-viewer-unpaired", "unpairedAt": "<ISO>" }`.

**Phone, unpair** (in this order; the marker PUT and the base DELETE must succeed, else the unpair is reported as failed and `P` is kept; the other server steps are best effort and logged):
1. PUT `viewer-unpaired.sealed` (plain PUT, replaces an older marker).
2. DELETE `keystore.sealed.viewer`, the `viewer-delta/` folder (one DELETE of the folder),
   `days/`, `parking.sealed`, `status.sealed`, `watch.req` (`DAYS.md`, `WATCH-REQUEST.md`).
3. Forget `P`; reset `viewer_base_id` = 0, `viewer_delta_seq` = 0, `viewer_covered_iso` = "",
   and the base and upload times, so a later pairing starts with a fresh base.
4. Unpair does NOT delete `hist/` (owner decision q14 A, 2026-12-18; the phone code already does
   this). Unpair only ends the desktop pairing. `hist/` is the phone's own MLS-encrypted
   history (its Murena backup); only "Delete all my trace" deletes it. The viewer does not read it
   and MUST NOT depend on it being present or absent after an unpair.
The local trace stays on the phone (unpair is not a deletion).

**Phone, new pairing** (`Pairing.confirm`): DELETE `viewer-unpaired.sealed` (best effort) before
publishing the new base. With deltas ON the new base resets the delta values like a normal BASE
step (new `baseId`, `seq` 0, older deltas purged).

**Phone, "Delete all my trace"** (the pairing is kept):
1. DELETE `pos.bin`, `keystore.sealed`, `hist/` (one DELETE of the folder), `viewer-delta/`,
   `days/`, `parking.sealed`, `status.sealed`, `watch.req`.
2. If paired: PUT an EMPTY base over `keystore.sealed.viewer`:
   `{ "v": 2, "kind": "hopmap-trace", "exportedAt": "<ISO>", "baseId": "<now ms>", "filtered": [] }`
   (`baseId` only when deltas are ON), and reset `viewer_base_id` (to that id, or 0),
   `viewer_delta_seq` = 0, `viewer_covered_iso` = "". Never a marker. If not paired: DELETE
   `keystore.sealed.viewer` (leftover).
3. A step that fails is remembered ("server deletion pending") and retried by the next upload
   slot; the slot uploads nothing else before the deletion has gone through (CR-B3).

**Viewer (MUST)**. The phone writes both forms from the build after 0.1.0-beta36; they are safe
for older viewers (see above), but rules 1 to 3 are what makes delete-all and unpair distinct:
1. Auto-forget a device ONLY when `viewer-unpaired.sealed` exists in its folder AND opens with
   the stored `P` AND its `kind` is `hopmap-viewer-unpaired`. Then forget `P` and drop every
   cache of that device: the base, the delta cache (all `viewer-delta/` entries, any `baseId`),
   days and parking.
2. A marker that does not open with the stored `P` is a leftover of an earlier pairing: ignore it
   (no error, no forget).
3. Base missing (404) and no valid marker: NOT an unpair. Show "this phone's copy is missing" (keep
   the last good trace on screen if cached) and keep `P`. The viewer MAY offer "Forget this
   phone" as a manual action: phones up to 0.1.0-beta36 unpair without a marker, so their unpair
   is seen only as a missing base.
4. An empty base (`filtered: []`) is a normal base: show an empty trace ("the phone deleted its
   trace"), keep the pairing, drop cached deltas whose `baseId` differs from the base (the rule
   of section 5).
5. Never auto-forget on a network error, a 5xx, a listing failure or a base that fails to decrypt
   (as today).

## 6. Counters (F9-7, phone only)

The phone's hourly usage line gains uploads per day and bytes by kind: position (`pos.bin`),
history (`hist/`), viewer copy (base and deltas), check (conditional request). No viewer
action needed.

## 7. What the viewer agent must do (summary)

1. Accept a sealed envelope without `raw` (REQUIRED, blocking: see section 1).
2. Optional now, needed before the phone default changes: read base plus deltas (section 5).
3. Optional: read `hist/` in both layouts (section 3) if it ever downloads history.
4. Do not infer "phone dead" from an old `pos.bin`: the phone uploads at most every slot
   (default 5 minutes, 15 minutes at night) and not at all while nothing is new.
5. Unpair and "Delete all my trace" (section 5.1): forget a phone only on a `viewer-unpaired.sealed`
   that opens with its `P`, then drop its delta cache; an empty base is an empty trace, not an unpair.

## 7. Day summaries and parking (FX-D)

Two more optional files of the device folder, each behind its own switch (both OFF by default): `days/<yyyy-mm>.sealed` and `parking.sealed`. Layout, rhythm (at most one write per 60 minutes, only when a day changed) and removal rules are in `DAYS.md` sections 9 and 12 (items 27 to 31). They are sealed like `viewer-delta/` and counted in the usage statistics as `days` and `parking`. A reader MUST ignore an unknown file of the device folder.
