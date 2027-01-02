# Status report: why a position is not updated (shared contract, phone and viewer)

Status: SPEC v1, written by the phone agent (F10), 2026-12-11. Readers: the phone app (own map screen,
group members) and the desktop viewer (task V-F9). Anything marked MUST is part of the contract. The wording
of the sentences (section 5) is a PROPOSAL: the owner's decision q3 is pending, so keep the sentences behind
the i18n keys below and change only the strings.

## 0. Principle

Only the phone knows why it is quiet, and it can say so only while it can still reach Murena. So the phone
announces its status in advance, with the time by which it promises news, and the reader interprets silence
against that promise. Silence alone can never tell "no network", "switched off" and "app killed": the
sentences never claim more than the data gives.

## 1. Where the status travels

| Mode | Carrier | Sealing |
|---|---|---|
| Solo, paired desktop viewer | `HopMap/solo/<deviceId>/status.sealed`, one small file, overwritten (one writer) | same as the watch request, `kind` 0x02: see `WATCH-REQUEST.md` section 2.1 (HKDF-SHA256 from the viewer passphrase, AES-256-GCM) |
| Group | optional property `hopmap_status` (the object of section 2) in the position payload of `pos/<memberId>.bin`, which is already an MLS message | MLS |

No pairing and no group: no status is written at all (nothing would read it).

The phone writes the status only when something changed (with `dataMode` minimum the position is part of it), when the declared promise runs out (section 3), or
with a watch answer. Nothing changed and promise still valid: no request at all.

## 2. The status object (plaintext JSON, UTF-8, `_pad` allowed)

```json
{
  "v": 1,
  "kind": "status",
  "seq": 41,
  "at": 1797000000000,
  "app": "0.1.0-beta29-dev18",
  "state": "still",
  "stillSince": 1796980000000,
  "lastFixAt": 1796999000000,
  "lastFixAccM": 6.5,
  "lastFixSrc": "gps",
  "declaredMs": 1800000,
  "nextNewsBy": 1797003200000,
  "mode": "normal",
  "reason": "still",
  "reasonSince": 1796980000000,
  "gasp": null,
  "watch": { "req": "<id>", "state": "active", "until": 1797000600000, "answeredAt": 1797000020000 },
  "fix": { "t": 1797000020000, "lat": 0.0, "lon": 0.0, "accM": 5.0 },
  "battery": { "pct": 41, "charging": false },
  "_pad": "  "
}
```

All times are epoch milliseconds by the phone's clock. Every field except `v`, `kind`, `seq`, `at`, `state`,
`declaredMs`, `nextNewsBy`, `mode` and `reason` is optional; a reader MUST ignore unknown fields and a
status with `v` above 1.

| Field | Meaning |
|---|---|
| `seq` | counter, increases with every write (a reader keeps the highest and ignores older, e.g. a replayed file). |
| `at` | when the phone wrote it ("checked at"). |
| `app` | app version string. |
| `state` | `still`, `walking`, `vehicle` (the movement state machine; since 0.1.0-beta50 never `still` while the last GPS fix shows a walking or driving speed) or `unknown` (MV4: while there is no usable GPS fix, see `no_gps_fix`). A reader that does not know a value MUST show it as "unknown", never as movement. |
| `stillSince` | since when the phone is at its present place (only with `state = still`). Since 0.1.0-beta50: when the state became `still`, or, when a later fix is clearly at another place, the time of the first fix there (the earliest moment the phone is known to have been there; it may have arrived sooner). It can therefore move forward while `state` stays `still`. |
| `lastFixAt`, `lastFixAccM` | time and accuracy (m) of the last accepted fix (not its coordinates). |
| `lastFixSrc` | optional (ST1-3): the provider of that fix, `gps`, `network` or `fused`; a reader that does not know the value or finds none omits the source from the sentence (`status_here_still_nosrc`). In a group the position's own `provider` property may serve as a fallback. |
| `lastCheckTs`, `lastCheckSrc` | optional (ST2, 2026-12-15): the time of the last position CHECK (a cycle that tried to get a fix; epoch ms) and what it got (since 0.1.0-beta50 a cycle to which Android only gave an old, cached fix does not count as a check now, but at the time that fix was measured): `gps` (a GPS fix at least as accurate as the good-accuracy setting), `coarse` (a fix that is not good GPS: network, fused, a coarse GPS fix) or `none` (no fix at all). It is NOT the write time `at` and never a heartbeat. A reader MUST never call a `coarse` check "GPS"; it also accepts the snake_case spelling `last_check_ts`, `last_check_src` (the viewer does). Older phones send neither: the reader then shows "Status sent {at}" and no check. `lastFixAt` (last accepted fix) can be older than `lastCheckTs`: the sentence says "last seen" for the first and "last check" for the second, and the check time is never earlier than the last seen time. |
| `declaredMs` | the promise: "the next news within this long after `at`", the interval the phone itself plans (section 3). |
| `nextNewsBy` | `at + declaredMs + slack`: the latest time news is expected, the slack covering what Android allows. A reader says "overdue" only after this time. |
| `mode` | `normal`, `watched` (a watch lease is active) or `night` (night mode, F9-6, slots of 15 min). |
| `reason` | the current reason code, section 4. `none` when everything is normal. |
| `reasonSince` | when the reason started. |
| `gasp` | last-gasp detail when `reason` is `last_gasp`: `battery_low`, `shutdown`, `location_off`, `permission_revoked`. |
| `watch` | the answer to a watch request: `req` (echo of the request id), `state` one of `active`, `ended`, `refused`, `rate_limited`, `expired`, `until` (lease end), `answeredAt` (when the first fix of this lease was sent). |
| `dataMode` | optional, SOLO status only (since 0.1.0-beta54): `"minimum"` or `"full"`, what the phone sends to its folder on Murena (section 12). Absent or unknown = full. |
| `fix` | with `dataMode` full (or absent): the fresh fix, ONLY while `watch.state = active` (a status written for a watch answer). With `dataMode` minimum: the last position in EVERY status (section 12). Coordinates inside the sealed file; never in clear. Accepted by the F2/F8 rules, never coarse. The viewer shows it as the current position. |
| `battery` | SOLO status only (`status.sealed`, read by the owner's own viewer), and ONLY if the owner switched "Share the battery level with my own desktop viewer only" on (default OFF). `pct` 0 to 100, `charging` boolean. NEVER present in the group property `hopmap_status` (owner decision OD-2, 2026-12-13): a phone never writes it for a group, a group reader MUST ignore it if an old phone still sends it. |
| `deviceName` | optional, SOLO status only (never in a group property): the readable name of the phone, "Maker Model" from the Android build (for example `Samsung SM-G973F`) or the name the owner typed in Settings > Device name. At most 40 characters, no control characters, never empty when present. Old viewers ignore it. The same value is in the viewer copy (`UPLOAD-LAYOUT.md` section 5), so the viewer has it even before the first status and after "Delete all my trace". A reader shows it instead of the folder id and falls back to the id when absent. |

## 3. The declared quiet period

- `declaredMs` is what the phone really plans: the next upload slot while moving or watched (default 5 minutes),
  the status heartbeat while still (default 5 minutes since the owner decision OD-1, 2026-12-13, it was 30; setting `status_heartbeat_ms`, Advanced), the night slot in night
  mode (default 15 minutes).
- `nextNewsBy = at + declaredMs + slack`, `slack = max(2 min, 75 percent of declaredMs)` (setting
  `status_slack_percent`), because Android may delay an inexact alarm by up to its window (about 75 percent of the
  requested delay) even in the best case, and by the standby bucket quota in the worst case (see the F5 notes).
- A still phone writes ONE status ("still, next news within 5 min") and then nothing, until the heartbeat is
  due (one tiny PUT) or something changes. Battery estimate: a check without a GPS fix is one wake-up and a few
  small HTTPS calls; going from 15-30 min to 5 min multiplies these wake-ups by about 4 while still (an
  estimate, not measured: the owner's day-long measurement, checklist d3, gives the real cost; the old
  values stay selectable in Settings, "Stopped: shared position update", and in Advanced, "Status renewal while still"). A moving phone's news is its normal slot uploads.
- In group mode the status rides on `pos/<memberId>.bin`, which the slot rewrites every slot anyway: `at`
  advances every slot, so the group heartbeat is the slot.
- A reader decides "overdue" with: `now > nextNewsBy` (compare to its own clock; allow its clock skew).

## 4. Reason codes (plain codes, English wording keys in section 5)

| Code | When the phone sets it | Sentence key |
|---|---|---|
| `none` | normal operation | (moving, or fresh) |
| `still` | still since `stillSince`, location works, announced quiet | `status_here_still`, `status_here_still_nosrc` (late: `status_probably_still`) |
| `night_quiet` | still and night mode is shortening the schedule | `status_night_quiet` |
| `location_off` | the system location switch is off | `status_location_off` |
| `no_gps_fix` | MV4: the cycles run but only coarse or non-GPS fixes arrive (3 cycles in a row by default, setting): no GPS signal. `state` is `unknown`, `reasonSince` = when the first of those cycles ran; the cycles back off to 3 minutes. Ends with the first usable fix. Also (OC7, since 0.1.0-beta54) when the phone was in a vehicle and has had no position of any kind for 30 minutes (setting): `reasonSince` is then the time of that last position. | `status_no_gps_fix` |
| `no_network` | the last upload attempt failed for lack of network (written on reconnect: "offline from .. to ..", `reasonSince` = start) | `status_no_network` |
| `upload_failing` | uploads fail although the server answers (a damaged file on the server, an error status, a refusal): NOT a lack of network. Optional `detail` = `corrupt` (a history file on the server is damaged, the phone moves it aside and rebuilds it) or `refused` (the server answered with an error or refused the login); no `detail` = some other failure. `reasonSince` = start of the failures. Ends with the first slot that writes its history. | `status_upload_failing`, `status_upload_failing_corrupt`, `status_upload_failing_refused` |
| `battery_saver` | the system battery saver is on (updates may be late) | `status_battery_saver` |
| `permission_missing` | the location permission is missing or was revoked | `status_permission_missing` |
| `recording_disabled` | the user switched recording off | `status_recording_disabled` |
| `last_gasp` | the last message before an expected silence; `gasp` says why | `status_last_gasp_<gasp>` |

When several apply, the phone reports the most informative one in this order: `last_gasp`, `permission_missing`,
`location_off`, `recording_disabled`, `battery_saver`, `no_gps_fix`, `no_network`, `upload_failing`, `night_quiet`, `still`, `none`.
`no_network` is set only after a real connection error (no route, DNS, timeout, reset) and ends at the first answer of the server of any kind (even an error status or a 304). A reader that does not know `upload_failing` or `detail` MUST treat the reason as an unknown problem and show the plain sentence (it must not say "no network").

Last-gasp and recovery: the phone writes a status with `reason = last_gasp` and `gasp` = `battery_low` or `shutdown` when it receives low battery
(the system low-battery broadcast, about 15 percent on most phones; setting `battery_low_pct` is the level shown), shutdown (best effort, a second or two); location switched off and a revoked permission are NOT gasps: they are the reasons `location_off` and `permission_missing` of every later status. (Previously planned: gasp values `location_off`, `permission_revoked`; readers still accept them.) The old sentence continues: location permission
revoked, as long as it can still reach Murena; after the problem ends it writes a normal status.
"Offline" cannot be announced in advance: on reconnect the phone writes `no_network` with `reasonSince` set to
the start, then a normal status.

## 5. Sentences (PROPOSAL, owner decision q3 pending) and i18n keys

English only for now. `{since}`, `{at}`, `{next}`, `{ago}`, `{every}` are local clock times or durations
formatted by the reader (for example `02:10`, `~15 min`). Keys are the names the viewer and the phone use.

| Key | English text |
|---|---|
| `status_here_still` | Here, still since {since} (checked {at}, {source}). `{source}` is `GPS`, `network` or `fused`, from `lastFixSrc` (ST1-3). Used while NOT late. |
| `status_here_still_nosrc` | Here, still since {since} (checked {at}). Same, when the source is absent or unknown (older phone). |
| `status_probably_still` | Probably here, still since {since}; last check {at}. Used when LATE: `now > nextNewsBy` (the announced next-news time). Replaces `status_overdue_still`. |
| `status_probably_moving` | Probably moving; last check {at}. (the phone's own screen only, when its own next check is late) |
| `status_night_quiet` | Here, still since {since} (night mode, checked {at}). |
| `status_moving` | Moving, updated {ago} ago. |
| `status_overdue` | No news since {at} (expected every {every}). Last known: {laststate}. It may be in a tunnel or without network. Do not assume this is the current position. |
| `status_location_off` | Location is switched off on this phone since {since}. |
| `status_permission_missing` | HopMap has no location permission on this phone since {since}. |
| `status_recording_disabled` | Recording is switched off on this phone since {since}. |
| `status_battery_saver` | Battery saver is on since {since}: updates may be late. |
| `status_no_gps_fix` | No GPS signal since {since}: the phone only gets coarse positions, so the movement is unknown. Positions are kept when it finds the signal again. |
| `status_no_network` | The phone had no network from {since}; positions are kept on the phone and sent when it reconnects. |
| `status_upload_failing` | Uploads have been failing since {since}; positions are kept on the phone and sent when it works again. |
| `status_upload_failing_corrupt` | Uploads have been failing since {since}: a history file on the server is damaged; the phone is repairing it. Positions are kept on the phone. |
| `status_upload_failing_refused` | Uploads have been failing since {since}: the server refused them. Positions are kept on the phone and sent when it works again. |
| `status_last_gasp_battery_low` | Last message at {at}: battery low (about {pct} %). The phone may have switched off. |
| `status_last_gasp_battery_low_nopct` | Last message at {at}: battery low. The phone may have switched off. (used when the status carries no battery level) |
| `status_own_moving` | Moving; next position in about {seconds} s. (the phone's own screen only) |
| `status_own_moving_now` | Moving; next position any moment. (the phone's own screen only; used instead of `status_own_moving` when under a second remains) |
| `status_last_gasp_shutdown` | Last message at {at}: the phone was shutting down. |
| `status_last_gasp_location_off` | Last message at {at}: location was switched off. |
| `status_last_gasp_permission_revoked` | Last message at {at}: the location permission was revoked. |
| `status_unknown_old_phone` | Last seen {at}. (This phone does not announce its status.) |
| `watch_sent` | Request sent at {at}; the phone checks at the latest every {every}. |
| `watch_answered` | Answered at {at}. |
| `watch_no_answer` | No answer after {minutes} min. The phone may be asleep, offline or running an older version. |
| `watch_refused` | This phone refuses watch requests (setting on the phone). |
| `watch_rate_limited` | The phone limits how long it can be watched; try again later. |

Rules for the reader (MUST):

1. The sentence is chosen by the first matching case: a status newer than the last news with a `reason` other than
   `none`/`still`/`night_quiet`, then late (`now > nextNewsBy`), then `still`/`night_quiet`, then `moving`.
2. Late: a still phone gets `status_probably_still` (it says "Probably" and the last check time); any other
   state keeps `status_overdue` with the do-not-assume line, and the last known state (`laststate`: moving,
   walking, at a speed if known) comes from the last status, never from silence. A late status also gets the warning badge (section 7).
3. A phone without status (old version, no `status.sealed` / no `hopmap_status`): show `status_unknown_old_phone`
   and keep today's "last seen" behaviour. Never "phone dead".
4. A reason reported by the phone (location off, permission, recording disabled, last gasp, battery saver) is shown
   with a visible difference from "as announced" and "overdue" (for example a warning colour).

## 6. Group mode detail

The object of section 2 is the value of the optional property `hopmap_status` of the position GeoJSON feature
properties, inside the MLS-encrypted `pos/<memberId>.bin`. `fix` is never present there (the position is the
feature itself). There is NO `battery` here (OD-2: the battery level never reaches a group; the status of a group property is built without it, whatever the solo switch says; no per-group switch exists). Old phones ignore the unknown property.

## 7. Phone map screen

The bubble and phones list of a GROUP member (SB) word the calm cases of section 5 by durations and ages ("Here, still for 35 min ·
checked 2 min ago", "Moving · position from 2 min ago", "Probably still here · last news 25 min ago"). The choice of case is that of
section 5 (same late rule); no field or key of this contract changes, and a viewer keeps its own wording.

ST1 (owner decisions 2026-12-14): the status sentence is NOT a permanent line on the map. It appears ONLY in the
popup of the marker the owner touches (own marker: the phone's own state; a group member's marker: from their
`hopmap_status`; the viewer: the marker or row of the phone). A small warning badge (an amber disc with "!") is
drawn on the marker, without touching, when the sentence is a PROBLEM (`no_network`, `no_gps_fix`,
`upload_failing`, `location_off`, `permission_missing`, `recording_disabled`, `battery_saver`, `last_gasp`) or LATE
(`now > nextNewsBy`); a normal status shows nothing. No banner. The map's accessibility description carries the
own sentence ("Warning: ..." for a problem), because markers are not reachable by a screen reader. The one thing
that stays visible on the map is the transparency chip "Someone is watching ..." while a watch lease is active.
Fresh or late: fresh = "Here, still since HH:MM (checked HH:MM, GPS)."; late (past the announced next-news time)
= "Probably here, still since HH:MM; last check HH:MM." The own phone judges late against its own next check
plus the slack of section 3.

## 10. Optional look of a phone in a group: `hopmap_style` and `hopmap_joined` (U7-3, V-U2)

The position GeoJSON feature of a group (inside the MLS-encrypted `pos/<memberId>.bin`) already carries private properties
next to the coordinates (up to 0.1.0-beta42 also `_login_hash`; the account of a member is now in the group's
own member list): `hopmap_status` (section 6) and now two more. All are optional; an old app or a reader that
does not know them ignores them and keeps its automatic assignment of the eight looks.

| Property | Meaning |
|---|---|
| `hopmap_style` | integer 0..7: the look the owner chose in "My icon", an index in the table of eight looks (0 frog, 1 toad, 2 tadpole, 3 tree frog, 4 red frog, 5 teal toad, 6 pink tadpole, 7 slate tree frog; silhouette AND colour differ, which is the colour-blind rule). A value outside 0..7 or not a number = no wish. |
| `hopmap_joined` | epoch milliseconds: when this phone joined the group (the creator: when it created it). Used only to order members for the clash rule. A phone that joined before the property existed has no record and sends the moment of its first stamp with the new version (later than the truth). |

Clash rule (the same for every reader, from the payload alone): order the phones that appear on the map by `hopmap_joined`
ascending (absent = last), ties by phone key. Walk that order; a wish is granted when no earlier phone has it. Phones without a wish, and the
losers of a clash, keep the style the reader stored for them when it is still free, else take the first free style (all eight used: a style is
reused). So the member who joined first keeps the style; the other keeps their choice on their own phone, but every reader draws them with
another style, and the phone itself draws its own marker with the style the others see (two identical markers never appear on one screen).
The phone's picker greys the looks used by other phones in the group and says so. Solo mode (no group) sends nothing: the own marker uses the
chosen look locally. The viewer: draw `hopmap_style` when present and granted by the rule, keep its automatic assignment otherwise.

## 8. What the viewer agent must do (summary)

1. Read `status.sealed` with a conditional GET, open it (WATCH-REQUEST.md section 2.1), keep the highest `seq`.
2. Compute the sentence with the rules of section 5 from the status and the age of the last news; keep the keys.
3. Show the watch request state from `watch` (sent, waiting, answered, no answer, refused, rate limited).
4. Old phones: fall back to "last seen".

## 9. Privacy: what a reader learns (F10-5)

The status is sealed like the other data; the server sees only that a small file changed, its size (padded to a
multiple of 256 bytes) and the time. A reader (the paired viewer, or a group member) learns: whether the phone is
still, walking or in a vehicle, since when it has been still, when it last measured, when it promises news, whether
location, permission or recording are off, whether battery saver is on, that it lost the network and since when,
and a last gasp (battery low, shutdown). A GROUP member NEVER learns the battery level (OD-2); the owner's own paired viewer learns it only if the owner switches on
"Share the battery level with my own desktop viewer only" (default off). Nobody learns coordinates from the status, except the
`fix` of a watch answer or of the data mode minimum (section 12), which only the paired viewer can read (solo: sealed with the viewer passphrase;
group: it is the position the members already share). The owner can refuse watch requests and can stop sharing with a
group, which removes the group position and its status. Nothing in the status is written when no viewer is paired and
no group is joined.
 
## 11. ST2: honest check time and source (2026-12-15)

The beta34 review found "checked 20:26, GPS" where 20:26 was the time the status was written and the real last check
was a coarse fix at 20:16. Since ST2 the status carries `lastCheckTs` and `lastCheckSrc` (section 2). The phone-side
sentence uses them: `status_here_still` shows `{source}` = `GPS` for `gps`, `approximate` for `coarse`, and no source
(`status_here_still_nosrc`) for `none`; `{checked}` is `lastCheckTs`. Without the fields the old rule applies.
Viewer: task V-I4 (reads both spellings). The uploads that answer HTTP 423 (locked) are retried once after a short wait
(setting `mv_lock_retry_s`, 1.5 s); no contract change.

## 12. Data mode: `dataMode` and `fix` (M3, 0.1.0-beta54)

- `dataMode` is `"minimum"` or `"full"`. It is optional: absent or unknown means full. Never in a group property.
- With `minimum` the phone writes only `pos.bin` and `status.sealed` in its folder and looks for `watch.req` (a few times a day it also reads
  `config.bin`, to see that the folder still exists). No history, no viewer copy, no days, no parking file.
- The viewer cannot read `pos.bin` (MLS). So with `minimum` EVERY status carries `fix`, not only during a watch request: the position that
  `pos.bin` carries, accepted by the same rules (only a definitive position), with its own time in `t`. No position known yet: no `fix`.
- The status is written again when that position changes, in the normal upload slot. No wake-up is added for it.
- With `full` nothing changes: `fix` only in a watch answer.
- After a switch in either direction the next slot writes a status with the new `dataMode`, even when nothing else changed.
- The copies written before the switch to `minimum` stay as they are, unless the owner chose to delete them. Then the viewer copy is an EMPTY
  base (the pairing stays, as after "Delete all my trace", `UPLOAD-LAYOUT.md` section 5.1). A viewer paired while the mode is `minimum` also
  gets an empty base. The retention time is not applied to the old copies during `minimum`.
- Back to `full`: a new complete base, the day and parking files again, and the history points that waited on the phone.
