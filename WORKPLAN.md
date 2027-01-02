# FindMe — In-depth review & working plan (2026-12-07)

Scope: `findme-main` (Android app + docs + V2 server stub) and `findme-viewer-main` (Electron/web viewer).
Paths: Android = `android/app/src/main/kotlin/org/findme/app/…`, Viewer = `findme-viewer-main/…`.
Priorities: **P0** = broken / data loss / security hole — fix first. **P1** = important. **P2** = improvement.

How findings were verified:
- **Checked directly in the code during this review:**
  - receiver hold (A0-1), MLS state not persisted (A0-3), shared `member_id` key (A0-6)
  - sender identity dropped (A1-3), `PositionFilter` unused, ntfy image typo, missing `proguard-rules.pro`
  - viewer Close button bug (W0-1); the viewer crash, x25519 output and bundle freshness were checked by running them
- **Based on careful code reading but not re-run:** everything else.
- **Must be confirmed at runtime or in the mls-kmp library:** items marked *(verify)*.

---

# Next beta: seal v2, fewer writes, free GPS, data mode, one planner (owner, 2026-12-31, branch seal-v2-modes)

Order fixed by the owner. One commit per item, each one green before the next. Not published from this branch.

- [x] SM-A. (CR-X3, with CR-I2 and CR-S3) Files for the paired desktop viewer: seal version 2 as in `docs/SEAL-V2.md` (HKDF, the name and a generation bound to each file). Version 1 until the viewer of the current pairing says it reads version 2; then for good, for this pairing. At the switch the base, the day files and the parking file are written again. Test vectors of the contract, and the rollout with the in-memory WebDAV. Done 2026-12-31 (build and unit tests with an in-memory server, not seen on a phone nor with the real desktop app).
- [x] SM-B. (CR-I1) Fewer rewrites of the encrypted settings file: run-time state with no secret in a plain file, the MLS states in a file of their own, one save of the MLS state per batch and before the batch leaves (CR-B5 stays true). Migration that loses nothing if the app is killed at any step. Writes per cycle counted before and after by a test. Done 2026-12-31 (build and unit tests, not seen on a phone; no battery figure). Measured by `CycleWritesTest` over a rest, a drive and a walk: the file with the account was written 18.7 times per check by the service and 21.9 by the alarm, now 0 (one write in the whole journey, for the parking); instead a small encrypted file 4.3 times and a small plain one 7.0 (service) or 8.8 (alarm) times. MLS state for a batch of 20 points and the position: 21 writes before, 1 now. The groups keep their own MLS state in pond-kit, one save per message: not changed here.
- [x] SM-C. (M2-1 to M2-4) Use the positions of a GPS that another app already runs: `FreeGps`, a passive listener of the recording service, only while walking or riding and only when HopMap's own continuous GPS is off. The positions are stored with the next check, by the rules every position goes through; no check comes sooner and the movement decision does not change. On by default with both battery choices; Debug settings: on or off, one position per 30 s and 20 m when walking (in a vehicle: the interval of the continuous GPS). Done 2026-12-31 (build and unit tests with a simulated phone, not seen on a phone). The wake-ups were NOT measured: Android may wake the app for each position that arrives, at most one per interval. The export now counts the minutes of listening, the positions seen and the ones kept.
- [x] SM-D. (M3-1 to M3-4) Data mode MINIMUM or FULL (default and existing installs: FULL), on one screen "Modes" with the battery choice. Contract: `dataMode` in `status.sealed`. The viewer cannot read `pos.bin` (MLS), so in MINIMUM every status carries `fix` (same acceptance rules and own time as `pos.bin`), written again when that position changes, at the pace of the upload slots and without extra wake-ups; in FULL `fix` stays as today. After a switch either way a status goes out at the next slot even if nothing else changed. Done 2026-12-31 (build and unit tests: the real upload slot with an in-memory server; not seen on a phone nor with the real desktop app). Settings shows one line "Modes" that opens the screen; the three delays stay in Advanced. The copies on Murena stay unless the box in the question is ticked; the retention time is not applied to them meanwhile. The points recorded with MINIMUM wait in the upload queue (its cap thins the oldest) and leave when the mode is FULL again. No traffic figure is shown: none was measured.
- [x] SM-E. (OC7) One planner for the next check, fewer visible settings, an event list that keeps the real events, and "in a vehicle" without any position for a long time. Done 2027-01-01 (build and unit tests, not seen on a phone). `CyclePlanner` (no Android) gives the next delay for the service, the alarm and the scheduler: compared with the old code, written out in the test, for 300,000 random situations, and over a whole invented day whose delays were noted from the app before the change (service and alarm, Accurate and Eco, and after a motion trigger). Settings: the reference values (Debug) are in seven closed blocks by subject; every value keeps its field, its stored value and the reset. Event list: motion triggers and alarm wake-ups of the same hour are one line with their number (`event_group_min`). Vehicle without any position for 30 minutes (`vehicle_lost_min`, 0 = never): the status says "unknown, no GPS since"; the movement state itself is left alone.
- [x] SM-F. (GW4) A drive without GPS when the alarm records alone, and facts in the diagnostic export about a fused position without a GPS one. Done 2027-01-01 (build and unit tests, not seen on a phone). When the alarm records alone and sees a precise non-GPS position with a driving speed: the next check is asked 30 s later (`mv_nongps_ride_interval_s`), by an exact alarm also while "stopped", with the long wait for the GPS (30 s, never more than half of the time the alarm keeps the CPU awake). Two such checks that agree keep this going; one false speed costs one early check. What the alarm remembers is stored encrypted, because Android may end the app between two alarms, and goes with "Delete all my trace". **Not possible without the recording service:** keeping the GPS on between two checks, and being sure of a position at each check: Android gives an app in the background a few positions per hour. So this helps less than the recording service, which the app keeps trying to start again.
- [x] SM-G. Final review of the whole branch. Done 2027-01-02 (build and unit tests, not seen on a phone). Two faults found and fixed: (1) Minimum with "delete the copies" that could not be done yet, then Full, then Minimum again forgot the deletion of the old copy for the desktop app: now no step of a deletion is ever dropped; (2) positions of another app's GPS that waited for the next check could enter the trace after "Delete all my trace": they go with it.
- [ ] SM-T. Owner tests (checklist.md section 0), after the beta that lists them.

---

# Direction to a place, a member or a meeting point (owner, 2026-12-31 branch go-to, in 0.1.0-beta53)

Asked by the owner: a direction to the parking that ignores the recorded walk; and members of a group who find each other, by a point of the map or by a member, on the screen with the compass and the metres. Also alone, to go to a point of the map.

- [x] GT1. (build and unit tests, not seen on a phone) (P1) Parking card: two choices, back along the recorded steps (as before) and a straight line to the parking (the trace is never read).
- [x] GT2. (build and unit tests, not seen on a phone) (P1) Long press on the map: "Go to this point" or "Mark parking here" (same confirmation as before). No group and no account needed.
- [x] GT3. (build and unit tests, not seen on a phone) (P1) A member's bubble (another person, or another phone of the owner) opens the direction to them. The target follows their newest known position, asked for with the existing watch request and its limits; its age is always shown; arrival is not final; a member who stops sharing takes the arrow away.
- [x] GT4. (build and unit tests, not seen on a phone) (P1) One screen for both: the direction modes show one distance, no path, no GPX; landscape, largest font, TalkBack (direction and distance spoken, paced by a setting).
- [x] GT5. (build, unit tests with several phones on a server in memory, not seen on a phone nor on a real account) (P1) Meeting point: "Meet here" on a point of the map, sent sealed to one group. The others see it on their map, with who and when, and get one notification that opens the direction. One per group (the newest wins), cancelled by its author for everybody, hidden by anyone on their own phone, gone by itself after a duration (setting, 3 hours). It neither needs nor starts the sharing of a position, and adds no wake-up.
- [ ] GT7. Open, for the owner: while recording is off on a phone, it learns of a meeting point only when HopMap is opened (no wake-up is scheduled then).
- [ ] GT6. Owner tests (checklist.md section 0, gt1 and following), after the published beta.

---

# One recording cycle for the service, the alarm and the map (owner, 2026-12-30, "Restructure first", branch one-cycle)

From the audit `docs/AUDIT-RECORDING.md`: the recording cycle exists three times and the copies disagree. Nothing is published before the service and the alarm share one cycle, checked by replaying the owner's backups (local only, never in the repo). One commit per step. The service's behaviour is the reference.

- [x] OC1. (built and run) Safety net: the real service and the real alarm run on a simulated phone with recorded or invented fixes; each check gives one line (state, candidate, verdict). The same tests run before and after the change.
- [x] OC2. (built, unit tests, scenes and replay) One class, `RecordingCycle`, for the service and the alarm, with the decisions in `CycleRules` (no Android). What differs between callers is an explicit input (`CycleCaller`). The map refresh shares the part that judges and stores a position, not the movement state.
- [x] OC3. (built, unit tests, not seen on a phone) One lock for a whole cycle, every wait bounded, the map stays quick. A late service that the alarm takes over is no longer refused as a duplicate (audit C2).
- [x] OC4. (0.1.0-beta51; each with a test that failed before; not seen on a phone) Faults of the audit, one commit each: A1 (check soon after a movement), A2 (parked phone back to "vehicle"), A3 (a walk confirmed by a non-GPS position or without steps), A4 (a non-GPS position just after a GPS one counted as usable), D2 (parking and segments after a correction by the owner).
- [x] OC5. (build and unit tests) Dead code of the audit, section E: `PositionFilter`, the stored last speed and last evaluation that nothing read, and the older movement rules that only tests could reach (with `B2ReplayLocalTest`, which compared the two; `CycleReplayLocalTest` replaces it).
- [ ] OC6. Owner tests (checklist.md section 0, oc1 and following), after the published beta.
- [x] D1 of the audit: DECIDED by the owner (2026-12-30). A bike ride within 5 minutes of a car trip becomes "vehicle" (`nextToVehicle`, unchanged, unit test added); the owner's correction of a trip wins.
- [x] OC7. (SM-E, 0.1.0-beta54; build and unit tests, not seen on a phone) Was open: the number of settings, one planner for the next delay (retry, quick check, watch), the list of events, and what to do with "in a vehicle" when no position at all arrives for a long time (the state is kept, as before; the points say "unknown").

---

# A drive lost although the phone was awake: the wait for the GPS was cut short (owner, 2026-12-30 on 0.1.0-beta50, branch gps-wait)

Seen on the owner's phone (Fairphone, Android 16): no point in the trace for about 15 minutes of a drive, and the start of the drive before it seen about 5 minutes late. Diagnostic backup of the same day. New values are Advanced settings with Reset.

Cause: the app was awake and checked 15 times. Each time a precise "fused" position arrived about 20 ms after the start and ended the wait; the acceptance rule then refused it, because only a GPS position counts while the phone moves (or just after a GPS position). So the GPS never got its 5 seconds, nor the 30 seconds of a retry. After three such checks the app said "no GPS signal" and checked every 3 minutes only. In the same drive, a GPS request that stayed open got its first position after 2 seconds.

- [x] GW1. (0.1.0-beta51; build and unit tests, not seen on a phone) A non-GPS position that the acceptance rule would refuse anyway no longer ends the wait: it is kept aside and the wait for the GPS goes on, up to the existing limits. A usable GPS position wins over it, whatever the two accuracies (`mv_gps_first`). Same function for the service, the alarm and the map refresh.
- [x] GW2. (0.1.0-beta51; build, unit tests and local replay of four exports, not seen on a phone) Safety net when the GPS still gives nothing: successive precise non-GPS positions that agree on a drive (distance, time and speed) open the continuous GPS and keep the checks close together (`mv_nongps_ride_legs`, `mv_nongps_ride_gap_s`, `mv_nongps_ride_interval_s`). These positions are never stored in the clean trace, shown or sent, and change neither the movement state nor "still since" (R2a: a false place with "3 m" accuracy exists).
- [ ] GW3. Owner tests (checklist.md section 0, gw1 to gw3), after the published beta.
- [x] GW4. (SM-F, 0.1.0-beta54; build and unit tests, not seen on a phone) Was open: GW2 works in the recording service only, not when the alarm records alone (no continuous GPS there). Why Android had a fused position but no recent GPS position to borrow is not known. That last point is STILL not known. Each check without a GPS position now writes one line of facts in the log of the diagnostic export (`GpsFacts`: what each provider answered and how old it was, the age of the last GPS position, satellites, service or alarm, permissions, power saver; no position, distance or speed), so that the next export can tell.

---

# Recording not restarted, wrong "still since", old positions, car taken for a bike (owner, 2026-12-29 on 0.1.0-beta49, branch recording-restart)

Seen on two phones on 2026-12-29: the other phone (a Samsung, Android 17) and the owner's phone (Fairphone, Android 16). New values are Advanced settings with Reset.

- [x] R1. (0.1.0-beta50; build, unit tests, not seen on a phone) After an update of the app the recording service stayed off for 22 hours, until the app was opened: only the alarm recorded, without steps, motion sensor or continuous GPS, so drives were partly missed.
  - [x] R1a. (0.1.0-beta50; build, unit tests, not seen on a phone) Start the service after an app update and after a boot, and from the sync alarm when it is not running, if recording is on and the permissions allow it (location, and location all the time). Never when recording was switched off. Causes `boot`, `app_updated`, `alarm`, all on the quiet notification channel.
  - [x] R1b. (0.1.0-beta50; build, unit tests, not seen on a phone) A refusal by Android is caught and logged; the alarm goes on recording as before. Tries further and further apart, then none until a boot, an update, the app opened or a changed permission (`service_restart_max`, `service_restart_wait_s`).
  - [x] R1c. (0.1.0-beta50; build, unit tests, not seen on a phone) No second cycle at the same time: the alarm that started the service waits for its cycle.
  - [x] R1d. (0.1.0-beta50; build, unit tests, not seen on a phone) The owner is told once when every try was refused (`service_restart_warn`); the notification goes when the service runs again.
  - [x] R1e. (0.1.0-beta50; build, unit tests, not seen on a phone) Wrong comments corrected (BootReceiver, manifest).
- [x] R2. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) "Still for 45 min" for a phone that had travelled 2.8 km.
  - [x] R2a. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) The still time starts again when a usable fix is clearly away from the place (`still_move_m`; a network position needs more, `still_move_net_m`, and a second one that agrees), at the time of the first fix at the new place. A network or fused fix that the acceptance rule refuses never moves it (the replay had a false fused place hundreds of km away, "3 m" accurate).
  - [x] R2b. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) A phone whose last GPS fix shows a walking or driving speed is not published as still.
  - [x] R2c. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) One GPS reading at a vehicle speed followed by a non-GPS fix: the distance covered between the two confirms the ride (`mv_confirm_by_distance`); the alarm also takes the extra fix a probation asks for (`mv_daemon_probation`).
  - [x] R2d. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) Night mode, upload pace, reason time: they follow the corrected time.
- [x] R3. (0.1.0-beta50; build, unit tests, not seen on a phone) An old position given as fresh.
  - [x] R3a. (0.1.0-beta50; build, unit tests, not seen on a phone) A fix is judged by its own time (`mv_fix_max_age_s`): an old one does not end the wait, its speed is not used, and it counts as a check at its own time.
  - [x] R3b. (0.1.0-beta50; build, unit tests, not seen on a phone) Map: a member is "fresh" only when the place, or a real check of it, is recent; otherwise the frog waits. News without a newer place or check does not end the wait.
  - [x] R3c. (0.1.0-beta50; build, unit tests, not seen on a phone) One log line when a bubble opens (state, ages, request written or not), no coordinates, no names.
  - [x] R3d. (0.1.0-beta50; build, unit tests, not seen on a phone) `group check: bad` after each process death: the requests already read are remembered on disk.
- [x] R4. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) Car taken for a bike, twice, right after a vehicle trip.
  - [x] R4a. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) A bike guess that the phone itself saw as a vehicle at least half of the time, and that touches a vehicle trip without a stay, becomes a vehicle whatever its confidence. Never a corrected trip. Stored guesses are made again (RULES 3).
  - [x] R4b. (0.1.0-beta50; build, unit tests and replay of two exports, not seen on a phone) Steps unknown although the counter read 0: a step reading covers every point since the previous reading, not only the last one (`guess_steps_span_s`).
- [x] R6. (0.1.0-beta50; build and unit tests, not seen on a phone) Owner, 2026-12-29: with a large font the window "Export diagnostic backup" did not scroll and its buttons were out of reach. Its text and boxes now scroll, the buttons stay on the screen. Same fix for the phones list and "Open in another app".
- [ ] R5. Owner tests (checklist.md section 0, r1 to r9), on two phones, after the published beta.

---

# Owner feedback on 0.1.0-beta47: map, groups, days (owner, 2026-12-28, branch feedback-beta47, released in 0.1.0-beta48)

Seven remarks after a day with beta47. The ones about vehicle detection and parking are FB7, on their own branch, so that either part can be released alone.

- [x] FB1. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) Map: during an update a "Member pt" with a default icon and "Murena account: not known to this phone" replaced everyone. Cause: "last known position" drew only this phone's own point, without saying whose it is; in a group such a point was named like an unknown member. The map now always draws all known people from the positions already read; an unsigned point is this phone; a point of someone who is not in the group shown is not drawn; a failed reading no longer empties the map.
- [x] FB2. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) Group member in a car: an upload sent the position of the last recording check, although the continuous GPS of the drive had newer points (and a check refused as a duplicate of such a point did not move the position at all). The newest recorded point is now the one sent, with no extra GPS and no extra upload. The bubble no longer gives the time of the news alone when the place shown is older.
- [x] FB3. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) The Parking button is beside the round button at the bottom right; its card never covers the trace timeline.
- [x] FB4. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) Days, places: no cross and no pencil; touch and hold opens "Rename" and "Remove".
- [x] FB5. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) Days, trips: the activity is an icon (a tick when the owner chose it); a tap anywhere on a line opens its menu, touch and hold changes the activity; a one-line hint; the same actions for TalkBack.
- [x] FB6. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) One category "Vehicle" instead of vehicle, car and other vehicle. Old corrections stay stored as they are and are read as "Vehicle"; totals add up. docs/DAYS.md, docs/PHASES.md. Viewer change to mirror: V-FB6 below.
- [x] FB7. (DS1 to DS7 below) Drives detected late or never on 2026-12-28, and wrong parking.
- [ ] FB8. Owner tests (checklist.md section 0, fb1 to fb9).

V-FB6 (hopmap-viewer, not done here): `car` and `other_vehicle` shown and counted as `vehicle` ("Vehicle" / "En véhicule") in the trip titles, the statistics, the GPX names and the colours (`other_vehicle` moves from the grey family to the orange one, whose title becomes "Vehicle"); one entry in its list of activities. The published viewer 0.1.0-beta8 already reads what the phone now sends (`vehicle`).

---

# Start of a drive seen late or never, wrong parking (owner, 2026-12-28 on 0.1.0-beta47, branch drive-start, released in 0.1.0-beta48)

Three drives of one day: one seen a minute late, one two minutes late, one of two minutes never; the parked car stayed where it had been. Item FB7 of the beta47 feedback, on its own branch from main so that it can be released alone. All values are Advanced settings.

- [x] DS1. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) When the extra fix of a probation is itself the first one at a vehicle speed, one more is taken (at most `mv_probation_max`, 2, in a check). Cause of the missed drive: that reading stayed "unconfirmed" and the next check came 90 s later.
- [x] DS2. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) Two checks at a vehicle speed, with a distance between them that agrees, switch at once instead of waiting 60 s more (`mv_two_checks_now`).
- [x] DS3. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) Steps that ended more than 20 s ago (`mv_step_stale_s`), the walk to the car, no longer make the start of the drive a walk.
- [x] DS4. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) Moving without steps, slower than a vehicle speed (a car park), asks for an extra fix (`mv_no_steps_mps`, `mv_no_steps_factor`, `mv_no_steps_min_s`).
- [x] DS5. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) A drive that starts within 100 m of the parked car (`mv_parking_leave_m`) removes the parking, whatever the state believed. GPS lost and found again at the same place no longer cuts a drive in two.
- [x] DS6. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) Parking detection reads a drive from the trace itself when the label missed it (`mv_parking_drive_leg_m`, `mv_parking_drive_steps_100m`); so no parking in the middle of a drive seen late.
- [x] DS7. (0.1.0-beta47-dev1; build, unit tests and replay of four exports, not seen on a phone) Local replay of the owner's exports, before and after (DriveStartReplayLocalTest, skipped without the files).
- [ ] DS8. Owner tests (checklist.md section 0, ds1 to ds6).
- [x] DS9. Owner decision (2026-12-28): the remaining delay stays for now (up to one walking check, 60 s, plus the extra fixes), and the parking distance stays 100 m.
- [ ] DS10. Possible next step, after the owner's tests: one check when the motion sensor fires while walking. It fired close to the start of all three drives of 2026-12-28. Cost: one GPS fix each time, also during ordinary walks; not built or measured.

---

# A still member does not look lost (owner, 2026-12-28, branch still-bubble, released in 0.1.0-beta48)

"35 min ago" next to "Their phone has just sent this" read as a lost member. Wording chosen by the owner: "Still + last check".

- [x] SB1. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) Bubble and phones list of a group member: still, moving, probably still; no age or date of the old position for a still member; problems and older versions unchanged; coarse checks said so. Same late rule as the sentences (StatusSentence). English and French.
- [x] SB2. (0.1.0-beta47-dev1; build and unit tests, not seen on a phone) Ages up to date while the bubble is open; the waiting line no longer repeats or contradicts the text above.
- [x] SB4. (0.1.0-beta48; build and unit tests, not seen on a phone) Together with FB2: a still member shows no age of the place; for anyone else the title, the age and the phones list give the time of the measurement, not of the sending, and the last line says "without a newer place" without repeating a time (BubbleLine).
- [ ] SB3. Owner tests (checklist.md section 0, sb1 to sb5), after a published beta.
# Status icons closer to the top (owner, 2026-12-28, branch header-icons-top)

The same header status-icon style in HopMap, FrogTick and LilyPad Notes: the pill sits 4 dp under the title bar. HopMap is the size reference and keeps its size (pill 34 dp, dots 22 dp, glyphs 16 dp).

- [x] HI1. (released in 0.1.0-beta49; build and unit tests, not seen on a phone) Map: the pill moves from 12 dp to 4 dp; steps chip, status line, "recording off" banner and the free top of the My trace fit move by the same 8 dp.
- [ ] HI2. Owner test (checklist.md section 0, hi1).

---

# Waiting for a member's fresh position (owner, 2026-12-27, branch frog-wait, released in 0.1.0-beta47)

Tapping a group member: the bubble stays open while their phone is awaited (up to about 5 minutes), with a frog hopping between two lily pads; then the icon hops in place or to the new place, and the map shows it if it is out of sight. Built on the watch request (F6): no new request, reading or polling.

- [x] FW1. (0.1.0-beta47, PR #7; build and unit tests, not seen on a phone) A bubble of the app for group members that survives the redraws; closed by a tap elsewhere or its cross; also opened from the phones list (TalkBack).
- [x] FW2. (0.1.0-beta47, PR #7; build and unit tests, not seen on a phone) News = a later position or status time of the member's phone than at the tap. States: already fresh, waiting, answered, refused, asked too often, not asked, no answer (setting, 330 s).
- [x] FW3. (0.1.0-beta47, PR #7; build and unit tests, not seen on a phone) Frog and lily pads drawn by the app; icon hop; camera moves only if the place is hidden; "Remove animations" respected; English and French.
- [ ] FW4. Owner tests on 0.1.0-beta47 (versionCode 46; released 2026-12-27, owner decision, not tried on a phone before) (checklist.md section 0, fw1 to fw8).

---

# Link to the desktop app (owner, 2026-12-27, branch viewer-link, released in 0.1.0-beta46)

The app says to install the desktop app but not where to get it. The owner: give the link to the program and to the GitHub project of hopmap-viewer. The user installs on a computer while reading on the phone.

- [x] DL1. (0.1.0-beta46, PR #6; build and unit tests, not seen on a phone) "Associated device": both addresses (releases page, project) as selectable text, with open, copy and share; Windows and Linux named. English and French. No network request by the app, no new dependency.
- [x] DL2. (0.1.0-beta46, PR #6; build and unit tests, not seen on a phone) The same block from the guided tour (lost phone page) and About; one short mention in the account benefits.
- [ ] DL3. Owner tests on 0.1.0-beta46 (versionCode 45; released 2026-12-27, owner decision, not tried on a phone before) (checklist.md section 0, dl1 to dl4).

---

# Vehicle ends at the first steps (owner's trace of 2026-12-27, branch vehicle-exit-steps, released in 0.1.0-beta45)

After the car stopped, the state stayed "vehicle" for almost 7 minutes of walking: steps were not used to leave the state, and a short pause restarted the 5 minute timer. The walk was then counted in the car trip. No contract change: the stored `movement` of a point stays raw evidence and no stored or uploaded point is rewritten.

- [x] VE1. (0.1.0-beta44-dev1; unit tests, not seen on a phone) Two consecutive checks with walking steps and a walking GPS speed from a good GPS fix end "vehicle" (steps per real second between two step readings; unknown steps change nothing). Settings in Advanced.
- [x] VE2. (0.1.0-beta44-dev1; unit tests, not seen on a phone) While in "vehicle", a pause in a walk no longer restarts the downgrade timer. Without walking steps (red light, jam) the timer works as before; the fast exits keep their own start.
- [x] VE3. (0.1.0-beta44-dev1; unit tests, not seen on a phone) The start of the walk is dated back to the first steps: kept on the phone as a small list of times, applied when the days, the parking and the activity labels are computed.
- [x] VE4. (0.1.0-beta44-dev1; unit tests, not seen on a phone) Parking: the car's place is no longer moved by a brisk walk still labelled "vehicle".
- [x] VE5. (0.1.0-beta44-dev1; unit tests, not seen on a phone) Unit tests (synthetic), local replay of the owner's backup.
- [ ] VE6. Owner tests on 0.1.0-beta45 (versionCode 44; released 2026-12-27, owner decision, not tried on a phone before) (checklist.md section 0, ve1 to ve5).

---

# The trace does not survive a lost phone: texts (owner, 2026-12-27, branch backup-text, released in 0.1.0-beta45)

Checked in the code: `hist/` and `pos.bin` are sealed with a key that only this phone has, and MLS keeps none for its own messages; there is no restore. A paired desktop app reads its own copy (`keystore.sealed.viewer`, `viewer-delta/`, `days/`). A real backup is HB1, still open.

- [x] BT1. Sign-in text and guided tour, English and French; note at decision 17.
- [x] BT2. Test on the texts in both languages.

# Signing out keeps the groups (owner's phone test of beta43, 2026-12-27, branch keep-groups)

Signing out and in again lost the groups for good. Signing out now pauses them; only leaving or deleting gives one up.

- [x] KG1. pond-kit 0.2.1: the groups stay on the phone, encrypted, bound to the server and the account; the same account gets them back, another one neither sees nor touches them.
- [x] KG2. Kept with them: the group on the map, the answer about sharing the position, the looks. The shared position is still deleted at sign-out; if the network prevents it, once the account is back.
- [x] KG3. Recording does not start by itself after a sign-in that brings groups back.
- [x] KG4. Words (English, French), documents, tests.
- [ ] KG5. Tag pond-kit v0.2.1 before the release (after merging).

# Shared groups and account: pond-kit (owner request 2026-12-27, branch shared-groups)

The account and the groups become the code FrogTick already uses (library `pond-kit` 0.2.0), and HopMap's own copies are deleted. Owner decision: groups made with an earlier version are not converted, they are created again. Kept by the update: the Murena sign-in, the trace, the solo MLS state, every setting, the pairing with the desktop viewer. The viewer reads no group: no contract change.

- [x] SG1. pond-kit: "Create an account" in the sign-in window, its page fitted to the width, nothing cut at a large font or in landscape (F7), names of the animals translated. FrogTick stays compatible.
- [x] SG2. Included build of pond-kit (settings.gradle.kts, release.yml at tag v0.2.0); one `Pond` for the app, its account in SecureStore, its timeouts from the settings.
- [x] SG3. Positions, watch requests and status through the library's messages: sender checked, padding, out-of-order guard, cache of what was decrypted. No new timer: a round of the groups rides on the upload slots and on the map's refresh.
- [x] SG4. "Share my position with this group": off until agreed, asked once, a switch on the group's card; switching off, or stopping the recording, takes the shared position away, and tries again until it is done.
- [x] SG5. Several groups: the one shown on the map is chosen on its card.
- [x] SG6. Update: old groups are forgotten once, with one message; this phone's position in them is deleted, with retry; nothing else is deleted on the server.
- [x] SG7. Delete the old code: group screens, account screen, sign-in window, group repository, MLS copies, their strings, layouts and stored entries. An old `hopmap://join` link shows a short message.
- [x] SG8. Tests (update from beta42 data, two phones through an in-memory cloud, screens), minified release checked, docs and guided tour updated. Done in 0.1.0-beta42-dev1; not seen on a phone or against a real server (SG9).
- [x] SG10. Map: the own account is the one the group lists for this phone, so that one's other phone is recognised when the sign-in name is not the user id. Version 0.1.0-beta43.
- [ ] SG9. Owner tests on 0.1.0-beta43 (checklist.md section 0).

---

# In-app invitations never shown to the invited account (found 2026-12-27, released in 0.1.0-beta42)

Nextcloud gives the RECIPIENT's path in shared_with_me (`/<groupId>`, or below the share folder), while findPendingInvites required `/HopMap/`. No contract change.

- [x] IV1. Accept a user share of a folder named by a group id, whose note is an invitation for that same group; encode the mount point; tests with recipient paths (ReceivedInviteTest). 0.1.0-beta41-dev1: build and unit tests OK; not tried on a server or phone.
- [x] IV3. Code review of IV1 (owner decision): hrefs of listed files and every mount segment percent-encoded; the share to join must carry the accepted join secret (or, without note, be owned by the inviter); refused, cancelled, used and left invitations stay hidden; no second join while one runs. 0.1.0-beta42: build and unit tests OK; not tried on a server or phone.
- [ ] IV2. Owner two-phone test on 0.1.0-beta42 (checklist.md section 0, iv1 to iv5). Superseded by SG9 once the shared groups are released.

---

# French version (owner decision 2026-12-26, branch i18n-french; phone and desktop viewer together)

French follows the device language, English otherwise; no in-app language setting (Android's per-app language picker lists en and fr). Logs, export keys, file formats and contract values stay in English. No contract change.

- [x] FR1. Visible words of the code moved into resources, count strings made plurals; dates, numbers and units follow the locale. Done in 0.1.0-beta40-dev1, released in 0.1.0-beta41: build and unit tests OK; not run on a device (FR3).
- [x] FR2. values-fr, locales_config, and a test that fails on a missing French name or different format arguments (I18nTest). Done in 0.1.0-beta40-dev1.
- [ ] FR3. Owner device test in French, on 0.1.0-beta41 (versionCode 40; released 2026-12-26, owner decision) (checklist.md section 0, fr1 to fr5).

---

# PRIORITY 0 - Ride back not recorded after a short stop (beta39 field bug, 2026-12-26, branch after-trip-watch)

Cause (owner's export, no positions copied): the fast downgrade ended the trip after under 2 minutes of standstill, the next check was 900 s away and significant motion never fired on the ride back. Owner decision: do both AT1 and AT2.

- [x] AT1. After-trip watch: after walking/vehicle -> stopped, check every 90 s for 20 minutes (settings); alarm path (SyncScheduler) too; bounded cost when there is no fix; movement seen by a check goes through the probation; Eco: never faster than the mode's vehicle target. Done in 0.1.0-beta39-dev1 (branch after-trip-watch): build and unit tests OK; not run on a device (AT3).
- [x] AT2. Also arm the wake-up motion-detect sensor while stopped, behind the TriggerGate cooldown; nothing changes on a phone without it; log which sensor woke the app. Done in 0.1.0-beta39-dev1 (branch after-trip-watch): build and unit tests OK; not run on a device (AT3).
- [ ] AT3. Owner device test on 0.1.0-beta40 (versionCode 39; released 2026-12-26 without a code review, owner decision; checklist.md section 0, at1 to at5; can be done on beta41, which includes the fix).

---

> **ORDER OF WORK (owner decision, 2026-12-20, via the manager):** 1. BF1, BF2, BF3 (section BF, end of file) in that order. 2. U9 (trace camera does not move on a new point). 3. CR backlog (CR-B14, CR-B15, CR-I3, CR-I4, then the rest). The phases contract (PH-1 to PH-4) unblocks the viewer clean-up: write it after BF. Deploy hold still applies (dev builds only).

# PRIORITY 0 — Field feedback from 3 days of beta use (2026-12-11)

**These items come BEFORE everything else in this file. Group management work is paused until they are done.**
Source: the owner used beta29 for 3 days (Dec 9 to 11, Fairphone 6) and exported `hopmap-backup-1797013716572.json` (3.8 MB). Analysis by the manager, 2026-12-11. Numbers below are from that file. Order of work: F1, F2, F3, F4, F5, F6 (decided by the owner: measure first, then data quality). F7 (sign-in window, added the same day) is small and independent: it can be done any time, ideally right after F2. F8 (no coarse position shown during a refresh, added 2026-12-11) goes right after F2 and shares its acceptance rule. F9 (recording separated from uploading, filtered trace only, added 2026-12-11) is the core of F3 and is done together with it, after F1. F10 (explain why a position is not updated: "probably here, still since 22:30", added 2026-12-11) comes after F9 and F6, because it uses the 5-minute scheduler and the watch request. F11 (motion detection refined with the speed between successive points, added 2026-12-11) comes after F2 and before the final F3/F9 battery numbers, because the movement state sets the sampling rate.

## F1. Make the diagnostic log and the export usable, and measure the battery (IN PROGRESS, agent f1-f7)
- **Goal:** the next export must let us prove where the battery goes and why the phone sleeps overnight. Today it cannot.
- **Evidence:** the exported `diagnosticLog` (last 200,000 characters of `hopmap.log`) is ONE base64-looking line of about 199 KB plus 5 normal lines: a log call with no length limit (probably an exception message that embeds a payload) filled it. `SettingsActivity.kt` exports `takeLast(200_000)` characters; `LogFile.log` has no per-line cap.
- **Tasks**
  - [x] F1-1. Cap every log line (for example 400 characters, with "…[+N chars]") in `LogFile.log`. Find which call wrote the 199 KB line (search for exception messages / response bodies being logged) and stop logging payloads.
  - [x] F1-2. Export the last N lines (for example 3,000) instead of the last N characters.
  - [x] F1-3. Add hourly counters written to the log and to the export: location cycles, GNSS-on minutes, uploads (HTTP requests by kind), alarm wake-ups, time per movement state. Goal: after one normal day we can say "X% of the energy went to GNSS, Y to uploads".
  - F1 done in 0.1.0-beta29-dev8 (branch f1-f7). F1-1: `LogFile.capLine` (setting `log_line_max_chars`, default 400) caps every line; the 199 KB line most probably came from `JSONObject(String(dav.get(...)))` in `SoloSync` (history read): a `JSONException` message embeds the whole text it failed to parse ("Value AAAA... of type java.lang.String cannot be converted to JSONObject"). All `LogFile.log(... ${e.message})` calls in sync/, GroupRepository and Pairing now use `LogFile.brief(e)` (class + 120 characters). F1-2: export = last 3000 lines (setting `export_log_lines`), across `hopmap.log.old` + `hopmap.log`, each line capped again. F1-3: `util/UsageStats.kt`, one log line per hour ("hourly counters over N min: location_cycles=... gnss_on_min=... alarm_wakes=... http=N out=..B in=..B [PUT:pos:3 ...] state_min=walking:10.0,..."), flushed by the first event after the hour (no timer, no wake-up), plus `usageCountersCurrentHour` in the export. Sources: `LocationProvider.getFreshLocation` (cycles: continuous/borrowed/fresh, GNSS window time), `ContinuousGnss` (on/off minutes), `SyncReceiver` (alarm wake-ups), `SecureStore.saveMovementClass` (minutes per state), an OkHttp interceptor on the Murena and WebDAV clients (requests by method + category pos/hist/mls/viewer/ocs/login/dav, request body bytes, response Content-Length bytes; chunked responses count 0 in). Limit: a partial hour is lost if the process is killed.
  - [ ] F1-4. Day-long measurement (owner or manager), commands below. Short sample run on the dev phone: see WHATSNEW / agent report.
  - **Battery measurement commands (F1-4).** Phone connected over USB debugging, then UNPLUG the cable (or use `adb tcpip`/wireless debugging) because charging resets the statistics. Package `io.github.vipemee.hopmap`, `adb` = `C:\sdk_android\platform-tools-latest-windows\platform-tools\adb`.
    1. Start: `adb shell dumpsys batterystats --reset` (clears since-last-charge statistics), `adb shell dumpsys batterystats --enable full-wake-history`, optionally `adb shell dumpsys netstats --reset` is NOT needed (use the UID counters below).
    2. Live normal day (commute, nothing else changed), screen use as usual. Note the start time.
    3. End of day, plug in the cable again, then:
       - `adb shell dumpsys batterystats --charged io.github.vipemee.hopmap > hopmap-batterystats.txt` (per-package section: "Estimated power use (mAh)", CPU time, wakelocks, "Foreground services", "Location" and network totals for the UID)
       - `adb shell dumpsys batterystats --charged --checkin > hopmap-checkin.txt` (machine readable; the `pwi` lines give power per UID, the `wl`/`awl`/`jb` lines wake locks and jobs)
       - `adb shell dumpsys batterystats --charged > hopmap-batterystats-full.txt` (device summary: total mAh used, screen-on time, per-UID ranking, so the HopMap share = its mAh / total mAh)
       - `adb shell dumpsys alarm > hopmap-alarm.txt` then search the file for `io.github.vipemee.hopmap` (alarm count, wakeups, "Top Alarms")
       - `adb shell dumpsys location > hopmap-location.txt` (search for the package: location request history, interval and duration)
       - `adb shell "dumpsys netstats detail" > hopmap-net.txt` and `adb shell pm list packages -U io.github.vipemee.hopmap` (gives the UID to find in the netstats file: bytes sent/received per UID)
       - In the app: Settings > Export > log, then read the hourly `UsageStats` lines and `usageCountersCurrentHour`: GNSS minutes, HTTP requests and bytes, wake-ups, minutes per movement state, to compare with the batterystats numbers.
    4. Compare: HopMap mAh / total mAh (target in F3: under 5%), GNSS minutes against "Location" time, wake-ups against `dumpsys alarm`, bytes against netstats.
- **Done when:** an export contains a readable log with the counters, and we know the main consumer.

## F2. False positions, duplicates and wrong movement state (DONE on branch f2-f8, 0.1.0-beta29-dev9; owner device test pending, see checklist.md)
- **Goal:** the displayed trace never shows a position you did not visit; when the phone has no good fix, the trace shows a gap, not an invented point.
- **Evidence (filtered trace, 1-based numbers as in the viewer)**
  - Points 371 to 377 and 773 to 775 are `network` or `fused` fixes with accuracy exactly 50.0 m, never `gps`. In total 12 filtered points have accuracy exactly 50.0 m, all from network/fused.
  - They are stale cached locations: 371 to 377 repeat the same spot for 25 minutes (11:32 to 11:56) while the user moved, then a 1,058 m jump to the next GPS fix. Points 773, 774, 775 are the SAME fix saved three times in the same second (06:54:53), 3,036 m after point 772 (68 km/h) and 13,447 m before point 776.
  - The phone said "walking" while on a train at about 64 km/h, so it never entered vehicle mode; GPS had no fix in the train.
  - `maxAccuracyM` is 100 m: a 50 m fix passes. Nothing checks speed jumps or duplicate timestamps.
  - 53 filtered points are out of time order (6 to 223 s older than the previous one, 51 of them GPS in vehicle state): the display zigzags and numbering shifts.
- **Design (F2 + F8 share ONE rule):** `location/PositionAcceptance.kt` (pure, unit-tested) decides for every fix whether it may become a displayed / filtered-trace / uploaded point; `location/PositionGate.kt` wraps it with the persisted state (last accepted point, last GPS time, first-seen non-GPS fix) and is called by the foreground service, the daemon (`SyncScheduler`) and the map refresh. Every threshold is a setting (AGENTS.md). The raw trace keeps every fix (a `rejected` property gives the reason); rejected fixes are not added to the filtered trace, not published to history, not queued for upload.
  - Known limit of F2-4: without a log of the 2026-12-10 06:54 ride we cannot say why the state stayed "walking"; the fix targets the visible mechanism (candidate "vehicle" reset by every cycle without GPS speed, so the 60 s upgrade confirmation never completed) by holding the vehicle evidence for a while after the last vehicle-speed fix.
- **Tasks**
  - [x] F2-1. Never accept a `network` or `fused` (non-GPS) fix as a displayed point while the movement state is walking or vehicle, or when the previous accepted point was a GPS fix less than 10 minutes ago. Keep them in the raw trace only. Allowed when stopped and indoors (no GPS) with a fresh, non-repeated fix.
  - [x] F2-2. Reject a fix identical (same coordinates) to a previous non-GPS fix after more than 2 minutes ("stale cache"), and reject duplicates with the same timestamp (replace, never append).
  - [x] F2-3. Plausibility check against the last accepted point: implied speed above `maxSpeedMps` (now 40 m/s) is rejected; a non-GPS fix implying more than about 10 m/s while the state is not vehicle is rejected.
  - [x] F2-4. Fix the state machine so a train is recognised: when GPS speed is available use it; when GPS is lost right after a vehicle-speed fix, stay in vehicle for a short period instead of dropping to walking. Check why the state was "walking" at 06:54 on Dec 10 (log needed, see F1).
  - [x] F2-5. Insert points in time order (sort by timestamp on insert, or drop a fix older than the last accepted one by more than a few seconds).
  - [x] F2-6. Unit tests built from the exact cases above (use the point sequences 371 to 378 and 772 to 776 with coordinates replaced by synthetic ones).
- **Done (agent f2-f8):** replay of the owner's export (local only, counts): filtered points 371-377 and 773-775 all rejected; of 2,708 filtered points 105 rejected (96 non-GPS while walking/vehicle, 7 non-GPS shortly after a GPS fix, 2 stale repeats), 0 GPS points rejected, 6 non-GPS kept (stopped). Raw replay: 1,008 coarse, 1 duplicate GPS rejected. Optional local test `ReplayExportTest` (env `HOPMAP_REPLAY_FILE`, skipped otherwise, prints counts/indexes only). Remaining limit: a ride with no GPS speed at all still cannot be recognised as vehicle (no log of 2026-12-10 06:54).
- **Done when:** replaying the owner's raw trace through the new filter removes points 371 to 377 and 773 to 775 and leaves the GPS points untouched.

## F3. Battery: HopMap is 20 to 60% of the phone's daily consumption
- **Goal:** bring HopMap under about 5% on a normal day, without losing the trace quality.
- **Evidence and hypotheses (to confirm with F1)**
  - Vehicle state lasted 216 minutes on Dec 11 with continuous GNSS, one point every 5 s (median), 2,336 vehicle steps in 3 days.
  - 225 "recording gap" events in 24 h: planned cycles of 19 to 27 s actually took 49 to 131 s.
  - Probable cause: every cycle also uploads (several HTTP requests to Murena: config, position, history, PROPFIND). Not confirmed.
  - Nights are NOT the problem: only 3 measurements in 7 hours overnight.
- **Tasks** (details depend on the F1 measurement)
  - [x] F3-1. (Widened and replaced by F9: do it there.) Decouple recording from uploading in solo mode: record every 5 s if useful, upload at most every 3 to 5 minutes in batches (the existing fixed-schedule logic is the starting point, make it the default in solo mode). For a group that watches live, keep a shorter interval only while someone is watching or in vehicle state.
  - [x] F3-2. Review GNSS usage in vehicle state: duty-cycle or raise the interval (5 s to 10 s) when speed is steady; stop when stationary for a minute.
  - [x] F3-3. Check wake-ups: `setAlarmClock` every 90 to 180 s keeps the device awake and shows an alarm icon; replace it with an inexact or while-idle alarm where possible.
  - [ ] F3-4. Re-measure with F1 counters and `dumpsys batterystats`; target recorded in WHATSNEW.md.
- **Done when:** a day with the same commute shows HopMap well below the owner's current 20 to 60%.

## F4. Trace weight: storage, display, export
- **Goal:** the "My trace" screen opens quickly and the export is small, even after 30 days.
- **Evidence:** 2,708 filtered + 4,764 raw rows in 3 days (about 316 bytes per point); projected for the 30-day retention: about 27,000 filtered and 48,000 raw points; export 3.8 MB for 3 days. A line simplification with 10 m tolerance keeps only 29% of the points (787 of 2,708), with 25 m only 16%. The raw trace also stores 854 coarse fixes of 1 km or worse.
- **Tasks**
  - [x] (f11-f4, dev16; measured 246 s before, 1.8 s cold after, see WHATSNEW) F4-1. Measure the load time of the "My trace" screen with 30 days of data (generate synthetic data) and find the bottleneck (loading, parsing, drawing).
  - [x] (dev16) F4-2. Simplify before display: draw a simplified line (about 10 m tolerance) and show details only when zoomed in; a point count limit per screen.
  - [x] (dev16; paced uploads and the local trace; the unpaced legacy path still uploads every point) F4-3. Thin the stored filtered trace in vehicle state (store a point when it changes direction by more than X degrees or moved more than about 25 m, not every 5 s).
  - [x] (dev16) F4-4. Keep the raw trace for a few days only (default 3 to 7 days, setting) and do not store coarse fixes (accuracy above 100 m) in it, or only count them.
  - [x] (dev16; keys unchanged, see WHATSNEW) F4-5. Make the export lighter: filtered trace simplified by default, raw trace opt-in with a size estimate, compact encoding (shorter keys, rounded coordinates).
- **Done when:** with 30 days of synthetic data the trace screen opens in a time the owner finds fine (target: under 2 seconds) and the default export is under 1 MB for 3 days.

## F5. Long gaps while stopped (point 752 came 440 minutes after point 751)
- **Goal:** the owner can tell "phone sleeping because you were still" from "app stopped working".
- **Evidence:** between 22:30 (Dec 9) and 05:49 (Dec 10) the raw trace has only 3 measurements (and 2 overnight on Dec 10 to 11), although the stopped setting is 15 to 30 minutes. Cause unknown: either the app deliberately sleeps when still (waiting for significant motion), or the OS delayed or dropped the alarms. The log needed to tell is lost (F1).
- **Tasks**
  - [x] F5-1. (dev17) Found from the raw trace of the owner export: cycles ran at 22:30, 03:03, 05:49 (273 and 166 min apart), no deliberate sleep in the code; the service wait runs on the uptime clock and the alarm ignored an overdue service. See the agent plan below and WHATSNEW.
  - [x] (dev17: not deliberate, but the marker is done: "stayed here" from replaced_timestamp, gap_reason, quiet_declared, cycle_skipped) F5-2. If deliberate: record a lightweight "still here" marker (no GPS, no new point) in the trace so the display shows "stayed at this place from 22:30 to 05:49" instead of a hole; show it in the trace screen.
  - [x] (dev17: the sync alarm runs the cycle when the service is overdue; Advanced switch "Wake exactly while stopped") F5-3. If the OS is the cause: add a watchdog and tell the owner the battery-optimisation settings to change.
  - [x] (dev17: Doze worst case documented in WHATSNEW; setting text still reads 15 to 30 min as a target) F5-4. Reconcile the setting text "15 to 30 min when stopped" with what really happens.
- **Agent plan (branch f5-f6-f10, started 2026-12-11), commit group 1:**
  - F5-1 finding (from the owner's export, LOCAL ONLY, counts and times): the raw trace has real GPS cycles at 22:30:03, 03:03:52 and 05:49:53 (UTC, Dec 9 to 10), i.e. 273 and 166 minutes apart while the stopped setting was 15 to 30 minutes. The filtered trace has no point for 03:03 because that fix was a "replaced" fix (same place, so the stored point only got `replaced_timestamp`); that is why the filtered trace shows 440 minutes (22:30 to 05:49) while the phone really ran a cycle in the middle. The event log of that night is lost (the exported events start on Dec 10 17:45 and the log was one 199 KB line, F1). The code shows NO deliberate long sleep: the loop only ever waits `interval` (15 to 30 min) or less. What it does wait on is a coroutine timeout (`withTimeoutOrNull`) that runs on the uptime clock, which stops while the CPU is in deep sleep, and the sync alarm deliberately did nothing while the foreground service was running ("cycle left to it"). Result: Doze stretches the service's 15 to 30 minute wait to hours, and the alarm that should have forced the cycle was ignored. Process death cannot be excluded for part of the night, but is not needed to explain the numbers. Honest limit: no log of the night, so this is the mechanism the code allows and the numbers fit, not a proof.
  - F5-3 (done in code): the alarm now runs the cycle itself when the service is overdue by more than a grace (setting `service_overdue_grace_ms`, default 120 s); the service loop waits in slices against the stored `next_fix_due_ts` (so a cycle run by the alarm is not repeated).
  - F5-2 (declared quiet period and a visible reason): events `quiet_declared` ("stopped, check every a-b min, upload slot N min") when the phone enters stopped, `cycle_skipped` with a reason code when a cycle cannot run (no permission, location off, no fix, recording disabled), a `gap_reason` property on the first point after a gap (codes in WHATSNEW) and the same code in the `recording_gap` event; the trace screen shows "stayed here from T1 to T2" using the existing `replaced_timestamp`.
  - F5-4: setting text and docs say what really happens (inexact while-idle alarm in Doze: at least about 9 minutes between wake-ups, so "15 to 30 min" is a target, not a guarantee; worst case documented in WHATSNEW).

## F6. Brainstorm to settle (no code before the owner decides)
- How Google Maps location sharing and Find My Device work, and what HopMap can copy without Google: sleep fully when still and wake on the significant-motion sensor (already used); reuse fixes other apps requested (partly done); record often but upload rarely; optional wake-up on demand through UnifiedPush (for example ntfy) when a group member opens the map; skip the crowd-sourced Bluetooth finding network.
- Decision needed from the owner after F3: which of these to add, if any.

### F6 design decision (owner, 2026-12-11): "watch request" on Murena only, no extra server, no Google
- **Goal:** high-frequency updates for a group member only while someone is watching, with no battery cost otherwise, using nothing but the Murena Workspace storage (WebDAV, Nextcloud 33).
- **Why not a real push:** a push needs a server that can wake a sleeping phone. Google has one (FCM), we have none. Murena Workspace gives files only; Nextcloud's own push (`notify_push`) is probably not installed on murena.io (an unauthenticated probe: `/push/*` answers 404 like any missing page; not proof). The owner's OVH free hosting (100M, PHP only, scripts cut off after 120 to 165 s, no SSH on the free offer) cannot run ntfy, which is a standalone server program. microG's push path needs a proprietary library: excluded.
- **Design**
  1. A member who opens the map (phone or desktop viewer) writes a tiny encrypted "watch request" file in the shared folder, valid for about 10 minutes (a lease with an expiry time inside the encrypted content).
  2. The watched phone looks for the request during its normal wake-ups with a conditional request (ETag / If-None-Match: a few hundred bytes, no body when nothing changed).
  3. On an active request the phone switches to "watched" mode: a position about every 15 to 30 s until the lease expires or is renewed, then returns to the battery-saving schedule.
  4. Latency of the FIRST answer = time to the phone's next check: about 1 to 2 min while moving, about 5 to 15 min while still (the dial between battery and speed), immediate if the app is already open. Nothing in this design can make the first answer instant.
- **Tasks**
  - [x] (docs/WATCH-REQUEST.md; viewer V-F7 to implement from it) F6-1. Specify the request file (name, location in the group/solo folder layout, encryption with the existing keys, lease and expiry, who may write it, protection against replay and against a non-member writing a request) in the shared contract; mirror in the viewer workplan (V-F7).
  - [x] (dev18, WatchChecker; counted as checks and as watch/status requests in the usage counters) F6-2. Phone: conditional check of the request file inside the existing wake-ups (no new alarm). Count the cost in the F1 counters (requests per hour, bytes).
  - [x] (dev18; banner on the map screen is in the F10 commit) F6-3. Phone: "watched" mode with its own interval and a hard time limit; show it to the owner ("Someone is watching: updating every 20 s until 14:35") and add a switch to refuse watch requests.
  - [x] (dev18, WatchRequestTest 16 tests; battery counters in watched mode are NOT measured on a device) F6-4. Tests: expired lease, replayed old request, request from a non-member, no request (no extra traffic), lease renewal, battery counters in watched and unwatched mode.
  - [x] (dev18: the check rides on the 5 minute slot, 15 min with night mode; owner confirmation still wanted, see decisions) F6-5. Only after F1 and F3 give battery numbers: decide the check interval while stopped (5 to 15 min) with the owner.
- **Agent plan F6 (branch f5-f6-f10, commit group 2):** contract FIRST in `docs/WATCH-REQUEST.md` (done, with F5): solo file `HopMap/solo/<deviceId>/watch.req` sealed with HKDF-SHA256 + AES-256-GCM from the viewer passphrase `P` (no PBKDF2: a renewal every few minutes), group file `<group>/watch/<memberId>.bin` as an MLS message; lease with expiry, strictly increasing `issuedAt` against replay, clock-skew bound, rate limit (hour budget), switch to refuse. Phone: `WatchCheck` hook gets a real implementation (conditional GET, counted as checks), `WatchMode` (lease state, 20 s fixes, exact alarm while watched), answer through `status.sealed` (solo) or the position payload (group). Tests with the in-memory WebDAV (`WatchRequestTest`): expired, replayed, non-member / wrong key, no request (one conditional request, no body), renewal, rate limit, refused. Device test: simulate the request with a crafted file; what needs a second account or the desktop app is listed in the agent report. F6-6 (ntfy) stays out.
  - [ ] F6-6. Optional, LATER, only if an instant first answer is wanted: UnifiedPush with ntfy as distributor (the app talks to a distributor app on the phone, ntfy is the default one and is on F-Droid). The ntfy server needs a small virtual server or the public ntfy.sh (a third party would see which topic is pinged and when, not the content). Before any work: verify the licences of the UnifiedPush connector library and ntfy, and check whether /e/OS ships a distributor. Not planned now.

## F7. Murena sign-in window: layout and buttons (owner feedback, 2026-12-11) (IN PROGRESS after F1, agent f1-f7)
- **Goal:** the sign-in window looks clean and finished: nothing cut off, nothing covering the Murena page, and every button does something useful.
- **What the owner sees (Fairphone 6, Android 16)**
  - Part of the text is cut.
  - The top section (the HopMap header with the "Page from: <host>" line and the buttons) is drawn over the Murena logo of the web page.
  - The "open in a browser" and "cancel" buttons: the owner is not sure they are useful, because "open in a browser" fails anyway when tried.
- **Where:** `auth/LoginFlowActivity.kt`. The whole screen is built in code (about lines 95 to 210: a root layout with padding, a cancel button, continue and "external browser" buttons, the "Page from" label from `login_page_host`, and a `WebView`). There is no XML layout and no handling of system bars. On Android 15 and newer the app is drawn edge to edge, so the header and the page can slide under the status bar or over each other. This is the likely cause, to be confirmed on the device.
- **Tasks**
  - [ ] F7-1. Reproduce on the dev phone with screenshots (`adb shell screencap`), at normal and large font sizes, portrait and landscape. Note exactly which texts are cut and where the header overlaps the page.
  - [x] F7-2. Fix the layout: handle the system-bar insets (padding for the status and navigation bars), keep the header above the `WebView` (not over it), and let long texts wrap or scroll instead of being cut. Prefer an XML layout or a clearly structured one over code-built views.
  - [x] F7-3. Investigate why "open in a browser" fails (see the intent at `Intent.ACTION_VIEW` with `loginUrl`: no browser installed, the flow needs the in-app session, or the login poll breaks when the browser is used). Then decide: fix it, or remove the button. The owner's rule: no dead buttons.
  - [x] F7-4. Review the "cancel" button: keep it only if it clearly stops the flow and returns to the Account screen (it must not leave a half-finished sign-in). Give it a clear label and place it where the owner expects it (top corner or back arrow).
  - [x] F7-5. Check that the "Page from: <host>" line (privacy feature: shows which host is displayed) stays visible and readable after the redesign.
  - [ ] F7-6. Re-run checklist item s1 (sign-out then sign-in) after the change; add screenshots to the agent's report.
  - F7 agent notes (0.1.0-beta29-dev9, branch f1-f7). NOT VERIFIED ON A DEVICE: the dev phone was not connected (adb devices empty) during the work, so F7-1 (screenshots) and F7-6 (sign-in re-run) are still open and the layout fix is built and unit-compiled only. F7-2: new es/layout/activity_login_flow.xml (header row with Cancel and a wrapping title, optional continue button, host line, WebView with weight 1, wrapping status line); ViewCompat.setOnApplyWindowInsetsListener pads the root with the system bars, display cutout and keyboard, so nothing is drawn under the status bar or over the page. F7-3: the Open in browser button is REMOVED: its own click handler told the user to come back to the WebView because the external browser causes state token does not match (see the class comment), and it let the sign-in page leave the host allow-list; no dead buttons. F7-4: Cancel is at the top left (and Back does the same), stops the poll and returns with RESULT_CANCELED; credentials are stored only after the server confirms, so nothing is left half done. F7-5: Page from: <host> is kept, under the header, wrapping, updated on every page start. Texts moved to strings.xml.
- **Done when:** the owner signs in on the Fairphone with nothing cut and nothing overlapping, and every button on the screen works.

## F8. Coarse locations must not be displayed during a refresh (owner feedback, 2026-12-11) (DONE on branch f2-f8, 0.1.0-beta29-dev9; owner device test pending, see checklist.md)
- **Goal:** only the definitive position is shown. While a refresh is in progress and the first fixes are coarse (a very large accuracy circle), the map keeps the older position and replaces it only when a refined fix arrives.
- **What the owner sees:** during a refresh the point jumps to a coarse position with a huge accuracy circle, then jumps again when the good fix arrives.
- **Where:** `ui/MapActivity.kt` around lines 880 to 915 draws each provisional (not yet qualified) fix "like a normal point" with a larger circle, and each new provisional fix replaces the previous one. Qualification is in `location/LocationProvider.kt` (`isQualified`, `keepBest`, `goodAccuracyM` = 20 m, `locationMaxWaitMs` = 5 s). The display rule for the stored/shared position is in `location/PositionPolicy.kt`.
- **Tasks**
  - [x] F8-1. Do not draw provisional fixes at all: during a refresh keep showing the last definitive position (with a small "refreshing…" indication, not a moving point). Replace it only when a qualified fix arrives, or when the wait ends and the best fix is still acceptable under a clear rule.
  - [x] F8-2. Define "coarse": for example accuracy above `goodAccuracyM` (20 m) is provisional; accuracy above about 100 m is never shown, even as a last resort. If the wait ends with no acceptable fix, keep the old position and say so ("no precise position yet, last known: 14:32").
  - [x] F8-3. Check that provisional or coarse fixes are never published to the group or to the solo backup (`pos.bin`): only definitive positions are uploaded. Fix if they are.
  - [ ] F8-4. The same rule in the desktop viewer (see V-F3): never draw a coarse circle as the current position when a more recent but worse fix exists.
  - [x] F8-5. Test with a replayed sequence: coarse fix (8,000 m), coarse fix (500 m), good fix (6 m). Expected display: old position, old position, new position (never the first two).
- **Done (agent f2-f8):** F8-4 (desktop viewer) is for the hopmap-viewer agent, not done here. F8-3 verified: only the final fix was ever uploaded (never provisional ones), and now only accepted fixes reach history, pos.bin, group pos and the offline queue. The map no longer draws the system last-known fix either (it could be coarse): it shows the stored definitive position. "Refreshing..." appears as the title-bar subtitle; when no acceptable fix arrives a toast says "No precise position yet, last known: <time>".
- **Relation to F2:** F2 removes false positions from the stored trace; F8 removes them from what is shown live. Both rely on the same acceptance rule, so do F8 right after F2 and share the code.
- **Done when:** during a refresh on the owner's phone the point never jumps to a coarse position; it only moves once, to the refined one.

## F9. Separate recording from uploading; upload only the clean (filtered) trace (owner, 2026-12-11)
- **Goal:** recording frequency and the update of the Murena account are two independent things. Recording follows movement (as today). The upload to Murena happens on a fixed, rare schedule (default every 5 minutes, so a watch request, see F6, is seen within 5 minutes). Only the cleaned filtered trace leaves the phone; the raw trace stays on the phone for logs and debugging.
- **Owner's reasoning:** 288 uploads a day is acceptable for battery and data if each upload is small, and less shared data is better for privacy.
- **Manager's assessment (to verify by the agent):** the principle is right, with four conditions found in the code and the owner's data.
  1. **The history upload must become incremental first.** `solo/…/hist/YYYY-MM-DD.bin` is one file per day, "rewritten" at each update (comment in `sync/SoloSync.kt` line 32; existing item A0-9: GET plus PUT of the WHOLE day file each time, and a transient GET error can overwrite the day). A position padded to 1,024 bytes is about 1.4 KB once encoded, so a day of about 900 points is more than 1 MB; 288 whole-file rewrites would move hundreds of MB a day. The fix is a new small file per batch (for example `hist/<day>/<HHMM>.bin`), never a rewrite.
  2. **The viewer copy uploads the RAW trace too.** `SoloSync.publishSealedTraceAs` (called by `Pairing.resealViewerIfDue`, default once an hour while a desktop app is paired, `viewerResealIntervalMs` = 3,600,000) seals and uploads one file with BOTH `filtered` and `raw` for the whole 30-day retention. For the owner's 3 days that is about 3.8 MB each hour; for 30 days it would grow to tens of MB an hour. This contradicts "raw stays local" and is a likely big consumer of data and battery whenever a desktop app is paired.
  3. **The 5-minute promise depends on Android's sleep mode (Doze).** While the phone is still, screen off and unplugged, Android defers network and most alarms. The owner's data shows only 3 measurements in 7 hours overnight (see F5). So "at most 5 minutes" is a target when moving or awake; at night it may be longer unless the app uses a privileged alarm (which keeps the device awake and shows an alarm icon: today's `setAlarmClock`, expensive) or the user exempts HopMap from battery optimisation. Measure before promising (F1, F5), and consider a longer night interval (for example 15 minutes after the phone has been still for an hour, configurable).
  4. **"Always every 5 minutes" should not mean "always uploading".** Split it into a cheap CHECK every 5 minutes (a conditional request for the watch request, a few hundred bytes) and an UPLOAD only when there is something new (a new definitive position or points since the last upload). HopMap already skips an unchanged position ("pos.bin not re-published: point not newer than the last published one"); keep that.
- **Tasks**
  - [x] F9-1. Scheduler: one upload scheduler independent of the recording cycles. Default interval 5 minutes (setting 1 to 30 minutes). Reuse and generalise the existing "Upload on a fixed schedule" logic (`UploadPacer`), make it the default in solo mode, and remove the per-cycle upload. Per interval: cheap watch check always; upload only if something new.
  - [x] (phone side, behind setting hist_layout, default 1) F9-2. Incremental history: replace the rewritten day file by small per-batch files (migration: keep reading old day files; viewer and group readers must read both: mirror in the viewer workplan, V-F8). Fix A0-9 at the same time (only a real 404 means "empty", use `If-Match`).
  - [x] F9-3. Upload the filtered trace only. Remove `raw` from every file that leaves the phone (`publishSealedTraceAs`, the account backup `keystore.sealed`, group history). The raw trace stays in the local database and in the opt-in diagnostic export. Add a test that no uploaded envelope contains a `raw` key or non-GPS coarse fixes.
  - [x] (phone side, behind setting viewer_delta_enabled, default OFF) F9-4. Viewer copy: stop re-uploading the whole 30-day trace every hour. Options to evaluate: upload only the new filtered points since the last re-seal as small delta files, or re-seal at most daily, with the filtered trace simplified (see F4). Agree the new file layout with the viewer (V-F8).
  - [x] (f11-f4: the held-back tail now exists with F4-3, paced path) F9-5. Thinned tail rule (with F4-3): the current position file (`pos.bin`) always carries the latest definitive position; the history only receives points that are final (not a pending point that thinning may still drop).
  - [x] (setting, default OFF, PENDING owner decision q1) F9-6. Night mode: after about an hour without movement, lengthen the check interval (default 15 minutes, setting); document honestly in the UI what delay to expect. Decide with the owner after the F1 and F5 measurements.
  - [x] F9-7. Counters (F1): bytes uploaded per day, requests per upload, uploads per day, by kind (position, history, viewer copy, check). Target to confirm with the owner: well under 5 MB a day of upload traffic for a normal day.
- **Agent plan (branch f9-f3, started 2026-12-11), one commit per group, in this order:**
  1. SPEC `docs/UPLOAD-LAYOUT.md` (layout 2 `hist/<day>/<HHMM>-<n>.bin`, create-only, base+delta viewer copy, pos.bin rule, reader merge). Viewer work is listed in its section 7 (the manager mirrors it in the viewer WORKPLAN, V-F8).
  2. F9-1 scheduler (UploadPacer generalised, default ON, 5 min, check hook for F6/F10, upload only if new; group: own shorter live interval, never per cycle).
  3. F9-3 no raw in any uploaded envelope (+ test). FINDING (read-only check of the viewer): `src/decrypt.js traceSets()` requires BOTH `filtered` and `raw` arrays, otherwise throws "Unknown sealed content (no trace)": the viewer does NOT tolerate a missing `raw`. One-line viewer fix needed before the owner installs this phone build.
  4. F9-2/F9-4 phone side behind settings `hist_layout` (default 1) and `viewer_delta_enabled` (default OFF); A0-9 fixed in the layout-1 path and tested.
  5. F9-5 (pos.bin rule in force; held-back tail only when F4-3 thinning exists), F9-6 night mode (default OFF, PENDING owner decision q1), F9-7 counters.
  6. F3-2 GNSS duty-cycle in vehicle state, F3-3 wake-up review, F3-4 short on-device measurement.
- **Agent notes (f9-f3, 0.1.0-beta29-dev12):**
  - Done and unit-tested (JVM): scheduler rules (`UploadSchedule`, 10 tests), no-raw envelopes (`UploadEnvelope`, 5), layout 2 and A0-9 against an in-memory WebDAV (`HistLayoutTest`, 9; note: layout-1 code already had A0-9 handling, now proven by tests, plus a 409 handling), viewer copy plan (4), daily counters (2), GNSS duty cycle (9), alarm policy (3).
  - F9-1 caveat: the setting `fixed_upload_enabled` now defaults to ON, but an install that stored an explicit OFF earlier (the dev phone did) keeps OFF and still uploads per recording cycle: switch it on in Settings. The legacy per-cycle path is kept as that opt-out, not removed.
  - Group mode: the slot rewrites the group position at each slot (as the old fixed schedule did) so "last seen" stays fresh; the shorter slot (default 60 s) applies only in vehicle state. A still phone in solo mode uploads nothing when nothing is new; F10 will announce the status.
  - F9-5: thinning (F4-3) does not exist yet, so no point is held back; the rule is documented in docs/UPLOAD-LAYOUT.md section 4.
  - Viewer: does NOT tolerate a missing `raw` (see item 3 above). It does not read `hist/` at all today.
  - F3-4 short sample on the dev phone (screen off, phone still on a desk, state stopped, 11 minutes each, app dev9 then dev12): upload requests 4 and 4 (one recording cycle each: GET hist day file, PUT hist, PUT pos, PROPFIND hist), because the dev phone had the schedule switch stored OFF, so the new upload path was NOT exercised on the device (the phone locked itself, no way to flip the switch without unlocking). Alarm wake-ups in the process: 5 (dev9) and 6 (dev12), no real difference at rest. What the device DID confirm: the log shows `sync alarm scheduled (... setAndAllowWhileIdle)` only, without `setAlarmClock`, in stopped state. The F3-2 vehicle GPS and F9 slot behaviour are verified only in unit tests; the day-long measurement stays with the owner (d3).
- **Relation to other items:** replaces and widens F3-1. Needed by F6 (the watch check rides on the 5-minute scheduler) and F4-5. Do F1 first, then F9 together with F3.
- **Done when:** on a normal day the phone does at most 288 small uploads (and fewer when nothing changed), no uploaded file contains raw measurements, no file is rewritten whole, and the F1 counters show the data and battery numbers.

## F10. Explain why a position is not updated: "probably here, it is still" (owner, 2026-12-11)
- **Goal:** when someone asks for another user's position and it has not been updated, the answer says why in plain words, and above all "this person is most probably here, because the phone has been still since 22:30" instead of a bare old time.
- **What is knowable (design principle):** only the phone knows why it is quiet, and it can say so only while it can still talk to Murena. So the phone must TELL its status in advance and at the last moment; the viewer must then interpret silence against what the phone announced. Silence alone can never separate "offline", "powered off" and "app killed": say so honestly.
- **Status the phone publishes, inside the already encrypted position payload (Murena never sees it):**
  - movement state (still, walking, vehicle) and since when it has been still;
  - time of the last real fix (exists: `last_fix_ts`) and the quality of that fix;
  - **declared quiet period:** "next news within at most N minutes" (for example 5 while moving or watched, 30 or more while still at night). Silence longer than declared is then an anomaly, not normal sleep;
  - whether location is on and permitted, and a reason code if recording is paused (user switch, permission revoked, location off);
  - battery level and charging (optional, per-group switch, default off for privacy; useful as "last known battery 3%");
  - current mode (normal, watched, night) and app version.
- **Last-gasp and recovery events** (sent when possible): battery low (for example 5%), shutdown, location turned off or permission revoked, app restarted. After a loss of network the phone reports on reconnect "offline from 14:02 to 14:20".
- **What the person asking sees (viewer and phone map)**
  - Still and as announced: "Probably here: still since 22:30. Checked 05:12, next news expected by 05:42."
  - Moving and fresh: "Moving, updated 20 s ago."
  - Overdue (silence longer than declared): "No news since 14:02 (expected every 5 min). Last known: moving at 40 km/h, battery 41%: may be in a tunnel or without network. Do not assume this is the current position." If the last state was "still", the same line says "last known still at this place".
  - Location off or paused (reported by the phone): "Location is switched off on this phone since 09:10."
  - After a watch request (F6): "Request sent at 14:03; the phone checks at the latest every 5 min", then "Answered at 14:06" or "No answer after 10 min", followed by the reasons above.
- **Tasks**
  - [x] (docs/STATUS-REPORT.md; viewer V-F9 to implement from it) F10-1. Specify the status fields and the declared-quiet-period rule in the shared contract (JSON inside the existing encrypted payload, optional fields so old phones and old viewers still work); mirror in the viewer workplan (V-F9).
  - [x] (dev19: StatusPublisher, status.sealed for the paired viewer, hopmap_status in the group position; written only when changed, promise run out, or a watch answer) F10-2. Phone: fill the status from the movement state machine, the location settings and permission, and the battery; publish it with the 5-minute scheduler (F9) and on every state change. A still phone sends one small update that says "still, next news within 30 min" and then stays quiet.
  - [x] (dev19: low battery and OKAY verified on the dev phone with the real system broadcasts via dumpsys battery; shutdown not tested; no_network recovery unit-tested logic only) F10-3. Phone: last-gasp and recovery events (battery low, shutdown broadcast, location off, permission revoked, reconnect after offline period). Test each on the dev phone with the real broadcasts and settings.
  - [x] (phone side, dev19: sentence line on the map screen; viewer V-F9 not done here; wording is a PROPOSAL, q3 pending) F10-4. Phone map and viewer: the sentences above, computed from the status and the age of the last news, with a visible difference between "as announced", "overdue" and "reported problem". Wording reviewed with the owner; never claim more certainty than the data gives.
  - [x] (dev19: one phone-wide switch for the battery, default off, not per group; privacy section 9 of STATUS-REPORT.md) F10-5. Group privacy switch for the status details (battery and mode) and a note in the privacy documentation: what each member can learn about the others.
  - [x] (dev19, StatusReportTest 11 tests) F10-6. Tests with synthetic histories: still overnight (quiet as declared), tunnel (overdue while moving), location switched off (reported), battery death (last gasp then silence), old phone without status (falls back to today's "last seen").
- **Agent plan F10 (branch f5-f6-f10, commit group 3):** contract in `docs/STATUS-REPORT.md` (done, with F5): status object (declared quiet period `declaredMs` and `nextNewsBy`, reason codes `still`, `night_quiet`, `location_off`, `no_network`, `battery_saver`, `permission_missing`, `recording_disabled`, `last_gasp`, watch answer), sealed like the other data, i18n sentence keys (English, wording = PROPOSAL, owner decision q3 pending). Phone: `StatusReport` (pure: build, JSON, sentence), `StatusPublisher` (writes only when the status changed or the promise runs out; rides with slot uploads and the watch answer), last-gasp receivers (battery low, shutdown) and reconnect recovery, in-app sentence on the map screen, switch for the battery detail (default off). Tests with synthetic histories: still overnight, tunnel, location off, battery death, old phone without status.
- **Relation to other items:** F5 (long gaps while still) is the same story seen from the owner's own trace: the "still here" marker there and the status here share one model. F6 supplies the request, F9 the scheduler. Depends on F1 (the declared interval must match what Android really allows at night).
- **Done when:** for each case in the list, the owner (as the asker) sees the matching sentence, and an overnight still phone is shown as "probably here, still since …" and not as a stale position.

## F11. Refine motion detection with the speed between successive points (owner idea, 2026-12-11)
- **Question asked by the owner:** is the association "point to motion" already refined with the velocity between a succession of points? Would it help, and is it cheap for the battery?
- **Answer from the code (manager, 2026-12-11): not yet.**
  - `location/MovementStateMachine.kt` classifies stopped / walking / vehicle from three things only: the phone's own GPS speed reading (`loc.speed`, valid for a limited age), the hardware step counter and the accelerometer flag. Without a fresh GPS speed (network fix, no GPS) it falls back to steps and accelerometer, which says "walking" in a train.
  - The speed implied by the distance and time between two points IS computed, but only in `location/PositionAcceptance.kt` (F2) to reject impossible jumps. It never reaches the movement state.
- **Why it would help**
  - **Trains, tunnels, GPS loss:** when GPS comes back after a gap, the distance between the last accepted fix and the new one divided by the time (for example 13 km in 13 min = 17 m/s) is strong evidence of a vehicle, even though no GPS speed was ever available during the gap. Today the state stays "walking" through the whole ride (seen on Dec 10).
  - **GPS speed noise:** a median over the last few fixes is more robust than one speed reading; a displacement smaller than the accuracy circle is jitter and not movement, so a still phone indoors stops looking like "walking".
  - **Better label for the gap:** the viewer could draw the gap as "vehicle, about 60 km/h average" instead of an unexplained hole (feeds V-F1 and F10).
  - **Battery:** fewer wrong "walking" or "vehicle" states mean fewer needless fast recording cycles.
- **Cost:** negligible. It is arithmetic (a distance and a division) on the last 2 to 5 fixes that are already in memory or in the persisted state. No new sensor, no new wake-up, no extra GPS time. The only cost is a few persisted numbers.
- **Cautions the agent must handle**
  - Speed over a long gap is an AVERAGE, not an instant speed: use it as upgrade evidence only (stopped or walking to vehicle) and to label the gap, with a limit on the time span, and never to downgrade.
  - Use only good GPS fixes for it (accuracy below about 30 m), never rejected or non-GPS fixes; otherwise the F2 filter and the state machine feed each other (circular).
  - Keep the asymmetric hysteresis (fast up, slow down) and the F2-4 vehicle hold.
  - Every threshold is an Advanced setting (AGENTS.md rule), default values confirmed with the owner's data.
- **Tasks**
  - [x] (f11-f4 branch, dev13) F11-1. Keep a short window of the last good GPS fixes (position, time, accuracy) in the persisted movement state; compute the implied speed between consecutive good fixes and a median over the window.
  - [x] (dev13) F11-2. Feed it into `MovementStateMachine.evaluate` as extra evidence: used when no fresh GPS speed exists, and as a cross-check when it exists (ignore displacement inside the accuracy circle).
  - [x] (dev13; optional property `gap_movement` = vehicle or walking on the point after the gap, filtered and raw; viewer mirror V-F10 still to do in the viewer repo) F11-3. After a gap (more than about 2 minutes), classify the gap from the implied average speed and store the class on the point after the gap (for example `gap_movement=vehicle`) in the filtered trace and the raw trace; mirror the optional field in the viewer workplan (V-F10: label the gap).
  - [x] (dev13; ImpliedSpeedTest, 13 tests; local replay done: the Dec 10 train gap is classified vehicle at its first good fix) F11-4. Unit tests with synthetic sequences: train with a GPS gap (13 km in 13 min), a walk (1.4 m/s), a still phone with 8 m jitter and 15 m accuracy, a traffic jam (slow then fast), a bike. Replay the owner's Dec 10 train case locally (counts only, no coordinates in the repo).
  - [ ] (replay counts done and in WHATSNEW; device cost measured over a few hours, see the agent report) F11-5. Measure on the dev phone that the cycle cost does not change (F1 counters), and record the state-change counts before and after on a replayed trace.
- **Relation to other items:** extends F2-4 (train recognised); improves F5 and F10 (explaining gaps); do it after F2 and before F9/F3 numbers are final, because the movement state sets the sampling rate.
- **Done when:** the replayed train ride with GPS loss is classified as vehicle from the first good fix after the gap, a still indoor phone is not "walking", and the F1 counters show no extra cost.

---

# PRIORITY 0b - Bugs found in the beta30 / dev8 logs (owner exports 2026-12-12, analysed by the manager)

Evidence (counts, times and sizes only; no coordinates; local times, UTC+1).

## B1. A damaged history day file on the server blocks all uploads for hours, and the app calls it "no network" (BETA PHONE, beta30)
- **Symptom (owner):** the status says "the phone had no network from 12:26"; the owner lost network at most 15-30 min; the message is still there hours later.
- **Findings:**
  - The server copy of `hist/2026-12-12.bin` is exactly 98,304 bytes (96 KiB) and is cut in the middle of its JSON: all 312 GETs of it in the log return `200 (98304 bytes)`; the hourly counters show 121 GETs = 11.9 MB in one hour, 98,304 bytes each. Parsing fails at character 98,304 ("Unterminated string").
  - Every upload slot fails (`SoloSync: hist/2026-12-12 unreadable`, `hist append conflict (attempt 1/3, 2/3)`, `UploadPacer: solo slot error (queue kept)`). The parse error is treated as a CONFLICT and retried 3 times per slot, each time downloading the whole 98 KB file: about 12 MB per hour wasted, for hours.
  - The position queue grows without limit: 91 queued positions at 13:53, 305 at 18:27, never flushed. `PositionOutbox` logs "flush stopped (network still unavailable?)" for what is a JSON error, so the log lies.
  - The F10 status `no_network` comes from `offlineSince`, set at the first failed slot (about 12:26, during the vehicle period 12:20-12:55, when the owner did lose network) and cleared only by a slot that completes. Because the slots then fail for another reason (damaged file), it is never cleared, although `PUT pos.bin` succeeds (204) every few minutes.
  - How the file got cut is NOT proven: the most likely story is a whole-day-file PUT interrupted by the network loss at 12:26 and left truncated by the server. The A0-9 rule "never overwrite a day file after a GET error" is correct for a network error but leaves no way out for a corrupt file.
- **Tasks**
  - [x] (done 2026-12-12, branch b1-b2-fixes, dev9, JVM tests UploadFailureTest; not seen on a real device) B1-1. Classify failures: only real connection errors (IOException: no route, timeout, reset, DNS) set `offlineSince`; any successful request to the server (including PUT pos.bin or a 304 check) clears it; a parse error of a remote file is its own class `remote_corrupt`, never "no network" and never retried 3 times.
  - [x] (done 2026-12-12, branch b1-b2-fixes, dev9, JVM tests UploadFailureTest; not seen on a real device) B1-2. Repair a corrupt day file without losing data: when a day file fails to parse twice with the same size (or is a strict prefix of valid JSON cut mid-string), MOVE it to `hist/<day>.corrupt-<time>.bin` (nothing destroyed), then rebuild the day file from the local filtered trace plus the queued points (the phone is the source of truth) and continue; log one clear line (class, size, action); a unit test with a truncated file at 98,304 bytes and with an interrupted PUT.
  - [x] (done 2026-12-12, branch b1-b2-fixes, dev9, JVM tests UploadFailureTest; not seen on a real device) B1-3. Make the small-files layout 2 (`hist/<day>/<HHMM>-<n>.bin`, create-only, no GET, never rewrites a growing file; docs/UPLOAD-LAYOUT.md) the DEFAULT for new installs and migrate the current day on update (the viewer does not read hist/, so nothing breaks; readers on the phone handle both layouts). This removes the class of problem (a whole-day file rewritten over a flaky network) and the 258 KB per-cycle rewrite seen on the dev phone (21 MB in 3 hours with the schedule off).
  - [x] (done 2026-12-12, branch b1-b2-fixes, dev9, JVM tests UploadFailureTest; not seen on a real device) B1-4. Backoff after a deterministic failure: 5, 10, 20, 60 minutes, reset on success; never more than one retry per slot; the position queue is flushed independently of the history append (positions and the viewer copy do not depend on the day file); a hard cap on the queue size with oldest points thinned (never silently dropped without a log line).
  - [x] (done 2026-12-12, branch b1-b2-fixes, dev9, JVM tests UploadFailureTest; not seen on a real device) B1-5. Honest status: a new reason code `upload_failing` ("Uploads failing since 12:26: the history file on the server is damaged; repairing" / "...: the server refused") distinct from `no_network`, in docs/STATUS-REPORT.md and the viewer wording; `no_network` only while there really is no connection; the status is recomputed after each slot.
  - [x] (done 2026-12-12, branch b1-b2-fixes, dev9, JVM tests UploadFailureTest; not seen on a real device) B1-6. Fix the misleading log lines (log the exception class: network vs parse vs HTTP status) and add the day-file size to the "hist append" log line.
  - [ ] B1-7. Immediate workaround for the owner (no release needed): in the Murena Files web page, delete (or rename) `HopMap/solo/<id>/hist/2026-12-12.bin`; the next slot treats it as missing and writes the queued positions. Tomorrow's file starts clean.

## B2. "Vehicle" detected while walking, hour-long, and a false parking (DEV PHONE, dev8)
- **Symptom (owner):** vehicle detected instead of walk; the owner corrected the trip to walk.
- **Findings (dev phone, 15:34-17:29, owner walking):**
  - States: walking from 15:34, walking->vehicle 16:03:43, vehicle->walking 16:35:15, walking->vehicle 16:38:11, vehicle->walking 17:15:51 with a `parking_recorded` event (a false parking: the state label changed, there was no drive).
  - The measured speed between consecutive GPS fixes in the "vehicle" hour: median 0.2-1.3 m/s per 10 minutes (walking), 145 of 160 GPS fixes within 30 m accuracy; only 4 consecutive-GPS pairs implied 3 m/s or more in the whole hour (16:05, and three within 12 s at 16:20, all with 12-24 m reported accuracy: GPS jumps, not movement).
  - The upgrade at 16:03:43 follows a minute of poor fixes (accuracy 57-100 m, GPS and fused positions interleaved about 60 m apart, implied speeds 0 to 27 m/s).
  - The return to walking at 16:35:15 is exactly 15 minutes after the last of those spikes (16:20:14): the F2-4 vehicle hold (15 min after the last vehicle-speed reading, applied when a cycle has no GPS speed, which is the case for every fused/network fix) keeps "vehicle" although the speed between good fixes says walking. The same hold explains the long second period (16:38-17:15), re-armed by readings the export cannot show (the phone's own `loc.speed` is not in the trace and the log does not print it).
  - The vehicle threshold is 3 m/s (10.8 km/h), which a GPS jump or a brisk jog exceeds; `loc.speed` is used whatever the fix accuracy or provider.
  - The correction the owner made (mode_user) is stored in the day summaries, which are not part of the diagnostic export: it cannot be seen in the files.
- **Tasks**
  - [x] B2-1. (done 2026-12-12, dev10; unit tests, not seen on a real device) Log the evidence at every movement state change and in the `movement_state` event detail: GPS speed with accuracy and provider, implied speed with the number of pairs, gap speed, hold age, candidate, steps (no coordinates). Without this the next case cannot be diagnosed.
  - [x] B2-2. A GPS speed counts as vehicle evidence only from a fix with accuracy at most 30 m and only when confirmed (two consecutive qualifying fixes, or the implied speed between good fixes agrees); never from fused/network fixes; a single spike never sets the hold.
  - [x] B2-3. The speed between good fixes overrides the hold: when at least 3 good pairs say walking speed for about 2 minutes, the hold ends at once (the hold is for GPS loss, not for contradicted evidence). Review the 15 min default with the owner's data; raise the default vehicle speed threshold (3 m/s today; proposal 4 m/s, a setting) and check the walk/jog/bike separation with the tests of D6.
  - [x] B2-4. Parking needs a real drive, not a state label: the drive's median moving speed at vehicle level (setting), the distance covered, and the trip guess `vehicle` (D6); a trip the owner corrects to a non-vehicle activity REMOVES the parking record derived from it, and a parking is not recorded for a trip whose guess is walk/run/bike.
  - [x] B2-5. (done: local test B2ReplayLocalTest, numbers in the report; the raw trace holds only stored cycles, so silent speedless cycles every 30 s are ASSUMED) Replay on the dev8 export LOCALLY (counts only): the false vehicle periods 16:03-16:35 and 16:38-17:15 and the false parking must disappear; the real vehicle periods of the beta export (12:20-12:55, 13:01-13:11, 13:17-13:33) must still be detected (check the speed between good fixes for them first; report the numbers).
  - [x] B2-6. Include the day summaries in the diagnostic export (a `days` block: dates, trips with mode_guess, confidence, mode_user, distances, durations; no coordinates) so that corrections can be seen in the next export; update the export format note.
  - [ ] B2-7. D6-5 (merge walk/vehicle/walk after the owner corrects the middle trip to walk) stays as planned.

## B3. Smaller observations (no task unless noted)
- Beta phone hour: 28 location cycles, 46 alarm wakes in 59 minutes (stopped 43 min, walking 16 min): the wakes include upload slots and the exact alarms while walking; to review with the F3 numbers once B1 is fixed (retries were part of the load).
- Dev phone with the schedule switch OFF: 153 history requests and 21 MB uploaded in 3 hours (a whole-day file rewritten each cycle): another reason for B1-3 (layout 2) and for making the paced schedule the default for every install, including phones that stored the old switch as OFF (checklist d0b).
- The beta phone's tags `exempted`/`ignored`: battery optimisation is off for HopMap there, good.
- **For the viewer agent (from B1-5, branch b1-b2-fixes):** the status report has a new reason code `upload_failing` (priority right after `no_network`), an optional `detail` field (`corrupt` or `refused`, absent otherwise) and sentence keys `status_upload_failing`, `status_upload_failing_corrupt`, `status_upload_failing_refused` (see docs/STATUS-REPORT.md). Files named `hist/<day>.corrupt-HHMMSS.bin` are the damaged day files the phone moved aside: ignore them. Layout 2 (`hist/<day>/<HHMM>-<n>.bin`) is the default and the migrated layout; the viewer does not read `hist/`.
- **Tasks (manager addition 2026-12-12, battery proxies from the two exports; branch b1-b2-fixes)**
  - [x] (done 2026-12-12, dev11, JVM tests B3Test, not seen on a real device) B3-1. SIGNIFICANT MOTION: the trigger fired 479 times in 4.6 h on the beta phone (about 100 per hour, three times within 40 s) and each firing pulls the next recording cycle forward (20-28 cycles per hour instead of 4-12 while stopped). Find why it is re-armed at once and fires again; add a cooldown setting (default about 3 min between triggers that can advance a cycle), re-arm after the cooldown, count suppressed triggers in UsageStats; a real onset of movement must still get a cycle within the cooldown.
  - [x] (done 2026-12-12, dev11, JVM tests B3Test, not seen on a real device) B3-2. BACKOFF AFTER NETWORK FAILURES: 181 failed pos PUTs and 17 failed GETs in one hour outdoors on the dev phone. Exponential backoff (1, 2, 5, 15 min, a setting; reset on success or on a connectivity-available callback) for upload slots and pos writes after a real connection error, same mechanism as B1-4; a slot without network holds no radio and no wake lock.
  - [x] (done 2026-12-12, dev11, JVM tests B3Test, not seen on a real device) B3-3. FIX WAIT: a cycle waited 12035 ms for a fix (fused, 7042 m accuracy) although locationMaxWaitMs is 5000: find why the cap is not enforced, enforce a hard cap, do not wait for coarse fixes beyond the cap; count wasted GPS-on seconds (coarse results) in UsageStats.
  - [x] (done 2026-12-12, dev11, JVM tests B3Test, not seen on a real device) B3-4. OLD SWITCH: phones that stored the paced upload as OFF (the dev phone: 152 whole-day-file PUTs, 21 MB up and down in one hour) keep the legacy per-cycle upload: migrate them to the paced schedule once on update (logged, the owner can switch it off again, the switch stays visible). Add cheap "wasted" proxies to the hourly counters line (coarse fixes, failed requests).

---
# PRIORITY 0c - movement, parking, gap and upload fixes from the beta32 log (owner approved 2026-12-14)

Source: the owner analysed the beta phone export (one day, about 424 upload requests, two bike rides, a train ride, two car rides). Evidence below is counts, times, speeds, accuracies and states only; no coordinates anywhere (repo, logs, tests, docs). Tests use synthetic data shaped like the findings, or the env-gated local replay test that prints counts and times only. Order of work: MV1 to MV6, one commit group each. Every reference value is an Advanced setting with Reset (AGENTS.md rule). A tick needs a test or replay (and a device check where possible); "not seen on a device" is written in the tick note.

## Findings (owner ground truth in brackets)
- (a) One credible vehicle reading cannot confirm itself (confirmFixes = 2) and the next cycle comes about 250 s later: a bike at 07:46 (5.26 m/s) and a vehicle at 12:29 (6.76 m/s) were labelled stopped/walking.
- (b) A train fix with 90 m accuracy, 37.9 m/s and about 4 km displacement in 290 s was discarded: vehicle evidence needs accuracy <= 30 m.
- (c) 15 minutes with no fix in the train, then the F11 gap-speed upgrade came late and the label order was inverted.
- (d) A speedless fused fix keeps the 15 min vehicle hold AND resets the 300 s downgrade timer: a ride that ended at 08:31 was labelled vehicle until 08:49 (18 min late), an evening ride ending 18:47 until 18:57.
- (e) Parking never fired, three blockers: A) the first stopped point after the ride carries a false F5 gap reason (timer_late / service_overdue) although the stored fixes were dense (< 120 s apart), and the rule returns null for any gap reason between the last vehicle point and the walking point; B) walkWithinS = 600 s but the owner waited 1641 s and 2929 s before walking; C) the parking detection fires once on the state change to walking, on a rejected network fix, and is never retried (the 10 km/h median rule is NOT the blocker: 17.3 and 23.5 km/h).
- (f) A 23-minute hole (12:29:52 to 12:52:48): cycles ran every 64 to 119 s but only coarse or fused fixes arrived (10000 m or 50-98 m accuracy, no speed), all rejected (COARSE / NON_GPS_MOVING); the app fell back on the accelerometer and stayed "walking" with no gap reason (F5 compares cycle times, not fix times).
- (g) Three GPS fixes at 38-39 m/s were REJECT_TELEPORT because maxSpeedMps = 40.
- (h) Upload "412 storm": 251 of 424 requests were conditional PUTs answered 412, about 235 between 18:25 and 18:31: the outbox re-sends one history file per queued position and each tries HHMM-0, -1, -2 ... until a free name (quadratic); 81 of 96 batches held one point; the vehicle hour made 345 requests.
- (i) F5 false gaps in vehicle mode: 36 filtered points flagged although continuous GNSS was dense.
- Replay of the owner's labelled good GPS readings, share passing a speed threshold: at >= 4.0 m/s bike 70 / 95 / 80 %, train 94 %, walking and stopped 0 %; at >= 3.0: 87 / 100 / 80, 97 %, 0 %; at >= 2.5: 96 / 100 / 80, 97 %, 0 %. Highest walking speed seen 1.4 m/s; running has no data (the steps rule protects).

## Tasks
- [x] (done 2026-12-14, dev1; unit tests Mv1Test, local replay numbers in the report; device check noted in the report) MV1. Vehicle detection. Probation: ONE credible reading (GPS, accuracy <= 15 m, speed >= 4 m/s, or >= 2.5 m/s with steps/s < 0.3) asks for ONE extra fix after 10-15 s and upgrades at once if it agrees (cost about 5 s of GNSS per event; setting and Reset; the evidence is logged). Bike threshold 2.5 m/s when two good GPS fixes agree and steps < 0.3/s; 4 m/s otherwise. Vehicle evidence accepted from a fix up to 100 m accuracy when the doppler speed >= 4 m/s AND the displacement >= 5 x the sum of the two accuracies. maxSpeedMps 100 m/s for GPS fixes of <= 30 m accuracy (40 stays for non-GPS). Continuous GNSS is not closed on a station dwell right after a speed above 10 m/s.
- [x] (done 2026-12-14, dev2; unit tests Mv2Test on the two synthetic cycle shapes; device check in the report) MV2. Downgrade lag. A speedless fix FREEZES the downgrade timer instead of resetting it; the latest continuous-GNSS speed is preferred over a fused fix; downgrade delay 120 s instead of 300 s when two good fixes show speed < 0.5 m/s (settings and Reset); unit tests on the 08:31-08:49 and the 18:47-18:57 cycle sequence shapes (synthetic): stopped about 08:38 and about 18:50.
- [x] (done 2026-12-14, dev3; unit tests Mv3Test, local replay: 2 records for the two 14 December rides, 0 before; device not yet) MV3. Parking. F5 gap reasons computed from stored fix times (a gap is not reported when stored fixes are < 120 s apart); walkWithinS 3600 s when the rest point to walking point distance is < 150 m (else 600 s); detection re-run at the first ACCEPTED walking point and at vehicle-to-stopped after 3 min; replay gives 2 parking records for the two owner rides (rest points 08:31 and 18:48 shapes) and none for the false cases; manual marks kept.
- [x] (done 2026-12-14, dev4; unit tests Mv4Test, StatusReport tests; not seen on a device) MV4. GPS loss. New gap reason `no_gps_fix` after 3 consecutive cycles with only coarse or non-GPS fixes; the movement state is "unknown" (not "walking") while no usable fix exists, the status sentence says "no GPS since HH:MM" (status code and sentence in docs/STATUS-REPORT.md and strings; the viewer mirrors later); cycles back off to 3 min while in the no-fix state; DAYS gap flag and reason handling stays contract-compatible (additions documented). Battery estimate stated in the report.
- [x] (done 2026-12-14, dev5; unit tests Mv5Test on an in-memory WebDAV: 20 single files = 210 PUTs of which 190 refused, now 1 batch; not seen on a device) MV5. Upload storm. The outbox is flushed as ONE batch per slot and the next free suffix is remembered (or files are named HHMMSS-n); a 412 on a conditional PUT is not an error: pick the next free name once; tests with 20 queued points expecting 1 to 3 requests, and the 412 cases; counters in the hourly line.
- [x] (done 2026-12-14, dev6; unit tests Mv6Test for the throttle, ring, battery and GNSS texts, hourly line; not seen on a device) MV6. Logging. Battery level and plugged state in the hourly UsageStats line and in the export header; a per-cycle outcome ring (time, provider, accuracy bucket, verdict, state) that outlasts the text log (a day, size-bounded, no coordinates); GNSS status (satellites used/seen, time to first fix) on every GPS timeout; the upload status reason in the export header; the alarm-scheduling noise lines cut (785 of 3000 lines) so the log covers a full day.
- [x] (done 2026-12-15, branch worktree-export-log-10000; one-line default, no test; not seen on a device) MV7. Diagnostic export: default `export_log_lines` raised from 3000 to 10000 (owner request after the 2026-12-15 beta34 review: 3000 lines covered only about 9 hours, the 10:00 drive was missing). Files rotate at 2 MB each (`log_max_bytes`), so 10000 lines are available (about 1 MB of text added to the export). The cycle ring (CycleRing) is unchanged.
- Note for the phases plan (owner's other session): the movement state gains `unknown` (MV4) and vehicle/stopped transitions come earlier (MV1, MV2); see docs/MOVEMENT-0c.md.

---
# PRIORITY 0d - beta34 backup review of 2026-12-15 (owner answers 2026-12-15, manager analysis)

Source: the beta phone export of 2026-12-15 (3 days of raw points, last 3000 log lines from 12:15) and the owner's issues list. Evidence below is counts, times, states and accuracies only (no coordinates). The issue numbers (#N) are stored-trace rows (the log line "TraceStore: load rows" gives the count: 1428 at 14:30, 1793 at 19:49; the viewer copy said filtered=1796); the export is simplified, so rows are matched by time.

## Findings
- (a) VEHICLE HOLD: twice the state stayed `vehicle` after the car stopped (12:34 to 13:12, hold_age 2290 s; 14:27 to 14:52, hold_age 1653 s) because only coarse or non-GPS fixes arrived (471 m to 9960 m, REJECT_COARSE / NON_GPS_MOVING) while the accelerometer already said "no movement for 60 s" and moving=false. Meanwhile 15-30 s cycles each waited 5 s for no fix (13 min of GNSS in one hour, 54 min in the next). Then the quiet checks also got coarse fixes (not stored), so the holes grew to 85, 46 and 63 min (owner points 1328, 1431, 1432). Suspect: MV2 (a speedless fix FREEZES the downgrade timer): check that it does not freeze it forever when no good fix ever arrives.
- (b) FALSE WALKING: `stopped->walking` from a significant-motion trigger plus a coarse or network fix with steps=0 (16:27, 17:57, 19:36); the "walking" points moved 2 m; Days shows a 1h54 "walk" trip of 249 m that is a stay, and a 1h49 "bike" trip (owner set other_vehicle) that is a stay.
- (c) Fused fixes with 3-5 m accuracy report speeds of 69, 80 and 318 m/s; most are rejected, some were stored as `unknown`; the 12-14 trip shows p95 = 132 km/h.
- (d) The status says "checked 20:26, GPS": 20:26:11 is the heartbeat write time; the last real check was a coarse fix at 20:16:10 (next due 20:36) and the last GPS fix 20:09:49. Last seen (20:09:49) and checked therefore disagree.
- (e) Late timers: 134 recording_gap events (median 2.8 x the expected interval, max 280 s); "foreground service overdue by 121-198 s" 50 times, although the battery bucket is exempted: 15-30 s vehicle cycles stretch to 1-3 min.
- (f) "no GPS fix in 5 s" although "satellites used 12-18": the 5 s wait may be too short when many satellites are in use (HYPOTHESIS, not confirmed).
- (g) HTTP 423 (locked) on status.sealed (5 times) and pos.bin (1): concurrent writers; the next write succeeds. Minor.
- (h) The 5 s point grid of the 10:00 drive can be the app's own continuous GNSS or a fix borrowed from another app (navigation): the export does not say which.

## Tasks (owner decisions 2026-12-15: 1A, 2A, 3A, 4A, 5A, 6A)
- [x] (done 2026-12-15, branch worktree-export-log-10000, Mv8Test 9 tests, not seen on a device; code: location/StillStop.kt, MovementStateMachine.forceStopped, hooks in LocationForegroundService and SyncScheduler, 2 Advanced settings mv_still_stop and mv_still_first_cycle; MV2 freeze is not the cause, see below) MV8. (ROOT CAUSE found in the code: once NoGpsFix is active the foreground loop does not feed the state machine at all, so `vehicle` stays for ever; before that a coarse fix is held 15 min by the vehicle hold; MV2 freeze needs a pending downgrade and is limited by the 15 min hold, so it does not freeze for ever) Vehicle hold (decision 1A). Goal: a stopped phone leaves `vehicle` within about 2 minutes even with no good fix. Go `vehicle->stopped` when the still detector reports stillAfterMs (90 s) of stillness and no accepted GPS fix arrived; pause the fast vehicle cycles while only coarse fixes arrive (the "no GPS signal" mode already exists after 3 cycles, make it start from the first coarse cycle in vehicle state when the phone is still); re-read MV2 for the freeze. Tests: replay the two cycle shapes of 2026-12-15 (synthetic: vehicle, last good speed 0, then coarse fixes every 20 s for 40 min, moving=false).
- [x] (done 2026-12-15, branch worktree-export-log-10000, Mv9Test 12 tests, MovementGateTest adapted; not seen on a device; VehicleGate.walkNeedsEvidence + setting mv_walk_needs_evidence, SpeedSource, DayParams.slowTripKmh (setting day_slow_trip_kmh, 0.5 km/h). NOT changed: a trip that spans a flagged data hole stays one trip with its gap by the D1 design (the 98 min "vehicle" trip across the 85 min hole); a decision for the owner is in the report. Without a step counter permission the walk is now found only by GPS speed or the speed between good fixes) False walking (decision 2A). Goal: no `walking` without evidence. Walking needs steps or a GPS speed >= 0.5 m/s from an accurate fix (as the vehicle rule); a significant-motion trigger plus a coarse or non-GPS fix never changes the state. Ignore the speed field of non-GPS fixes everywhere (state, trip statistics, p95). Days: a stay must not become a walk or bike trip (check the trip builder on the 15 December day: 98 min "vehicle" trip across the 85 min hole, 1h54 "walk" of 249 m).
- [x] (done 2026-12-15, branch worktree-export-log-10000, St2Test 10 tests; not seen on a device; code: sync/CheckSource.kt, SecureStore last_check_ts/last_check_src written by the foreground loop and the daemon, StatusReport.lastCheckTs/lastCheckSrc, StatusSentence.checkLabel, WebDavClient.put one retry on 423 (setting mv_lock_retry_s); contract in docs/STATUS-REPORT.md section 2 and 11, field names camelCase like the rest of the status (the viewer reads both spellings); only PUT is retried, putConditional is not) Honest status (decision 3A, contract with the viewer, see hopmap-viewer WORKPLAN V-I4). Goal: the status carries the real last check. Add to the status record `last_check_ts` and `last_check_src` (gps | coarse | none) next to the existing heartbeat time; keep old fields. The phone-side status text must not say "GPS" for a coarse check. Also retry once on HTTP 423 (g).
- [x] (done 2026-12-15, branch worktree-export-log-10000, Ps1Test 5 tests; not seen on a device; location/PointSource.kt, tags in LocationProvider.getFreshLocation and ContinuousGnss, written by buildGeoJson; contract docs/POINT-FIELDS.md section 1) Point source (decision 4A). Goal: each stored and exported point says where it came from. Optional field `src`: own_fresh | own_continuous | borrowed (LocationProvider already knows: "borrowed a fix from another app", "continuous GNSS fix", "fresh fix"). Old data without the field reads as unknown. Mirror in the viewer (V-I5). No battery cost (a byte per point).
- [x] (done 2026-12-15, branch worktree-export-log-10000, Ex1Test 5 tests; not seen on a device; TraceExport.assignRows and stampRawRows, used by SettingsActivity.writeBackupFile; contract docs/POINT-FIELDS.md section 2; the map numbers restart inside a period filter: open question in the report) Row number in the export (decision 5A). Goal: an issue "#N" is found in a backup. Each point in traceFiltered carries `row` (the 1-based stored row, the same number the map and the viewer show); the simplified export keeps the original number. Raw points get `row` only when stored.
- [x] (done 2026-12-15, branch worktree-export-log-10000, commit 80d4ea9) MV7. Export log lines 3000 -> 10000.
- [x] (measured 2026-12-15, findings below, no code changed; the owner decides the options) MV10. Late timers and fix wait (findings e, f). Goal: understand before fixing. Measure with the 10000-line log: why vehicle cycles planned at 15-30 s run every 60-180 s (Handler timers sleeping? setAndAllowWhileIdle every 60 s as the only rescue), and whether extending the 5 s fix wait while "satellites used >= 8" reduces coarse cycles. Report numbers to the manager, no code before the owner decides.
    MV10 findings (2026-12-15, measure only, NO behaviour changed; numbers are counts and seconds from the beta34 backup of 2026-12-15, log lines 12:15 to 20:00, 3000 lines, computed locally; nothing from it is committed):
    - Cycle periods. 131 vehicle cycles planned at 15-30 s (log line "next cycle in N s (state=vehicle)" to the next such line): actual period p50 24 s, p75 59 s, p90 81 s, p95 120 s; 98 cycles (75%) took 45 s or less, 17 took 46-75 s, 10 took 76-130 s, 6 took more than 130 s. So the typical cycle is on time, 25% are stretched; the 1-3 minute cycles are a tail, not the rule. (The 180 s plans are the MV4 no-GPS back-off, correct by design, left out.)
    - Mechanism, from the code. (1) The foreground loop waits in slices of `service_slice_ms` = 60 s with kotlinx `delay`, which runs on the UPTIME clock: in deep sleep it does not advance. (2) The wall-clock alarm (setAlarmClock, exact) wakes the phone at the due time, but `CycleDecision.decide` answers LEAVE_TO_SERVICE until the due time is overdue by `service_overdue_grace_ms` = 120 s: log "alarm: foreground service overdue by 121-198 s" (50 times, the first value cannot be below the grace and the alarm delay adds the rest) and 78 "left to the service" lines. A cycle that runs late by the loop's own sleep therefore waits at least 120 s before the alarm takes over: this fixed grace is what produces the 121-198 s tail. (3) A significant-motion trigger inside the wait is followed by a forced wait up to `motion_cycle_min_interval_ms` = 60 s since the cycle start (a vehicle cycle is planned at 15-30 s): in the 8 vehicle cycles that had a trigger inside the wait the period was 93 s (median) and 212 s (p90), never under 55 s. (4) Part of the 46-75 s cycles is the cycle's own work: the GPS wait (up to 5 s without a fix, 15 s timeout), the 12 s probation delay, the upload slot. (5) Where the continuous GNSS runs, no fix is lost during a stretched cycle: "recording gap 'timer_late' dropped: 29 stored fixes cover the 164 s" (MV3); the cost is a late STATE decision, not a hole in the trace.
    - Options for the owner (not done): a) a grace tied to the planned interval (for example twice the planned delay, at least 30 s, setting) instead of the fixed 120 s, so a late vehicle cycle is taken over after about 45-60 s; b) in the vehicle state skip the 60 s motion debounce (the trigger is a hint that the phone moves, the planned 15-30 s already applies); c) do nothing: the continuous GNSS keeps the trace dense and MV8 now ends a stopped vehicle state without a fix.
    - Fix wait (finding f). 132 fresh-fix cycles: 78 ended with a GPS fix (median 2.1 s, only 7 = 9% needed more than 5 s, 2 more than 8 s) and 54 (41%) ended with a fused or network fix (median 5.0 s: the wait ran out); 56 log lines "no GPS fix in ~5 s", of which 53 carry the satellite count: satellites used median 7 (p10 5, p90 17), 26 of 53 (49%) with 8 or more used. The 5 s window ends 5 s after the START when the best fix so far is coarse (FixWait), so a GPS fix that needs 6-9 s never gets a chance; the 7 late GPS fixes show such fixes exist, about 8% of the GPS fixes. The data cannot say how many of the 26 "8 or more used" cycles would have got a fix in 10 s (first_fix is "-" on all of them). Cost of an extension to 10 s only when 8 or more satellites are used and the state is not stopped: at most 5 s of extra GNSS in about 26 cycles per 8 hours = about 2 minutes. Suggested experiment: switch it on for one day and compare the share of cycles that end without GPS (41% now) before and after.
    - Related: the "continuous GNSS fix ... accuracy=10000 m provider=fused" lines (seen in the 12:30 hole) show that the continuous request also delivers coarse fused fixes in vehicle state; MV8/MV9 now ignore them for the state, but they are the reason a hold can start; asking the continuous request for the GPS provider only is a possible follow-up (to decide with the owner).
- [x] (done 2026-12-15, branch worktree-export-log-10000, Ui1Test; not seen on a device; ActivityStyle.pickerModes) Manual motion type (owner, issues.md APP). Goal: the correction list offers a plain "Vehicle" (the detector's own word) as well as car / other vehicle, so a vehicle trip can be confirmed without choosing a sub-type.
- [x] (done 2026-12-15, branch worktree-export-log-10000, Ui1Test; DayText.tripLabel/statsLabel without "?", tripBold/statsBold; not seen on a device) Motion type display. Goal: no "?" after the motion type; the text is bold when the user changed or validated it, normal when guessed.
- [ ] UI-A3. (code and unit tests done 2026-12-17, branch fixes-1217: TraceDesign gaps/stays/runs, grey dashed gap layer, one marker per stay, two buttons plus taps on the left and right thirds, one info line with source and activity; TraceDesignTest 5 + TraceHopTest 2; NOT seen on a device (no device connected): tick after the owner looks at My trace) Trace screen (owner, issues.md APP). Goal: the in-app trace reuses the viewer's trace design (grey long-dash across data holes, one marker per stay, same colours) and tapping the left or right part of the screen moves the frog back or forth in time, hopping from point to point. Needs a design check with the owner (one level of information, SIMPLE AND CLEAR UX).
- Owner decisions 2026-12-15 on the hopmap agent report (MV10 findings and questions): Q1 = a, Q2 = a, Q3 = a, Q4 = b (split at holes), Q5 = a. Tasks below.
- [x] (done 2026-12-15, branch worktree-export-log-10000, Mv11Test 4 tests; not seen on a device; CycleDecision.graceFor, WatchMode.overdueGraceMs, settings mv_overdue_factor and mv_overdue_min_s) MV11. Late vehicle cycles (Q1 a). Goal: the alarm takes over a late vehicle cycle after about twice the planned interval (at least 30 s), not after the fixed 120 s grace. Setting for the factor and the minimum (Advanced, Reset restores). Keep the 60 s motion debounce. Unit tests on the takeover rule; log line says which grace applied.
- [x] (done 2026-12-15, branch worktree-export-log-10000, Mv12Test 5 tests; not seen on a device; FixWait.effectiveMaxWaitMs, GnssProbe.usedNow, per-cycle log line "fix wait: ..."; settings mv_fixwait_ext, mv_fixwait_ext_s, mv_fixwait_ext_sats; on by default for the one-day experiment) MV12. Fix wait experiment (Q2 a). Goal: extend the fresh-fix wait from 5 s to 10 s only when 8 or more satellites are used and the state is not stopped (setting, default ON for the one-day experiment). Log per cycle: wait used, satellites used, outcome (GPS / coarse), so the owner can compare the share of cycles ending without GPS (41% before) after one day. No change for the stopped state.
- [x] (done 2026-12-15, branch worktree-export-log-10000, Mv13Test 5 tests; not seen on a device; ContinuousGnss.providersFor, setting mv_gnss_gps_only; the continuous request only exists in vehicle state) MV13. Continuous GNSS in vehicle state (Q3 a). Goal: the continuous request in vehicle state asks for the GPS provider only, so the coarse fused fixes (10000 m) no longer arrive; keep the fused provider where the state is not vehicle. Setting to restore the old behaviour. Check ContinuousGnss and the PS1 src values still hold.
- [x] D-SPLIT (done 2026-12-15, branch worktree-export-log-10000, DSplitTest 5 tests, not seen on a device; DayParams.splitGapS, setting day_split_gap_s; the hole stays as a gap-only trip in the stored day, so the gap flag and the "at least" figures stay; the timeline does not draw it, OD-3). Trips across a flagged data hole (Q4 b). Goal: a trip is split at a data hole longer than N minutes (setting, default 20 min), so each part has its own time, distance and mode; the hole stays a "Not recorded" row with its reason (no trip is built across it; the 15 December 98 min vehicle trip over the 85 min hole becomes: trip before the hole, hole, trip after). Update docs/DAYS.md (viewer contract: the day summary simply has more, shorter trips; no field change), the trip builder tests, and note it for the viewer workplan (no viewer code expected).
- [x] EX2 (done 2026-12-15, branch worktree-export-log-10000, Ex2Test 4 tests; not seen on a device; TraceData.numbers and between, MapActivity popup title and find-a-moment lines; in-period rank dropped). Whole-trace point number in the map (Q5 a). Goal: the point popup on the map shows the whole-trace row (the same number as the export `row`, the issues and the viewer), also inside a period filter (where the map restarts at 1). Small UI change; keep the in-filter rank only if it is shown as a second, smaller number or drop it.
- Owner decisions 2026-12-15/16 on the batch 2 report: D-SPLIT keep as built (a, no "Not recorded" row, OD-3 stands); MV12 measure then decide after the one-day experiment (a, compare the share of coarse cycles with the 41% baseline); MV13 test one drive with checklist x13 and decide from the log (a, no fused fallback for now).
- Regression data: the 2026-12-15 backup is private (positions); never commit it. Tests use synthetic traces built from its time/state/accuracy pattern only. Owner point errors to cover: 1760->1765 (walking, motion type; not yet pinned to a time, ask the owner for the times shown by the viewer), 1432, 1431, 1426->1431, 1328.

---
# PRIORITY 0e - fixes from the 2026-12-17 beta35 log (owner approved 2026-12-17)

Source: the beta phone export of 2026-12-17 (19:27 local; log ring 9999 lines from 12-16 16:53; cycle outcomes 12-15..12-17) analysed against the owner's ground truth, plus the 14 December labelled files. Findings are counts, times, speeds and states only; NO coordinates anywhere (repo, logs, tests, docs). Tests use synthetic data shaped like the findings; the local replay tests are env-gated and print counts and times only. Every reference value is an Advanced setting with Reset (AGENTS.md rule). A tick needs a test, a replay or a device check; "not seen on a device" is written in each note. Order: F1 to F8, then UI-A3, one commit group each. Branch fixes-1217 (from 0.1.0-beta35), builds 0.1.0-beta35-devN.

## Findings
- (F1) Steps are 0 on 127 of 127 trace points that carry the field (all walks included) and no read gave a non-zero delta in 3 days, with the permission granted. StepCounter.sampleDelta registers a listener, waits 2 s for ONE event and unregisters, once per cycle. The hub probably counts or reports only while a listener is registered, or a fresh registration returns the cached last value: every delta is 0 and steps are only counted while the Map (live chip) is open. Consequences: D6 labels a 5.9 km/h walk "bike" (steps unknown read as "no steps"), MV1 always uses the bike threshold 2.5 m/s, MV9 has no walk evidence. The day total and the baseline are not in the export.
- (F2) The "shutdown" last gasp saved by GaspReceiver is cleared only by ACTION_BATTERY_OKAY; 138 status writes said reason last_gasp for 27 h after a restart (battery 66-94 %).
- (F3) After "Delete all my trace" (06:48) the server hist/ folder was gone; nothing recreates it: PUT 409 (147), MKCOL 409 (15), 572 points queued, a 0.6-8.9 MB body re-sent on each retry, "PROPFIND HTTP 404" in My trace (4 times), "Job was cancelled" / "m0 was cancelled" logged as errors (21 lines) when the trace or Days screens open.
- (F4) Trip of 13 min walked at p50 5.9 km/h labelled bike 0.45: steps = 0 and p50 >= 4.5 km/h gives bike; a 9.4 m/s single reading (379 m in 94 s) inflated distance (547 m instead of about 200 m) and p95.
- (F5) Vehicle state kept 18 min 43 s after the real stop (hold 900 s refreshed by 2.8 m/s, GPS lost with 2 satellites used); 1 min 40 s to 4 min 20 s late downgrade at a walking stop (needs 2 slow readings and 120 s).
- (F6) 19 min of a car ride (points 144-148) labelled stopped (borrowed fused fixes, fused speed ignored, one pair per cycle); walking at 12:58-13:07 labelled stopped for 6-9 min (zero first-fix doppler with 1.3-1.5 m/s of displacement, next cycle 179 s later).
- (F7) 13 holes of 20 min or more: 5 after cycles that ended coarse after the 5 s wait although 26-28 satellites were used, 5 from stays merged by replaced_timestamp, 2 planned. Vehicle fixes every 35 s instead of 5 s: 16 intervals from the 20 m continuous minimum distance while crawling, 4 at ride start, 4 at GPS loss, 3 from the stationary-jump reject.
- (F8) The log has no evaluation line per cycle: the owner cannot see why a state changed or did not.

## Tasks
- [ ] F1. (code and unit tests done 2026-12-17, branch fixes-1217, 0.1.0-beta35-dev3: StepSensor batched listener, StepEvidence unknown-vs-zero, export stepCounter block and day steps; F1StepsTest 7 tests; NOT seen on a device (no device connected): tick after the owner walks 5 minutes with the app recording and the export shows listenerActive true and a non-zero baseline delta) Steps (urgent). One batched step-counter listener (TYPE_STEP_COUNTER, non-wakeup, maxReportLatency about 600 s, setting) registered by the foreground recording service while recording runs and ACTIVITY_RECOGNITION is granted; flush() at each cycle; per-day total with reboot and baseline handling (StepLedger); steps per trace point from counter deltas; diagnostics log line per read (counter value, event timestamp, time to first event, baseline age); day total and baseline in the export days block and on the Days screen; steps = 0 is UNKNOWN (not "no steps") when no step data exists, in MV1 (bike threshold 2.5 instead of 4 only with proven steps data) and in D6. Battery: a batched hardware counter, low (estimate in the report).
- [x] F2. (done 2026-12-17, branch fixes-1217, GaspPolicy + SecureStore boot count, Dismiss dialog on the warning popup; F2GaspTest 7 tests; the dialog is NOT seen on a device; no TalkBack custom action, the popup is the one touch target) Shutdown warning: store the boot count with the gasp, drop a "shutdown" gasp at the first status publish after a new boot and at service start; a Dismiss action on the warning remembered until the reason changes; migration of a stored stale gasp; tests.
- [x] F3. (done 2026-12-17, branch fixes-1217, F3UploadAfterDeleteTest with the strict in-memory WebDAV; hist/ recreated on 409, PROPFIND 404 = empty trace, cancellation never an error; the whole-queue resend is cured by self-healing inside ONE attempt, no separate per-slot backoff was added; NOT seen on a device) Upload after Delete all my trace: on 409 for MKCOL/PUT create hist/ then the day folder; PROPFIND 404 in My trace = empty server trace, no error text; send once per slot with backoff, not the whole queue per retry; CancellationException never logged or shown as an error; plain message texts; tests on the in-memory WebDAV.
- [x] F4. (done 2026-12-17, branch fixes-1217, ActivityGuess bikeNoStepsMinKmh 8, spike removal in DaySegmenter.tripOf, F4GuessTest 5 tests; the walk shape of p50 5.9 km/h gives walk) Activity guess (D6): no-steps bike branch needs p50 >= 8 km/h (setting, was 4.5); a spike segment (implied over about 100 m/s, or a 9 m/s single reading) is dropped before the percentiles; steps unknown lowers the confidence; replay shape p50 5.9 km/h gives walk.
- [x] F5. (done 2026-12-17, branch fixes-1217, F5VehicleEndsTest 7 tests with the 14 December train and bike shapes rebuilt as synthetic data; B2ReplayLocalTest, MvReplayLocalTest, ReplayLocalTest, ReplayExportTest run unchanged on the 14 and 17 December exports: all pass, false vehicle minutes still 0 and 0; NOT seen on a device) Vehicle ends: hold 300 s, but 900 s only when the last 3 speeds were >= 8 m/s; the hold ends when satellites used <= 4 for 120 s; one slow reading (< 0.5 m/s) plus implied < 2 m/s over 60 s downgrades after 60 s; the train case stays safe (synthetic 14 Dec shapes A, B, C and train as unit tests; existing B2/MV replay tests must not regress).
- [x] F6. (done 2026-12-17, branch fixes-1217, displacement vehicle probation, walking probation, GPS-only borrowed fix of at most 10 s, next cycle within 60 s after a displacement, all in Advanced settings; F6MissedMovesTest 9 tests; NOT seen on a device) Vehicle or walking missed: a displacement rule independent of provider (>= 2.5 m/s average, displacement >= 5x the sum of the two accuracies, over >= 120 s) upgrades to vehicle; a borrowed fused or older than 10 s fix in a cycle is replaced by the app's own fresh GPS fix; walking probation (one extra fix after 12 s when a first fix reads 0.5-2 m/s, or a zero-doppler first fix with displacement); next cycle at most 60 s after a displacement while stopped; thresholds are Advanced settings; the evidence is logged.
- [x] F7. (done 2026-12-17, branch fixes-1217, fix wait 12 s also while stopped, one coarse retry at 60-90 s, vehicle continuous GNSS minimum distance 0 m, stationary jump rule off in vehicle state, GNSS at probation, takeover grace 1.5x with minimum 25 s, stays drawn from replaced_timestamp and runs keep the last fix before a hole (UI-A3); F7HolesTest 4 tests; NOT seen on a device) Holes and car latency: fix wait 12 s when satellites used >= 8 (extends MV12, same settings); a retry 60-90 s after a coarse-only cycle; continuous GNSS minimum distance 0 m in vehicle state (was 20 m); no stationary-jump reject in vehicle state; continuous GNSS starts at the first credible reading; takeover grace 25-45 s in vehicle; stay points drawn from replaced_timestamp; the RDP simplification keeps the last real fix before a hole.
- [x] F8. (done 2026-12-17, branch fixes-1217, EvalLog one line per evaluation with a throttle for steady lines, first upload failure verb and HTTP code, histFolder and gasp in the export deviceState (hist state is in memory: unknown after a restart); F8LoggingTest 3 tests) Logging: one line per movement evaluation (state, candidate, speed@provider, implied with pairs, displacement, probation, timers; rate-limited); per cycle borrowed or own fix, age, fix wait, satellites used; gasp value and boot count; first upload failure time and HTTP code per verb; hist/ existence in the export header; no CancellationException as an error.
- [ ] UI-A3. Trace screen (owner approved building it directly, 2026-12-17): reuse the viewer's trace design (grey long-dash across data holes, one marker per stay, same colours); tapping the left third of the map in trace mode hops the frog to the previous stored point, the right third to the next (middle keeps map gestures); one line of point info (number, date time, accuracy, source, activity); Find a moment kept; two buttons and TalkBack actions as alternative; the "error messages when opening the trace" are fixed under F3. Simple: one level of information.
- [ ] UI-A3b. (code and unit tests done 2026-12-18, branch ui-a3b, 0.1.0-beta36-dev1: TracePond + TraceGeometry pads/arcs, MapActivity pond layers, animal on the pad, hop animation, side taps (half by default), pad taps, trace button on the map; TracePondTest 6 + TraceHopTest 3, whole suite 594 tests green; NOT seen on a device (no device connected): tick after the owner test y7 in checklist.md) Trace screen like the viewer, with the frog hopping (owner feedback 2026-12-17 after installing 0.1.0-beta36: "I still cannot see the trace rendered like in the viewer (pads, colours, dashes...), and I want to see the frog jump pad to pad by tapping left and right."). This is the design check UI-A3 waited for. Branch ui-a3b (from origin/main d263a14), builds 0.1.0-beta36-devN. Goals: (1) My trace draws the viewer's look (hopmap-viewer src/trace-render.mjs `addHopTrace`, design item D3): dashed hop arcs between successive pads (viewer `hopArc`, quadratic bulge 0.28, computed off the main thread), a lily pad per point fading with age (viewer pad colours of the chosen animal), ONE bigger pad per stay, arcs coloured by activity with the shared U3 palette (ActivityStyle = viewer activity-style.mjs), the grey long dash across data holes kept (TraceDesign); (2) the user's animal (My icon, frog by default) sits on the selected pad instead of the default pin; (3) a tap on the left half of the map hops the animal back one pad, the right half forward, with a short hop animation along the arc; the camera follows when the pad is off-screen; a tap on a pad hops there; taps on markers and info windows and pan/zoom gestures are not hops; the buttons, the seek bar, Find a moment and the one info line (number, date time, accuracy, source, activity) stay; (4) find and fix why the owner "cannot see" it (entry point, mode, short traces); (5) unit tests for the pure parts (arc geometry, pads and stays, prev/next over pads with gaps and stays); dev APK, checked on the dev phone with screenshots when connected; owner test in checklist.md.
  - Owner decisions on UI-A3b (2026-12-18): 1A side taps = halves of the map (kept, default 50 %); 2A still or unknown hops are grey, the palette's Other (kept); 3A My trace opens ZOOMED ON THE LATEST DAY, the whole period stays reachable by zooming out (TODO in dev-cr-ui, below); 4A the old blue line stays gone in trace mode (kept).
  - [x] UI-A3b-3A. (done 2026-12-18, dev-cr-ui 0.1.0-beta36-dev2, TracePondTest 7; SEEN on the dev phone: opens on the latest day, hops left/right and pad tap work, screenshots in the manager job folder dev2/) My trace opens on the latest day: the camera frames the pads of the last local day that has points (pure TracePond.latestDayBounds, unit test), with the existing minimum width; zoom out or the slider still reach the whole period; a Days period (D3) keeps framing the whole period asked for.
  - Owner decisions 2026-12-18 (second round): 8B My trace opens on the LAST HOURS OF MOVEMENT (the last stretch of moving pads up to the last move, plus the final stay pad), not on a latest day that is one long stay; 9A a pad hidden behind the info panel or the bottom buttons counts as off-screen (hops, slider, pad taps pan the map so the animal shows above the panel); 10A the log flood "SoloSync: undecryptable hist/... (local cache used)" when My trace opens is investigated and fixed (cause, or one summary line per refresh).
  - [ ] UI-A3b-8B. (code done 2026-12-18, 0.1.0-beta36-dev3, TracePond.lastMovementRange, setting trace_open_hours 3 h, TracePondTest; installed on the dev phone, NOT seen: the phone was PIN-locked) Open on the last movement: pure window (TracePond), threshold an Advanced setting, unit test.
  - [ ] UI-A3b-9A. (code done 2026-12-18, dev3, TraceHop.padSeen and centreToReveal, the opening frame and every hop, slider move and pad tap; TraceHopTest; NOT seen on a device yet) Panel-aware visibility: map padding or visible region minus the panel and the buttons, for hops, slider moves and pad taps.
  - [x] UI-A3b-10A. (done 2026-12-18, dev3: root cause = solo/<memberId>/hist/ holds only this phone's own MLS messages and an MLS sender cannot decrypt its own messages, so readTrace downloaded every upload file and logged one line per point for nothing; now off by default (setting hist_read_on_open), one summary line when on, immutable unreadable files not fetched again; the absence of the flood on the device is still to be confirmed at the next trace opening) Log flood of undecryptable hist points when the trace opens: root cause, fix, data loss check.
  - [x] UI-A3b-11. (owner y7 feedback on dev3, 2026-12-18: "after a few jumps the frog came back to its initial position") The selected pad and the camera survive every refresh in trace mode (pos.bin poll, new local point, trace reload): the selection is kept by point timestamp, not by index; only a user already on the newest pad follows a new newest pad. Check whether the ~21 s pos.bin GET is needed in trace mode (pause it if not). Cosmetic: after a hop that pans, the frog lands in the middle of the free area above the panel, not at the screen edge. Unit test for the selection rule; dev4 on the dev phone. Done in dev4/dev5: the poll redraws only a changed trace and keeps the pad by time (TraceHop.keepSelection), the camera is framed once per opening, in My trace the poll skips the sync (no pos.bin GET); a pan centres the pad via TraceHop.centreForPad (dev5 fixes the dp scale). Verified on RF8M31TTWCK: 3 left hops, 95 s of polls, the frog stays on #167.

---

# PRIORITY 0f - Code review CR (review 2026-12-17 on p1-phases-on-device, re-checked on main 0.1.0-beta36 d263a14 on 2026-12-18)

Branch `cr-fixes-main` (from origin/main). Dev builds only (deploy hold). Owner decisions 2A and 3A below.

Owner decisions 2026-12-18 (manager): q14 = A (unpair does NOT delete `hist/`); 6A = ONE integrated dev build: branch `dev-cr-ui` = origin/main + cr-fixes-main + ui-a3b (real merges), 0.1.0-beta36-dev2, on the dev phone only (deploy hold).

## CR status on main beta36 (re-check 2026-12-18, before any fix)
- CR-B1 still present (`store/TraceStore.kt:185-197`, `onOpen` replaces the "dk" row when the unwrap fails).
- CR-B2 still present (`TraceStore.clearTraces` :455 keeps `pending`; `SecureStore.clearOwnTrace` :618). F3 of beta36 fixed the server side of "upload after delete" (hist/ recreated on 409), not the queue.
- CR-B3 partly fixed on main (0ec1054, F3: a 404 on the `hist/` listing is now an empty list, `sync/SoloSync.kt:597`); a network error still throws, local data is wiped anyway, no retry flag.
- CR-S1 still present (`ui/SettingsActivity.kt:497`, `SecureStore.clearOwnTrace` deletes only `*.gpx`).
- CR-B16 still present (`pairing/Pairing.kt:302-315`).
- CR-B5 still present (`mls/MlsKmpEngine.kt:41-53`, `auth/SecureStore.kt:221-229`, `273-281`).
- CR-B4 shutdown half fixed on main (0ec1054, F2 GaspPolicy: the gasp carries its boot); still present: `battery_low` is cleared only by `ACTION_BATTERY_OKAY` (`sync/GaspPolicy.kt` keeps any non-shutdown gasp).
- CR-B9 still present (`sync/SyncScheduler.kt:55` safety net then `:514-515`, due slot -> now + 1 s).
- CR-B10 still present (`sync/SyncScheduler.kt:132-138`).

## CR work order (branch `cr-fixes-main`)
1. [x] (2026-12-18, cr-fixes-main) Contract 3A in `docs/UPLOAD-LAYOUT.md` section 5.1 and `docs/PAIRING-V2.md` section 9 (sealed unpair marker, empty base on delete-all, delta reset, viewer drops its delta cache). Pushed first so the viewer agent can implement in parallel.
2. [x] (beta36-dev1, cr-fixes-main) CR-B1 (TraceStore never overwrites a wrapped data key).
3. [x] (beta36-dev1, cr-fixes-main) CR-B2 (delete-all clears the upload queue, the held-back point and the gate state).
4. [x] (beta36-dev1, cr-fixes-main) CR-B3 (delete-all server steps one by one, "server deletion pending" retried by the slot).
5. [x] (beta36-dev1, cr-fixes-main) CR-S1 (plaintext exports deleted).
6. [x] (beta36-dev1, cr-fixes-main; no flag needed: both forms are harmless to the current viewer, see UPLOAD-LAYOUT 5.1) CR-B16 + phone side of 3A (unpair marker, empty base on delete-all, reset of the viewer copy values).
7. [x] (beta36-dev1, cr-fixes-main) CR-B5, CR-B4 (battery_low half), CR-B9, CR-B10 (partial wake lock, new WAKE_LOCK permission).
- Owner items (to copy into checklist.md, which is not tracked and lives only in the main checkout): **q14** (ANSWERED 2026-12-18: A, unpair keeps `hist/`; docs UPLOAD-LAYOUT 5.1 item 4 and PAIRING-V2 section 9 updated; the code already keeps it) Should unpair also delete `hist/` (the phone's own encrypted history on Murena)? A: no, unpair only ends the desktop pairing (current code; the doc then drops `hist/` from unpair). B: yes, unpair deletes `hist/` too (the phone keeps its local trace; the Murena backup of the history is lost). C: ask at each unpair with a checkbox. **d6** (deploy day, after the viewer has the 3A rules) on the dev phone: unpair, check the desktop forgets the phone; pair again, Delete all my trace, check the desktop keeps the pairing and shows an empty trace.

## CR. Code review (2026-12-17): bugs, improvements, clean-ups
Scope: `android/` (Kotlin, Gradle, manifest), `server/`, `docker/`, `viewer/`, on branch `p1-phases-on-device`. Read-only review: nothing was changed. Every item below is NOT yet in this WORKPLAN (when an item touches an existing one, its id is given). Suggested priority: CR-B1, CR-B2, CR-B3, CR-S1 and CR-B4 first (data loss and privacy), then CR-B5 and CR-B9, then the rest. All of them can be fixed and unit-tested without a new APK on the beta phone (deploy hold).

### CR-B. Bugs
- [x] (beta36-dev1, cr-fixes-main, DataKeyPolicy, CrB1DataKeyTest; not seen on a device) **CR-B1** (severity high, confirmed) The whole local trace can be lost for good if the Keystore fails once. In `store/TraceStore.kt:185-197` (`onOpen`), when the stored data key ("dk" row) exists but cannot be unwrapped (`ksDecryptBytes` returns null on ANY exception, line 205-209), the code makes a NEW data key and writes it over the old one (`CONFLICT_REPLACE`). Every existing row (filtered, raw, days, places, parking, queue) is then encrypted with a key that no longer exists: the trace looks empty and cannot be recovered, even if the Keystore works again at the next start. Scenario: one transient Keystore error at process start (seen on some phones). Fix: create a key ONLY when no "dk" row exists; when a stored key cannot be unwrapped, throw (do not open the store, retry later) and never overwrite the wrapped key; add a unit test for this path.
- [x] (beta36-dev1, cr-fixes-main, OwnTraceWipe, CrB2WipeTest; an in-flight cycle may still save a gate state it loaded before the wipe) **CR-B2** (severity high, confirmed) "Delete all my trace" does not empty the upload queue, so deleted points are uploaded again. `SecureStore.clearOwnTrace` (`auth/SecureStore.kt:599-609`) calls `TraceStore.clearTraces` (`store/TraceStore.kt:455-470`), which deletes trace, days, steps, places and parking but NOT the `pending` table. The next upload slot sees `queuedPoints` (`sync/UploadPacer.kt:119`) and writes them to a new `hist/` on Murena. The held-back thinning point (`TraceRecorder`), the F2 gate state (last accepted coordinates) and the F11 implied-speed window also keep coordinates. Fix: clear the queue, the held-back point and the persisted location states in the same call; add a test.
- [x] (beta36-dev1, cr-fixes-main, ServerWipe + server_wipe_pending retried by the slot, CrB3ServerWipeTest) **CR-B3** (severity medium, confirmed) "Delete all my trace" stops halfway on the server and still wipes the phone. In `sync/SoloSync.kt:585-600` (`deleteAllServerSide`) the `dav.list("$root/hist")` call (line 592) is not protected: a 404 (no `hist/` folder) or any network error throws, so `viewer-delta/`, `days/` and `parking.sealed` are never deleted. The caller (`ui/SettingsActivity.kt:545-552`) then shows "deletion failed" but deletes the local trace anyway, so nothing can be retried from the phone. Fix: wrap each step, delete `hist/` with one DELETE of the folder, report what is left, and keep a "server deletion pending" flag that the next slot retries.
- [x] (shutdown half: beta36 F2; battery_low half: beta36-dev1, GaspPolicy.batteryRecovered, CrB4BatteryGaspTest) **CR-B4** (severity medium, confirmed) After a normal phone restart the status says "the phone was shutting down" for ever. `sync/GaspReceiver.kt:25-34` stores the gasp `shutdown` (or `battery_low`) and only `ACTION_BATTERY_OKAY` clears it. Nothing clears `shutdown` after the reboot, and `BATTERY_OKAY` is missed when the service is not running (the receiver is registered only by the service, `location/LocationForegroundService.kt:131-135`). `last_gasp` has the highest priority (`sync/StatusReport.kt:28`), so every later status (viewer and group members) reports it. Fix: clear the gasp at the first cycle after boot (BootReceiver or the first accepted fix), and clear `battery_low` when the current battery level (already read in `StatusPublisher.battery`) is above the threshold.
- [x] (beta36-dev1, cr-fixes-main, MlsStateNotSavedException, CrB5PersistTest; decrypt stays lenient) **CR-B5** (severity medium, confirmed) A failed save of the MLS state is ignored, so a restart can reuse an AES-GCM key and nonce. `MlsKmpEngine.persist` (`mls/MlsKmpEngine.kt:41-53`) logs and swallows any error, and `encryptApplicationMessage` (line 154-160) returns the ciphertext anyway. `saveSoloMlsState` / `saveMlsStateFor` (`auth/SecureStore.kt:221-229`, `273-281`) catch exceptions and ignore the `commit()` result (false on disk error). After a restart the engine resumes at an older sender generation and encrypts new positions with an already used key/nonce. Fix: make the persister return or throw on failure (check `commit()`), and make `encryptApplicationMessage` throw when the state was not saved (no ciphertext leaves). Related: A0-3 (done) did not cover the failure path.
- [ ] **CR-B6** (severity medium, confirmed; only with `viewer_delta_enabled` ON) The viewer delta files miss points. A delta carries only points with a timestamp strictly after `viewer_covered_iso` (`sync/SoloSync.kt:546-553`, `sync/UploadEnvelope.kt:39-50`). `covered` includes the displayed current position (`Pairing.kt:373-377`). Points stored later with an OLDER timestamp are never sent: the vehicle point held back by thinning (F4-3), fixes drained from continuous GNSS, `ACCEPT_OLDER` fixes. The viewer shows holes until the next daily base. Fix: choose the delta content by insertion (row id or a "sent to viewer" mark), not by timestamp; or compute `covered` from the stored filtered trace only, without the current position.
- [x] (beta36-dev1: Pairing.confirm resets the viewer copy state, baseId 0 asks a BASE at the next slot; no dedicated test) **CR-B7** (severity medium, confirmed; deltas ON) Re-pairing a desktop with deltas ON leaves the viewer up to 24 h behind. `Pairing.confirm` (`pairing/Pairing.kt:271-285`) writes a base WITHOUT `baseId` and sets `viewer_resealed_at = now`, but keeps the old `viewer_base_id` and `viewer_delta_seq`. `ViewerCopyPlan.next` then writes deltas under the old baseId, which the viewer ignores (base has no baseId), and the next base comes only after `viewer_base_interval_ms` (24 h). Fix: in `confirm`, go through the same BASE step as `resealViewerIfDue` (new baseId, seq 0, purge old deltas), or reset `viewer_base_id` to 0.
- [x] (dev11, putViewerDelta + ViewerDeltaNameTest; setting viewer_delta_max_skips) **CR-B8** (severity low, plausible; deltas ON) A delta number can stay blocked until the next base. If the process dies after the delta PUT succeeded but before `saveViewerDeltaSeq` (an `apply()`, `pairing/Pairing.kt:374-378`), the next try uses the same name with `If-None-Match: *` and gets 412 (`sync/SoloSync.kt:557-563`); the 412 is only logged, so every later delta fails the same way. Fix: on 412 increment `seq` and retry (names are free to skip, the contract tolerates gaps).
- [x] (beta36-dev1, UploadPacer.alarmSlotTime, CrB9SlotAlarmTest) **CR-B9** (severity medium, confirmed) Every upload slot costs one extra alarm wake-up. At the start of the receiver (`sync/SyncScheduler.kt:55`) the safety-net `enqueue` runs while the slot is still due: `UploadPacer.nextSlot` returns the past slot time (`sync/UploadPacer.kt:67-75`), so `firstTrigger` becomes `now + 1 s` (`SyncScheduler.kt:505-506`). The slot itself takes several seconds, so a second alarm fires 1 s later (exact `setAlarmClock` while walking or in a vehicle; in Doze it uses up the while-idle quota and can push the next real alarm by about 9 minutes). This fits the "46 alarm wakes in 59 minutes" of B3. Fix: in the safety net, ignore a slot time that is already due (use the next slot after now), or store the next slot time before calling `enqueue`. Check in the log: "sync alarm scheduled (in 1 s".
- [x] (beta36-dev1, partial wake lock with hard limit, setting cycle_wakelock_s 120 s; not unit-tested, needs a device check) **CR-B10** (severity medium, plausible) The alarm cycle can be frozen or put to sleep in the middle of an upload. `SyncReceiver` calls `pendingResult.finish()` after 25 s (`sync/SyncScheduler.kt:135-138`, `loadReceiverWorkTimeoutMs`) while the cycle continues on IO. Without a foreground service, the process then has no wake lock and is "cached": the CPU can sleep and Android 14 can freeze the process. A slot (engine init up to 20 s, fix up to 15 s, several 20 s HTTP timeouts) often runs longer than 25 s. Result: requests time out, are counted as "no network" (NetBackoff) and the queue waits. Fix: run the cycle in a short JobScheduler job or hold a partial wake lock with a hard timeout until the cycle ends (see A0-1 fix 2, which was only partly done).
- [x] **CR-B11** (severity medium, plausible, group mode) Relayed MLS messages that cannot be applied are downloaded again at every sync, for ever. In `sync/GroupSync.kt:320-331` a file of `mls/` is marked as done (its ETag stored) only when `processRelayedMessage` succeeds. Welcome files (`w-*.bin`, written next to the commits, `mls/GroupRepository.kt:636-637`), the admin's own commits and commits older than a member's join never apply, so each member GETs them at every slot and every map poll (20 s). Nothing ever deletes old files in `mls/`. Fix: skip `w-*` files for members, store the ETag also after a definitive failure (logged once), and purge `mls/` files older than the retention. COVERED 2026-12-27 by pond-kit: every file of `mls/` is read once, also when it can never apply (`GroupState.applied` in `Groups.kt`); tested in the library (GroupsTest).
- [x] **CR-B12** (severity medium, plausible, group mode) The admin moves to the new epoch before the commit is published. `engine.addMember` / `removeMember` commit and persist the new epoch (`mls/MlsKmpEngine.kt:105-134`), then `mls/GroupRepository.kt:632-637` and `666-668` PUT the Welcome and the commit. If a PUT fails (network), the admin stays alone in epoch N+1 with no retry: the other members can no longer read the admin's positions. Fix: keep the pending commit and retry its upload until it succeeds (persist a "commit to publish" record), or publish before merging if mls-kmp allows it. Related to A0-3. COVERED 2026-12-27 by pond-kit: the commit, the welcome and the new config wait in an outbox stored with the new keys, sent in order and tried again at each round (`GroupState.outbox`, "unsent" on the screen); tested in the library (GroupsTest).
- [x] (dev11, LogFile.logBlock + LogBlockTest; setting log_block_max_chars) **CR-B13** (severity low, confirmed) Crash and ANR traces are cut to 400 characters. `LogFile.log` flattens and caps every line (`util/LogFile.kt:53-58`, `93`, default `log_line_max_chars` 400), and the crash handler (`HopMapApp.kt:30`), the init error (`HopMapApp.kt:167`) and the ANR main-thread dump (`HopMapApp.kt:202`, built to 4,000 characters) all go through it. Most of each stack is lost, which defeats F1 for crashes. Fix: a `LogFile.logBlock` that writes multi-line text with its own larger cap.
- [x] (dev7, clearGapReason after the F2 verdict in both cycles; not unit tested: SecureStore needs a device, not seen on a device) **CR-B14** (severity low, confirmed) The gap reason is lost when the first fix after a gap is rejected. `SecureStore.takeGapReason` (`auth/SecureStore.kt:1080-1084`) reads AND clears the reason before the F2 check (`location/LocationForegroundService.kt:291` then `302`; `sync/SyncScheduler.kt:357` then `361`). A rejected fix keeps it in the raw trace only, so the next filtered point (what Days and the viewer read) has no `gap_reason`. Fix: peek first, clear only when the fix is accepted.
- [x] (dev7, histEntryDayOf + HistEntryDayTest; not seen on a device) **CR-B15** (severity low, confirmed) The group history purge never deletes anything. `sync/GroupSync.kt:358-368`: a folder href ends with "/", so `substringAfterLast('/')` gives "" and the day never parses. `SoloSync.purgeRetention` does it right (`trimEnd('/')`). Only old groups or the `includeHistory` repair path have a group `hist/`. Fix: `e.href.trimEnd('/').substringAfterLast('/')`, reuse `histPurgeDayOf`.
- [x] (beta36-dev1: marker, viewer-delta/ deleted, values reset; hist/ kept pending the owner question in checklist.md) **CR-B16** (severity low, confirmed) Unpair does not follow the contract. `docs/UPLOAD-LAYOUT.md` section 5 says unpair deletes the base, `viewer-delta/` and `hist/`; `Pairing.unpair` (`pairing/Pairing.kt:302-315`) deletes the base, `days/`, parking and status only, and does not reset `viewer_base_id`, `viewer_delta_seq`, `viewer_covered_iso`. Old deltas sealed with the old passphrase stay on Murena. Fix: delete `viewer-delta/`, reset the three values; decide with the owner whether unpair should really delete `hist/` (then fix the doc or the code).
- [ ] **CR-B17** (severity low, plausible) Two cycles can run at the same time and lose state updates. The service loop and the alarm in `RUN_SERVICE_OVERDUE` (`sync/SyncScheduler.kt:69-120`, `location/LocationForegroundService.kt:411-418`) can both run a fix cycle when the alarm wakes the CPU; the map poll and the slot can both run `syncPositions`. They read, change and write the movement state, the F2 gate state and the sync ETags without a lock (last writer wins). `PublishSerializer.lock` covers uploads only. Fix: one process-wide "cycle" mutex (and a `tryLock` for the slot) around a whole cycle.

### CR-S. Security
- [x] (beta36-dev1, ExportFiles, setting export_keep_s 600 s, CrS1ExportFilesTest) **CR-S1** (severity medium, confirmed) Plaintext exports stay on the phone. The diagnostic backup `cache/exports/hopmap-backup-<ms>.json` (`ui/SettingsActivity.kt:487-503`) holds the whole trace in clear (about 1 to 4 MB each) and is never deleted; "Delete all my trace" removes only `*.gpx` (`auth/SecureStore.kt:605`). This breaks the "every row encrypted at rest" promise and survives the deletion the user asked for. Fix: delete export files after the share sheet returns or at the next start (older than a few minutes), and delete `*.json` too in `clearOwnTrace`.
- [x] (dev11, data_extraction_rules.xml excludes everything; not tested on a device transfer) **CR-S2** (severity low, plausible) No `dataExtractionRules` (API 31+): `allowBackup="false"` does not stop device-to-device transfer. The encrypted prefs file and the database would be copied to a new phone without their Keystore keys; `SecureStore.prefs()` then fails, `getOrCreateMemberId` throws "Secure storage unavailable" (`auth/SecureStore.kt:298-315`) and the app may not start cleanly. Fix: add `android:dataExtractionRules` excluding everything (A1 Signal roadmap lists it as P2; this is the robustness side).
- [x] (SM-A) **CR-S3** (severity low, plausible) Files sealed with the viewer passphrase are not bound to their name or role. `mls/SealedKey.kt:34-48` uses AES-GCM without AAD for the base, the deltas, `days/` and `parking.sealed`. The server (untrusted relay) can serve an older base or delta under the current name (rollback) without the viewer noticing. Fix in a new seal version (see CR-X3): AAD = kind + file name + device id, and the viewer checks it.
- [x] (dev11, jitpack removed; the build resolves everything from google() and mavenCentral()) **CR-S4** (severity low, confirmed) `android/settings.gradle.kts` declares `maven("https://jitpack.io")` but no dependency uses it. An unused extra repository widens the supply-chain surface (dependency confusion) and F-Droid reviewers dislike it. Fix: remove it (re-add with a content filter only if UnifiedPush is ever added).

### CR-I. Improvements
- [x] (SM-B) **CR-I1** (battery and disk) Every recording cycle rewrites the whole encrypted secrets file about 15 times. Runtime values (movement state, cycle times, due times, gate state, alarm time) live in the same EncryptedSharedPreferences file as the MLS states, the position cache and the app password; each `apply()` re-encrypts and rewrites the whole file. On top of that, `MlsKmpEngine.persist` does a synchronous `commit()` after EVERY encryption and decryption (a batch of 100 points = 100 full rewrites; each map poll decrypt = one rewrite). Proposal: move runtime state to a plain prefs file or a TraceStore table (no secret in it), give MLS states their own file, and persist once per batch BEFORE the batch's ciphertexts leave (keeps CR-B5 safe). Related to the A0-2 remainder.
- [x] (SM-A) **CR-I2** (battery) Files sealed with the viewer passphrase use PBKDF2 with 600,000 iterations (`mls/SealedKey.kt:26`), although the passphrase is 256 random bits from pairing. Each delta, each month file of `days/` and `parking.sealed` costs about 0.5 to 1 s of CPU on the phone (the contract says so for deltas). Proposal: a seal v2 with HKDF-SHA256 (like `WatchSeal`) for P-sealed files, with AAD (CR-S3). Needs the viewer first (CR-X3).
- [x] (dev10, TraceWindow + SecureStore.loadOwnTraceWindow, TraceWindowTest; delta and day rebuild read only the needed UTC days; the full base re-seal still needs the whole trace; battery effect not measured) **CR-I3** (battery) The viewer copy work decrypts and parses the whole 30-day trace for a few new points. `publishViewerDelta`, `publishSealedTraceAs` and `localDayBlobs` call `SecureStore.loadOwnTrace` (every row to a `JSONObject`) every 15 minutes (`sync/SoloSync.kt:260-276`, `514-521`, `546-552`). Proposal: read only the rows after the last covered point (`loadTraceRowsBetween` or a row-id mark, see CR-B6).
- [x] (dev8, util/MainWatchdog + MainWatchdogTest; app starts fine on the dev phone, battery effect not measured) **CR-I4** (battery) The main-thread watchdog runs in every process start, release builds included (`HopMapApp.kt:70-94`): a main-looper post every second and a thread that wakes every second, also in alarm and service processes that never show a screen. Proposal: start it only while an activity is visible (or in debug builds); ApplicationExitInfo already gives the real ANR traces.
- [ ] **CR-I5** (tests) Missing tests for the paths above: TraceStore data key that cannot be unwrapped (CR-B1), MLS persist failure (CR-B5), "delete all" with a failing step and a non-empty queue (CR-B2, CR-B3), `Pairing.confirm` with deltas ON (CR-B7), delta content with a held-back point (CR-B6), alarm time computed while a slot is due (CR-B9), relayed MLS message failures (CR-B11). There is no instrumented test at all (`src/androidTest` absent). The A5 test list (GroupRepository, GroupSync, pairing) stays as planned.

### CR-C. Clean-ups
- [ ] **CR-C1** `viewer/` is stale: it holds only an untracked, git-ignored `node_modules` (204 MB, ts-mls, leaflet, esbuild...), a leftover from before the viewer moved to its own repo `hopmap-viewer`. It is not a duplicate of the viewer code. Delete the folder (and the `node_modules/` line of `.gitignore` if nothing else needs it).
- [ ] **CR-C2** The recording cycle is written twice. `LocationForegroundService.loop` (`location/LocationForegroundService.kt:209-328`) and `SyncReceiver.publishCurrentIfSharing` (`sync/SyncScheduler.kt:301-394`) repeat the same 100 lines: state machine set-up, evaluate, save, F2 gate, display policy, thinning, parking hook. Bugs must be fixed twice (CR-B14 is in both). Extract one `RecordingCycle.run(context, loc, ...)` used by both.
- [ ] **CR-C3** Oversized files: `auth/SecureStore.kt` 2,145 lines (secrets, about 200 settings, runtime state, trace facade), `ui/MapActivity.kt` 1,748, `ui/SettingsActivity.kt` 1,063, `ui/HomeActivity.kt` 785. Split SecureStore into `Secrets`, `Settings` (one table of keys and defaults: also what M1 presets and "Reset advanced settings" need), `RuntimeState` (CR-I1) and the trace facade; split MapActivity into map rendering, trace mode and status/poll controllers.
- [x] **CR-C4** Wasted MLS encryptions (each one also writes the state, CR-I1): `GroupSync.publishPosition` encrypts `histBlob` even when `includeHistory` is false (`sync/GroupSync.kt:111-112`); `SoloSync.publishPosition` encrypts the current blob even when the PUT is skipped (`sync/SoloSync.kt:200-210`). Encrypt only what is sent.
- [x] **CR-C5** Stale or wrong comments: `LocationForegroundService` class doc ("In the background, WorkManager takes over", line 36), `BootReceiver` doc ("WorkManager", line 15), `SyncReceiver` doc (setAlarmClock always, `SyncScheduler.kt:23-33`), `SignificantMotionWatcher` doc (says the listener is on a HandlerThread; `requestTriggerSensor` delivers on the main looper, the thread is only used for the delayed delivery), `SoloSync` class doc (layout 1 "rewritten" day file, layout 2 is the default now; French KDoc at lines 62-64). French comments in the Gradle files are already in A5.
- [x] **CR-C6** `location/PositionFilter.kt` is no longer a filter: only `distanceM` is used (PositionAcceptance, ImpliedSpeed, TraceGeometry, TraceThinning, DaysActivity, MapActivity). A2-7 and A5 say "remove PositionFilter": move `distanceM` to a small `Geo` object first, or the removal breaks six files.
- [x] (dev11, toString() compact) **CR-C7** `LocationProvider.buildGeoJson` returns pretty-printed JSON (`toString(2)`, `location/LocationProvider.kt:330`); most callers re-serialize it, but it wastes bytes where it is stored or padded as is. Use `toString()`.
- [ ] **CR-C8** `server/` and `docker/` (stub, A5 proposes moving them to a v2 branch): as they are, the image cannot be built and would not work. There is no `server/package-lock.json`, so `npm ci` in `docker/Dockerfile.server` fails; the Dockerfile copies the CONTENT of `server/prisma` to `/app` (schema no longer at `prisma/schema.prisma`); Fastify has no `trustProxy`, so behind the TLS reverse proxy the docs ask for, `req.protocol` is "http" and every request gets 426; names and texts are still FindMe and French. Supports the A5 decision: move to a branch rather than fix.
- [ ] **CR-C9** Library versions to refresh after the A5 toolchain upgrade (AGP 8.5, Kotlin 1.9 are already in A5): androidx core-ktx 1.13.1, appcompat 1.7.0, material 1.12.0, coroutines 1.8.1, OkHttp 4.12 (5.x exists), and the alpha `security-crypto` (A0-2). One bump per commit, with the unit tests.

### CR-X. Cross-repo (viewer contract) — items that must be mirrored in hopmap-viewer/WORKPLAN.md
- [ ] **CR-X1** Viewer copy deltas (phone fixes CR-B6, CR-B7, CR-B8): no viewer change is required, but the viewer must keep tolerating gaps in `seq` (CR-B8 skips numbers) and deltas whose points are older than the previous delta (CR-B6 fix sends late points). Viewer check to add: a base without `baseId` while `viewer-delta/` holds files means "deltas ignored, copy updated daily": say so in the diagnostics instead of silently showing an old trace.
- [ ] **CR-X2** Unpair (CR-B16): the phone will delete `viewer-delta/` on unpair; the viewer's unpaired detection (`src/unpair.mjs`) should also drop its delta cache for that device. If the owner decides that unpair must NOT delete `hist/`, `docs/UPLOAD-LAYOUT.md` section 5 changes and the viewer reads the new text.
- [x] (SM-A, contract in `docs/SEAL-V2.md`) **CR-X3** New seal version for files sealed with the viewer passphrase (CR-I2, CR-S3): for example magic `FNDMKEY2`, HKDF-SHA256 instead of PBKDF2 600k, AAD = kind, file name and device id. The viewer must read both versions BEFORE the phone writes v2 (same rollout rule as F9-3); the contract goes in `docs/PAIRING-V2.md` / `docs/UPLOAD-LAYOUT.md` with test vectors.
- [ ] **CR-X4** `last_gasp` that never ends (CR-B4): until phones with the fix are installed, the viewer should treat a `last_gasp` status as stale when the same status (or a newer one) shows a `lastFixAt` later than `reasonSince`, and show the normal sentence instead of "the phone was shutting down".

### CR-XV. Mirrored from the hopmap-viewer code review (hopmap-viewer/WORKPLAN.md, section CR-X, same ids there)
- [ ] **CR-X1** (medium, confirmed) "Delete all my trace" on the phone looks like an unpair to the viewer. `SoloSync.deleteAllServerSide` deletes `keystore.sealed.viewer` (hopmap `SoloSync.kt:585-600`, called from `SettingsActivity.kt:545`) but keeps the viewer passphrase, so the phone stays paired. The viewer's auto-forget (`src/unpair.mjs`, `src/main.js:308-317`) sees folder listed + file 404 and drops the key; when the phone re-seals with the same P, the desktop must pair again. Fix proposal: the phone writes an empty base (`filtered: []`) instead of deleting, or writes an explicit unpair marker only on unpair, and the viewer auto-forgets only on that marker. Contract change: UPLOAD-LAYOUT section 5 and PAIRING-V2.
- [ ] **CR-X2** (medium) PHASES.md carry-forward vs the viewer. Rule 2 of PHASES.md section 1 lets a point omit `activity` and `phase_id` when equal to the previous point "in the same file"; this WORKPLAN's V-C4 says "nothing carried from a previous point", and the viewer merges base and deltas by timestamp before drawing (`combineSets`, base wins). The viewer must resolve the carry-forward per file before the merge; V-C4 must say so. The PHASES.md example also shows flat points `{"ts":..,"lat":..,"lon":..}`, while the viewer copy holds GeoJSON Features with ISO `properties.timestamp`: fix the example.
- [ ] **CR-X3** (medium) Phase identity and availability. `phase_id` is unique only per local day, the phase records travel only in `days/<yyyy-mm>.sealed` (day-summary switch, OFF by default), and points carry no time-zone offset. So the viewer cannot key (day, `phase_id`) from points alone, nor across midnight, and has no phase list with default settings. Proposal: a phase key unique across days on the point (for example the phase `start_ts`) or `tz_offset_min` in the trace envelope; and say in PHASES.md what the viewer shows when the switch is off (grouping by the supplied `phase_id` and `activity` only).
- [ ] **CR-X4** (low) How refined labels reach the viewer copy. The viewer keeps the FIRST copy of a timestamp (base wins over a later delta, `src/trace-merge.mjs:53-69`). If refinement re-labels points already uploaded through a delta, the viewer ignores the new labels. The contract must say: refined labels come only with a new base, or a later file (higher `refine_version`) wins for the label fields.
- [ ] **CR-X5** (medium, improvement) Seal cost of small files. Every viewer-delta, days month and parking file uses the FNDMKEY1 seal with PBKDF2 600,000 iterations (`src/decrypt.js`), although P is 32 random bytes, so the stretching adds no security. It is the reason the first open takes about 30 s (V-D7) and each new delta costs a key derivation on both sides. Proposal: a new seal version for new files with HKDF-SHA256(P) (like the HMW1 watch/status files), FNDMKEY1 kept for the base and old files. Contract change in UPLOAD-LAYOUT and DAYS.
- [ ] **CR-X6** (low) Vocabulary and timestamp drift. Movement words: `properties.movement` (stopped / walking / vehicle), `gap_movement` (vehicle / walking), `status.state` (still / walking / vehicle), DAYS/PHASES `activity` (walk / run / bike / vehicle / rest / parking / unknown). Times: ISO text on points and envelopes, epoch ms in days, phases, status and parking, `baseId` as a decimal string. Proposal: one mapping table in PHASES.md (and whether `status.state` moves to the `activity` words when `movement` is replaced), so the viewer has one lookup.

### CR owner decisions (2026-12-17)
- **Order (2A):** the data-loss and privacy bugs come first, before the phases work: app CR-B1, CR-B2, CR-B3, CR-S1 (viewer side in parallel: CR-S1, CR-B1, CR-B2). Then CR-B5 and the rest of CR-B, then the phases work.
- **Unpair and delete-all (3A):** settled now as ONE shared contract change, mirrored in hopmap-viewer/WORKPLAN.md "CR owner decisions". Scope: app CR-B16 + CR-X2 (the phone deletes `viewer-delta/` on unpair), viewer CR-X1 ("Delete all my trace" must not look like an unpair: empty viewer copy or explicit unpair marker), the viewer drops its delta cache on unpair. Write the contract first in `docs/UPLOAD-LAYOUT.md` section 5 (and PAIRING-V2 if touched); the viewer reads the new form before the phone writes it. Owner question to add to checklist.md when the draft exists: should unpair also delete `hist/`?
- Deploy hold still applies: these fixes go to dev builds only.

---

# PRIORITY 1 - Days, activities, parking, return route, statistics (agreed with the owner 2026-12-12)

Rule for every item below: SIMPLE AND CLEAR UX. One level of information per screen, the next level only on tap; at most about 4 things visible at once; no new icon on the map except one "Car" button; no information shown without being asked for when it is not useful; plain words. Everything is computed on the phone from the filtered trace; nothing new leaves the phone except what the owner decides in D0.

Owner decisions (2026-12-12): 1A three screens (Map, Days, Stats; detail on tap). 2A automatic guess of the activity plus one-tap correction. 3 revised 2026-12-12: the return route is an own ARROW SCREEN (works for everyone), plus GPX share and an optional hand-off to another navigation app (the owner uses Organic Maps, which only displays tracks; Google Maps cannot follow a track). 4 changed 2026-12-12: NO long-term data. Day summaries and statistics are kept only for the recording period (the trace retention setting, 30 days by default) and deleted with the trace they come from; speeds shown as percentiles, never the single maximum. 5A phone first, the viewer shows the same data. Suggested order: D0, D1, D2, D3, then D4 and D5, then D6 and D7, last D8.

Owner answers to the UX questions (2026-12-12, after seeing the screens on the dev phone): q7 YES, day summaries go to the desktop viewer copy but OFF by default (statistics only, recording period only), the parked-car position is a separate second switch, also off by default; places named "Place 1, Place 2" with rename on the phone only (no guessing Home/Work, no address lookup); trip card shows "Show on map", "Export GPX", "Go back this way"; Stats selectors Week / Month / All; steps shown on the day row; the parking button on the map is an ICON ONLY (a parking sign, no "Car" text, no car glyph), content description "Parking", shown only when a parking is known.

Facts the plan relies on (checked in the code 2026-12-12): states are only stopped / walking / vehicle (MovementStateMachine); the hardware step counter is already read at each cycle (stepsDelta) but no daily total is stored; the filtered trace holds timestamp, accuracy, provider, movement, speed, gap_movement; the detailed trace is kept about 30 days (F4), statistics therefore cover the recording period only (owner decision 2026-12-12: nothing is kept longer than the trace itself); F5 gives a reason for every gap; F11 gives the implied speed between good fixes.

## D0. Contract and data model (first, shared with the viewer)
- [x] D0-1. (done 2026-12-12, branch d0-days-contract, docs/DAYS.md) Write docs/DAYS.md: the day summary (date in local time with the timezone offset, stays, trips, totals, steps), the trip record (start, end, mode_guess, mode_user, distance, moving duration, speed p5/p50/p95, mean moving speed, gap flag), the stay record (start, end, place index, no street address), the parking record, the statistics rules, and the upload file (sealed like the other data, for example days/<yyyy-mm>.sealed, one small file per month, updated at most once per upload slot when a day changed). Say what an old viewer or phone ignores.
- [x] D0-2. (done 2026-12-12, DAYS.md sections 1, 8, 10) Privacy rules in the doc: the daily summaries hold NO coordinates (durations, distances, speeds, steps, mode only) and live exactly as long as the trace they come from (the recording period setting, 30 days by default); coordinates stay in the detailed trace and in the parking record; stays are identified by a local place index, never an address. The owner decides in q7 whether summaries go to the viewer copy.
- [x] D0-3. Mirror the viewer work in hopmap-viewer/WORKPLAN.md (V-D1..V-D6, see that file).

## D1. Days model on the phone (segmentation)
- [x] D1-1. (done 2026-12-12, branch d1-days, days/DaySegmenter.kt, thresholds are settings) Split the filtered trace of a day into STAYS (still period: reuse the still-period rule, F5/F10 still-since) and TRIPS (movement between stays); a gap with a gap_reason is kept inside the trip as a flagged gap, never silently merged; days are local calendar days (a stay or trip crossing midnight is cut at midnight in the display and kept whole in the summary).
- [x] D1-2. (done 2026-12-12, branch d1-days, table days in TraceStore v3, DaysRepository) A new table for day summaries (encrypted like the trace, with the F4 data key), rebuilt for the last 2 days when the Days screen opens or after a day change, and finalised once per day; never rebuilt from thinned data in a way that changes totals of past days; RETENTION = the recording period: a summary is deleted by the same purge that deletes the trace of that day (so changing the retention setting changes both; nothing outlives the trace); about 1 KB per day. Unit tests with synthetic days (home, commute by vehicle, walk, overnight gap, midnight crossing, a day with only two points).
- [x] D1-3. (done 2026-12-12, branch d1-days, dialog wording updated) No separate setting for summaries (they follow the recording period); "Delete all my trace" also deletes them and the parking record, with the wording updated in the confirmation dialogs (s4 wording).

## D2. Steps per day
- [x] D2-1. (done 2026-12-12, branch d1-days, StepLedger; the counter needs the activity-recognition permission the app does not declare: see WHATSNEW) Store a daily step total from the hardware counter deltas; handle the counter resetting at reboot (never negative, never doubled); steps counted only while the app is allowed to read the counter; show nothing (not zero) when the counter is unavailable.
- [x] D2-2. (done 2026-12-12, branch d1-days) Unit tests for reboot, missing sensor and midnight.
- [ ] D2-3. (code done 2026-12-12, branch d5-parking, dev2: ACTIVITY_RECOGNITION declared and seen as "not granted" in dumpsys after install; Days line + Settings row + explanation dialog in StepsPermission.kt; the dialogs and the steps themselves NOT yet seen on the device, the phone was locked: tick after owner tests steps1..steps3) STEPS PERMISSION. Verified on the dev phone: the manifest does not declare ACTIVITY_RECOGNITION and the system log says "Tried enabling a sensor (Step Counter) without holding android.permission.ACTIVITY_RECOGNITION": steps per day (D2) and the step hint of the movement state have never worked. Declare it (normal runtime permission, no Google service); ask only from a place the owner chooses (one line on the Days screen where the steps would be, and a row in Settings, Advanced), with a plain-words explanation shown BEFORE the system dialog, never at first launch, the automatic prompt at most once per install (a tap on the row always asks again); a refusal changes nothing else (steps show nothing); no read of the counter without the permission; update the transparency notes.

## D3. Days screen (UX first, then code)
- [x] D3-1. (spec written 2026-12-12 as docs/DAYS-UX.md, wording is a PROPOSAL; owner validation pending, see checklist) Short UX spec in this file or docs/DAYS.md with a sketch of the three screens before coding, validated with the owner (wording, order, what is shown at each level).
- [x] D3-2. (SEEN on the dev phone 2026-12-12, dev8: the list shows one card per day, newest first, one line each ("no trip" for still days); a day opens as a timeline with "Place 1 00:00 - 15:15" and a muted "Not recorded" row with its reason; < > buttons. NOT seen: tap a row to the map, trip actions (no trip on the phone to open).) (older note: 2026-12-12 second attempt on the dev phone: still locked, isKeyguardShowing=true, so no look; code done, branch d1-days: DaysActivity, DayActivity, trip card, map range; NOT yet seen on the device because the dev phone stayed locked: tick after the screenshot or the owner test d1-open..d1-map) Days screen: one card per day that has data (days without data are not listed), newest first, one line each ("12.3 km - 2 h 10 in transit - 8,412 steps"); tap = the day timeline: rows for stays and trips ("Home 22:10-07:40", "Trip, vehicle, 25 min, 18 km", "Walk, 12 min"), flagged gaps in a muted row with the reason (F5); tap a row = that part on the map; tap a trip = actions "Export GPX", "Change activity". Day to day navigation by swipe or previous/next.
- [ ] D3-3. Map screen unchanged except the single "Car" button (D5).
- [ ] D3-4. (SEEN dev8: row heights, buttons and text sizes look right at the default font size, nothing cut or overlapping on Days, a day, Stats and the new Settings rows; NOT tested with a larger system font: left open) (code done 2026-12-12: rows 56 to 72 dp, buttons 48 to 52 dp, sp text, no new permission; font-size check on the device pending) Accessibility and size: large touch targets, readable on the Fairphone, works with the system font size, no new permission.

## D4. GPX export
- [x] D4-1. (done 2026-12-12, branch d1-days; trip and day in the UI, range in the code) Export a trip, a stay-to-stay range, or a whole day as GPX 1.1 through the system share sheet (no network): one track per trip (or per activity), one segment per continuous part, a flagged gap starts a new segment; time and elevation only if present; name = activity and date; filtered trace only (the raw trace is never exported to GPX); coordinates rounded like the diagnostic export.
- [x] D4-2. (done 2026-12-12, branch d1-days; XML validity and splitting tested, no external GPX reader library) Tests: valid XML, segment splitting at gaps, time order, round trip through a GPX reader in a unit test.

## D5. Where is my car
- Plan of D5 on branch d5-parking (2026-12-12): pure rule ParkingRule (unit tested) + table `parking` (TraceStore v4, encrypted, purged with the trace, cleared by "Delete all my trace") + hook at the movement change vehicle to walking in the location service (no extra GPS) + Car button and long press "Mark parking here" on the map. Thresholds are settings (Advanced): walking must follow within 5 min, shortest drive 2 min and 300 m, how many records kept (1). The upload (parking_upload_enabled, default OFF) is NOT built: only the setting key is documented in DAYS.md.
- [ ] D5-1. (code done 2026-12-12, branch d5-parking: days/Parking.kt ParkingRule, ParkingRecorder, table parking, hook in the service and in the daemon at the change to walking; detection rule in DAYS.md section 12 items 13 to 16; NOT yet seen on a real drive: tick after owner test car1) When a vehicle trip ends and walking starts, store a parking record (time, position, accuracy, good fix only; F2 acceptance rule; walking must follow within a few minutes, otherwise it was a stop in traffic, not a parking). Keep only the latest one (setting: how many, default 1); it is deleted by "Delete all my trace".
- [ ] D5-2. (code done 2026-12-12, branch d5-parking: btnCar, card, long press mark; geo: hand-off; NOT yet seen on the device, locked: tick after owner tests car2, car3) Map: one "Car" button; tap = centres on the parking position, shows "Parked at 08:42 - 350 m from you" and a button to open it in a navigation app (geo: link, same mechanism as D8). No notification, no extra GPS time. Allow marking the parking by hand (long press) for cases the detection misses.
- [x] D5-3. (done 2026-12-12, branch d5-parking, ParkingTest.kt: 9 tests) Tests with synthetic trips: parking after a drive, traffic stop (no parking), drive followed by a train gap, two parkings in a row.

## D6. Activity guess and correction
- Plan of D6 and D7 on branch d6-d7 (2026-12-12): pure `ActivityGuess` (days/ActivityGuess.kt, unit tested) from the trip's speed percentiles, the time share of the stored "vehicle" state and, only when the trip has enough step data, the step rate; speed alone must work, steps only add evidence (no steps at bike speed: bike; steps at moderate speed: run). Thresholds are Advanced settings (GuessParams, Reset). New optional trip fields `step_rate`, `vehicle_share`, `guess_fp` (phone only) so a guess can be recomputed from the STORED trip without the trace: final days are re-guessed when the settings change or when they were built before D6, never re-segmented. `mode_user` survives rebuilds by trip start, else by the largest time overlap. Correction UI: tap the activity label (trip card and timeline row), list of nine plus "Use the app's guess". D7: pure `StatsCalc` (days/Stats.kt) merging the byMode histograms, `StatsActivity` (programmatic like Days), menu entry next to Days.
- [x] D6-1. (done 2026-12-12, branch d6-d7, days/ActivityGuess.kt; speed alone works, steps only add evidence; thresholds are Advanced settings guess_* with Reset; contract in DAYS.md section 12 items 17-18) Guess per trip from speed percentiles, step rate and the movement states: walk, run, bike, vehicle; thresholds are Advanced settings with Reset; steps help: no steps at bike speed means bike or vehicle; run = high step rate at moderate speed. The guess is a label with a confidence; never claim more than known ("vehicle" stays one class by default).
- [ ] D6-2. (dev8: the dev phone has no trip, so the picker could not be opened: left open) (code and tests done 2026-12-12, branch d6-d7: tap the activity label on the trip card or in a timeline row, DayBuilder.withTripMode / correctionFor, DAYS.md item 19; the picker dialog NOT yet seen on the device, the phone stayed locked: tick after owner test act1..act3) Correction: tap a trip, choose from a short list (walk, run, bike, car, train, bus, tram, other vehicle); stored as mode_user and used by every statistic and export; applying "always for this kind of trip" is out of scope for now; the original guess is kept.
- [x] D6-3. (done 2026-12-12, ActivityGuessTest, 11 tests) Tests: synthetic walk 1.4 m/s, jog, bike 5 m/s without steps, car with traffic jam, a train with a GPS gap (F11 gap_movement), a slow bike versus a fast walk.
- [x] D6-4. (done 2026-12-12, local only: ReplayLocalTest runs only when HOPMAP_REPLAY_FILE is set, writes counts; result in WHATSNEW as counts) Replay on the owner's export LOCALLY (counts only, no coordinates in the repo): how many trips, how many guessed as which mode; measure how often the guess would need a correction.

- [x] D6-5. (done 2026-12-12, branch p1c-batch, 0.1.0-beta31-dev1: days/TripMerge.kt, view over the stored trips, byMode counts merged trips, correction applies to every part, repository and upload use the merged view; 10 JVM tests TripMergeTest, docs/DAYS.md section 12 item 32, DAYS-UX.md; NOT seen on a device: owner test merge1..merge3) MERGE TRIPS AFTER A CORRECTION (owner request 2026-12-12). Example: the app detects walk, then vehicle, then walk; the owner corrects the vehicle trip to "walk": the three trips must become ONE walk trip when nothing separates them. Rule: two consecutive trips are merged when (a) they have the same effective activity (mode_user if set, else the guess) after the correction, (b) there is no stay between them and no flagged gap between them (the end of the first is the start of the second, within the segmentation pause tolerance), (c) they are on the same local day (a trip is never merged across midnight). The merge is NON-DESTRUCTIVE: the original trips stay stored (with their own guess and correction keys), the merged trip is a display/summary view over them, so changing the correction back splits them again; merging is recomputed at every rebuild and survives the D1 rebuilds like mode_user does. A merged trip has the start of the first, the end of the last, the sum of distance and moving time, the merged speed histogram (so p5/p50/p95 and the mean come from the merged data), the union of its gaps, one row in the Days timeline, one GPX track, one trip in the Stats counts, one "Go back this way" path. The trip card shows one activity label; tapping it changes the activity for the whole merged trip (apply the correction to every part, keyed as before). Cascade: correcting the middle trip merges all three; correcting a neighbour that makes it differ again splits. Tests: walk/vehicle/walk with the middle corrected to walk (merged), same with a stay between (not merged), same with a gap between (not merged), across midnight (not merged), undo the correction (split again), two corrections in a row, stats and GPX of a merged trip equal those of the same trip recorded as one, histogram merge tolerance. Update docs/DAYS.md (trip record: an optional `parts` count, the merge rule, that a viewer must display the merged trip it receives and never merges itself) and docs/DAYS-UX.md; the viewer needs no code change if the phone uploads the merged trips (tell the viewer agent in the report).
## D7. Statistics screen
- [ ] D7-1. (SEEN dev8: the Week / Month / All selector and the period line look right; no activity row with real data to judge: left open) (code done 2026-12-12, branch d6-d7: StatsActivity, menu entry next to Days; NOT yet seen on the device, locked: tick after owner tests stats1..stats3) Stats screen: period selector (week, month, whole recording period) and a small list per activity: time spent, distance, number of trips, mean speed while moving, typical speed (median) and fast speed (95th percentile, setting); plus a line for steps (daily mean and best day). Detail (the per-trip distribution) one tap deeper. Never display the single maximum speed; the slow figure is the 5th percentile of the moving speed, not zero.
- [x] D7-2. (done 2026-12-12, days/Stats.kt StatsCalc reads only the day summaries; period label is the real number of days) All numbers come from the day summaries (D1) a day summary is kept as long as the trace (the recording period), so statistics cover that period only and the screen says so ("last 30 days"); a day summary stores per mode: seconds, metres, and the speed histogram (for example 1 km/h bins) so percentiles can be merged over many days exactly enough.
- [ ] D7-3. (SEEN dev8: the limits line "5 days had gaps ... 1 trip is guessed" shows; the counts could not be checked against real trips: left open) (code done 2026-12-12: "at least", gap day count and guessed count shown; not yet seen on the device) Honest limits shown in the UI: "activity guessed" count, days with gaps; a day with a long gap shows its totals as "at least".
- [x] D7-4. (done 2026-12-12, StatsTest, 8 tests, tolerance 1.0 km/h asserted against the exact time-weighted percentile of raw samples over a synthetic month) Tests with synthetic months (percentile merge from histograms against the exact percentile of the raw points, tolerance written in the test).

## D8. Petit Poucet: come back on my steps (revised 2026-12-12)
Why revised: a geo: link carries ONE destination point and a navigation app then computes its own route; Google Maps cannot follow a GPX track at all (a directions link takes a destination plus about 9 waypoints and routes over roads between them); Organic Maps only displays a GPX line; only some apps (OsmAnd "follow track") follow a track as it is. So no common app can be relied on, and the main method is our own arrow screen.
- Plan of D8 on branch d8-return (2026-12-12): pure `days/ReturnPath.kt` (reverse, light Douglas-Peucker simplification, bearing, advance rule with lookahead and accuracy, distance left, off-path distance, geo: URI, waypoint cap, web directions URL), `days/ReturnGpx.kt` (reversed segments through GpxWriter, track "Back to ..."), screen `ui/ReturnActivity.kt` (arrow, two numbers, MapLibre layer with the same style plus a plain background layer; heading from TYPE_ROTATION_VECTOR + declination, else GPS course; a short-lived fix lease opened in LocationProvider.openLease, every fix judged by PositionGate with commit=false, so the F2 rule is the same and the shared state is not touched; lease and sensor released in onPause; FLAG_KEEP_SCREEN_ON only while open). Entries: trip card "Go back this way", Car card "Walk back to the car" (reversed trace of the walk since the parking when not marked by hand, else a straight arrow). Hand-off and GPX share in the screen menu. Settings (Advanced): return_advance_m 15, return_simplify_m 5, return_fix_interval_ms 5000, return_off_path_m 30, return_max_waypoints 9. No new permission, no new tile source.
- [ ] D8-1. (code done 2026-12-12, branch d8-return, ui/ReturnActivity.kt; maths unit tested; NOT seen on the device, it was locked: tick after owner tests back1..back4) ARROW SCREEN (main method, works offline, no other app, no Google service): from a chosen trip, a day range, or "since the car" (parking record), reverse the stored trace and guide the user back along it: a big arrow pointing to the next point of the reversed line (compass bearing from the position and heading), distance to that point, distance left in total, "you are N m away from the path" when off track, the path drawn on a plain map layer below; the next point advances when the user is within a radius (setting, default about 15 m, never smaller than the current accuracy); keeps the screen on only while this screen is open; asks for nothing beyond the location permission the app already has; uses the existing fix pipeline (F2 rule, no extra tracking beyond a short fast-fix lease while the screen is open, ended when the screen closes); announces arrival.
- [x] D8-2. (done 2026-12-12, ReturnPath.simplify, tolerance setting return_simplify_m, tested: corner and end points kept) Simplify the reversed line lightly (tolerance setting, default about 5 m) and keep the full shape; never reduce it to a few waypoints for the arrow screen or the GPX.
- [x] D8-3. (done 2026-12-12, ReturnGpx, validity tested; the share sheet itself not seen on the device: owner test back5) GPX share of the reversed full line (system share sheet / open-with), for apps that follow a track (OsmAnd "follow track"); no promise that every app can follow it.
- [ ] D8-4. (code done 2026-12-12, geo: and web link built and tested, warning dialog; not seen on the device: tick after owner test back6) "Open in another navigation app" (any app, including Google Maps, chosen by the user in the Android chooser): a standard geo: link to the start point, or a directions link with at most about 9 evenly spaced waypoints for apps that accept it; the UI says plainly "this app will compute its own route over roads and may not follow your steps"; this is a user-triggered hand-off of coordinates to another app (the owner's own choice; mention it in the privacy notes); never done automatically; no Google library or API in HopMap.
- [ ] D8-5. (10 unit tests in ReturnPathTest pass; no walk simulation and no UI dump because the dev phone was locked: tick after owner tests back1, back2) Tests: reversal order, the next-point advance rule with accuracy, off-path distance, bearing maths (synthetic), simplification keeps shape, geo: URI and waypoint cap, GPX validity; on the dev phone: walk simulation with mock locations if available, otherwise unit tests plus a manual walk test in the owner's checklist; the screen layout checked with a UI dump on the dev phone.
- [ ] D8-6. (built: trip card "Go back this way", Car card "Walk back to the car"; not seen on the device, owner tests back1, back4) UX: the arrow screen is reached from a trip row ("Go back this way") and from the Car button ("Walk back to the car" later, the car is a destination, not a trace); one big arrow and two numbers, nothing else.
## Fixes after the first look at the screens on the dev phone (2026-12-12, branch p1-fixes, build 0.1.0-beta30-dev4 onward)
Order and one commit per group. Owner decisions: A parking button = icon only; q7 = yes.
- [x] FX-A. (done, dev5) Parking button on the map becomes an ICON ONLY (parking sign "P", content description "Parking", bottom right, shown only when a parking is known); the card says "Parked at HH:MM - N m from you" with "Open in another app" and "Forget"; wording "Car" becomes "Parking" in strings, docs, DAYS-UX.md, checklist.
- [x] FX-B. (done, dev5, tests StatusReportTest + DayTextTest + DaysTest) Wording: (1) status sentence never says "about 0 min" (say "any moment" under 1 minute); STATUS-REPORT.md table updated, list for the viewer agent; (2) tiny values read naturally ("about 2 m", "under 1 min"), "at least" only before a value when there is a real gap; a noise-only day does not read as a trip; same helper for Stats.
- [x] FX-C. (done, dev6: cause = still phone indoors, F2 rejects its repeated network fixes so no filtered point exists after the last accepted one; raw rejected still fixes now extend the stay, still days built as continued stays; seen on the dev phone: Today, Yesterday and Dec 7 to 10 listed; tests StillDaysTest) Days list shows only two old days: find the cause (empty flag, rebuild of today and yesterday, list filter), fix with a unit test, verify on the dev phone with a UI dump.
- [x] FX-D. (done, dev7: DaysUpload + DaysUploadRunner, two Settings switches OFF by default + Advanced interval, 16 tests DaysUploadTest; not exercised against the real server, switches stay OFF on the dev phone) Optional upload of day summaries (days/yyyy-mm.sealed) and of the parking file (parking.sealed) per docs/DAYS.md section 9, two switches default OFF, removal when switched off, UsageStats by kind, unit tests with the in-memory WebDAV.
- [x] FX-E. (done dev8; Days, a day, Stats, the new Settings rows, the Steps row and the Days permission line looked at; no permission touched; D3-2 ticked, D3-4 D6-2 D7-1 D7-3 annotated and left open; a stored old day that still counted a 2 m trip was fixed in the statistics) Final on-device check (Days, a day, Stats, Settings rows, permission line), fix visual defects, tick D3-2, D3-4, D6-2, D7-1, D7-3 only for what was seen.

- [x] FX-F. (done 2026-12-12 in batch p1c, TodayTimelineTest, SEEN on the dev phone dev3: Today lists Place 1, Walk with its green dot (dark theme), Place 1, and no row for the 15:32 to 17:49 silence; owner message during the batch "do not put not recorded in today activities", read as: the timeline of TODAY lists no "Not recorded" rows; other days keep theirs; if the owner meant something else, tell the agent) Today's timeline: no "Not recorded" rows.

## D9. Waiting indicators on long tasks (owner request 2026-12-12)
Rule: any task that can take longer than about 0.4 s must show that it is working, so the owner never wonders whether a tap was taken; the screen never freezes (work off the main thread); simple standard progress (an indeterminate spinner or bar, with one plain line saying what is happening, e.g. "Preparing the export..."), no decorative or continuous animation (battery, clutter); disappears when done; shows a plain error line if it fails; cancel where cancelling is safe.
- [x] D9-1. (done 2026-12-12 FROM THE CODE and the timings already recorded in WHATSNEW: the dev phone was NOT connected, so nothing was measured now. Inventory, task: waiting indicator before this batch -> after. Log export and backup (Settings): status line only -> shared dialog (progress_export). Delete all my trace: button disabled only -> shared dialog (progress_delete), runs to the end even if the screen closes. My trace opening (recorded 1.06 s read plus 0.70 s geometry cold, 30 synthetic days): none -> shared dialog while the local load runs (progress_trace), only past the delay. Days first build after an update (recorded 2.9 s once; list read 44 ms; today and yesterday 0.3 s): already the line "Preparing your days..." and the stored list shown at once, unchanged. GPX export of a trip or a day, reversed GPX share: none -> shared dialog (progress_gpx). F4 storage conversion: background batches at start, no screen waits on it, nothing added. Murena sign-in page load: none (a status line about the poll) -> inline line "Loading the sign-in page..." replaced when the page is there. Pairing (answer to the viewer), confirm, Unpair: none -> shared dialog (progress_pairing, progress_unpair). Group join check and "Check now": already the inline line "Checking admin approval...", unchanged. Watch request: the phone shows its banner "Someone is watching..."; the answer wait is on the viewer side, nothing for the phone. Return screen waiting for a first fix or a direction: already "Looking for your position..." and "Walk a few steps ..." lines, unchanged. Stats: the stored numbers are shown at once, then refreshed (0.3 s), no indicator needed. NOT verified on a device.) Inventory in this file (measure on the dev phone): diagnostic log export (the F1/F4 export builds a large file), "My trace" opening, Days first build after an update (about 3 s measured), GPX export and the reversed GPX share, "Delete all my trace", the first start after the F4 storage conversion (background batches), the Murena sign-in window while the page loads, pairing and unpair steps, group join checks, "Check now", the watch request answer wait, the return screen waiting for a first fix or a direction ("Walk a few steps..."), and any other action over 0.4 s found while measuring.
- [x] D9-2. (done 2026-12-12: ui/TaskProgress.kt, `run` and `during`, a spinner and one line of text in a small dialog after the Advanced setting progress_show_after_ms (default 400, with Reset), plain error line "That did not work: <reason>", optional Cancel; texts in strings.xml progress_*; unit test TaskProgressTest for the error line; the dialog itself NOT seen on a device) One small shared helper (a progress dialog or inline progress line component) used by all of them, with the plain text per task in strings.xml; stays within the simple-and-clear UX rule (one line of text, no percentages unless the real progress is known).
- [ ] D9-3. (code review only, no device: the tasks above already ran their heavy part on IO; the pairing, unpair, delete and GPX steps are now explicitly off the main thread through the helper; no remaining main-thread call over 100 ms was found by reading, but that needs a StrictMode or timing check on the device: left open) Fix the main-thread work found during the inventory (any freeze over about 100 ms) and keep a unit/instrumented timing note per task in WHATSNEW.
- [ ] D9-4. (NOT done: no device connected; owner tests prog1..prog4 in checklist.md) On-device check of each indicator with a UI dump (the dialog or progress line is present during the task and gone after); owner tests in the checklist.
## Open decisions for the owner (checklist section 0)
- q7. Do the daily summaries (statistics only, no coordinates; recording period only) also go to the desktop viewer copy so the viewer shows the same Days and Stats screens? Proposed: yes, in a small sealed file per month (D0-1), off until the viewer reads it.
- q8. (closed 2026-12-12) Nothing is kept beyond the recording period: summaries follow the trace retention setting.
- q9. (answered 2026-12-12) The owner uses Organic Maps (display only) and wants other users free to use their own app, Google Maps included: arrow screen as the main method.

---

# PRIORITY 1b - Navigation hub, calendar of days, activity colours, steps on the map (owner request 2026-12-12)

Owner request: instead of the 3-dot menu, TWO screens: (1) the conventional Map (live position and group positions); (2) a card layout where the owner chooses Trace, Days, Stats. In Days, a CALENDAR view: for each day, coloured dots per activity, the SIZE relative to the duration, all trips of the same activity grouped into one dot; the same colour for the same activity in every display; think colour-blind. Steps: tell users which permission and why; show the current step count discreetly on the map. Manager opinion: agree; the points below are the manager's proposals (marked PROPOSAL) for the owner to confirm later. UX rule unchanged: simple, clear, one level per screen.

## Batch p1c (branch p1c-batch, from main at 0.1.0-beta31; owner away, manager recommendations used; 2026-12-12)
Order, one commit group each: (1) D6-5 merged trips (TripMerge view, no stored change); (2) U3 shared palette `ActivityStyle` (trip card, timeline rows, Stats bars, picker; calendar later); (3) D9 waiting indicators (inventory from the code, no phone connected: nothing measured on a device); (4) U8 "Find a moment" in My trace. NOT in this batch: U1, U2, U4, U7-2..5, all viewer work. Material 1.12.0 is already a dependency (date and time pickers included): nothing is added for U8.

## Batch p1d (branch p1d-batch, from local main with p1c and N1; owner away, manager recommendations used; 2026-12-12/13)
Order, one commit group each: (1) U1 Map + Journal with a bottom bar; (2) U2 calendar in Days; (3) U4 steps text and chip; (4) U6 docs and checklist. NOT in this batch: U7-2..5, PH section, Priority 3, the viewer repo. No library is added: Material 1.12.0 already carries BottomNavigationView and the segmented button group.
Decisions taken here (manager recommendations, to confirm with the owner):
- U1: launch screen stays the Map (MapActivity, single top). The Journal is a new activity with three big cards (Trace, Days, Stats) and the same two-entry bottom bar (Map, Journal). Back: Journal -> Map -> exit; Days, Stats and a day open ABOVE the Journal (Back returns to it). The Trace card returns to the existing Map with the trace layer on (no second Map). The trace button leaves the map's button row; the day timeline still opens the Map on a time range as before. Days and Stats leave the 3-dot menu (Account, Group, Settings, Help, About stay). The Journal remembers the last opened card (it takes the focus; a plain non-secret preference). Preview lines come from the day summaries only (no trace read): Trace "Today and yesterday: 12.3 km", Days "Today: 3.2 km, 4,210 steps", Stats "Last 7 days: 18 h in transit"; the figures are real, the wording is a proposal.
- U2: the Days screen gets a List / Calendar switch (the list is kept because it is the safer reading for a screen reader and for a long history; the calendar is the default, the last choice is remembered). Dots follow the viewer module (calendar.mjs): one per activity family, four size buckets by time (under 15 min, up to 1 h, up to 3 h, over 3 h; under 1 min no dot), fixed slot per family in a 3 x 2 block, ActivityStyle colours; recorded day with no trip = faint hollow ring; day without a summary = nothing; outside the period = grey.
- U4: the explanation before the system request must not say "nothing is sent" (the day summaries carry steps when the owner switches them on): reworded. The steps chip is small, muted, top-left under the status icons, shown only with the permission and steps above 0, today's stored total plus the live delta since the last stored read, the live listener registered only between onResume and onPause of the Map; a Settings switch "Show steps on the map" defaults on; a tap opens today in Days.

## N1. The recording notification must not appear again and again (owner request 2026-12-12, option A chosen)
Owner: "the notification occurs too often; it should be displayed only when re-activating recording". Facts: the service builds one notification (channel hopmap_sharing, importance LOW, silent, only-alert-once, not ongoing); Android requires it while the location foreground service runs, so it cannot be removed; it is posted at every service start (the dev phone log shows 1 to 4 onCreate per hour on some days: reinstalls and system kills/restarts). Branch n1-quiet-service.
- [x] N1-1. Log every service start with its cause (user toggle, map opened, system restart with a null intent, other) and the previous exit reason (ApplicationExitInfo of the process, as the ExitInfo line already does).
- [x] N1-2. Non-user starts use a SECOND channel `hopmap_sharing_quiet` (importance MIN: no sound, no heads-up, no status-bar icon); the first channel stays only for the owner's own (re)activation (a channel's importance cannot be raised by the app after creation, hence two channels). Names in strings.xml: "Recording (started by you)" / "Recording (restarted automatically)". Same notification id, only-alert-once, silent.
- [x] N1-3. Count service starts by cause in the hourly UsageStats line (`service_starts=user:1 system_restart:2`).
- [x] N1-4. Unit test of the cause to channel rule as a pure function (ServiceStartCauseTest).
- [x] N1-5. Owner test in checklist.md (n1a-c); dev phone checked with adb dumpsys notification: both channels exist (hopmap_sharing LOW "started by you", hopmap_sharing_quiet MIN "restarted automatically"); after force-stop and reopening the map the live notification id 1 is in hopmap_sharing_quiet, silent, only-alert-once. The owner still checks the real-life flash (n1b).

## U1. Two screens: Map and Journal
- [x] U1-1. (done 2026-12-13, docs/DAYS-UX.md section As built U1, previews from the day summaries) UX spec first (update docs/DAYS-UX.md with sketches, before coding): Map screen unchanged in purpose (live position, group, parking icon, status sentence), Journal screen = three cards (Trace, Days, Stats), each with ONE live preview line (PROPOSAL: Trace "Last 24 h, 12.3 km"; Days "Today: 3.2 km, 4,210 steps"; Stats "Last 7 days: 18 h on foot"), big touch targets, nothing else.
- [x] U1-2. (done 2026-12-13, dev5, SEEN on the dev phone: bar on both screens, Journal cards with live lines, Trace card opens the trace layer, Back Days -> Journal -> Map; Days and Stats left the menu; the trace button left the map) Navigation (PROPOSAL): a small bottom bar with two entries, Map and Journal; Map is the launch screen; the map's floating buttons move above the bar; the system Back returns Journal -> Map -> exit; Days and Stats are removed from the overflow menu (Settings, Help, About, Account, Group stay where they are); "My trace" leaves the map's button row and lives in the Trace card (it opens the Map with the trace layer on; one fewer icon on the map).
- [x] U1-3. (done 2026-12-13; the steps chip entry comes with U4, the Walk back and GPX screens were not touched; last card remembered as focus) Deep links: from the steps chip, the parking card, the notification-free entry points (the "Walk back" arrow screen and GPX share return to where they came from); the Journal remembers the last selected card.
- [ ] U1-4. (portrait UI dump and screenshot done on the dev phone: bar and cards laid out, card text merged into one content description; landscape, large font and TalkBack NOT checked) Accessibility and layout checks on the dev phone (UI dump): touch targets, TalkBack names for the bar and the cards, landscape, large font; no new permission.

## U2. Calendar view in Days
- [x] U2-1. (done 2026-12-13, dev6, SEEN on the dev phone: month grid, arrows, locale weekday order (Monday first here), today ringed, outside days grey, hollow ring for no trip; the list is KEPT behind a List/Calendar switch, see the p1d decisions; swipe between months NOT built, arrows only) Month grid replaces the Days list (the list is removed; the timeline of one day stays): swipe or arrows between months; weekday order from the locale; today ringed; days outside the recording period greyed; days with data show dots, days with data but no trip show a small hollow ring (PROPOSAL: so that "stayed at one place" is not confused with "no data").
- [x] U2-2. (done 2026-12-13, CalendarModel + CalendarCellView, tests CalendarModelTest; NOTE: four duration buckets of the viewer (6, 9, 12, 15 dp) instead of the continuous sqrt area of the first wording, for parity with the viewer; one family = one slot in a 3 x 2 block; seen on the dev phone: one walk dot in slot 1 on yesterday) Dot rules: one dot per activity family per day (all trips of that family grouped); AREA proportional to the total duration (diameter = about 6 dp + 12 dp x sqrt(min(duration, 3 h) / 3 h)); minimum size for a trip of at least 1 min; at most 6 dots per cell, each activity in a FIXED SLOT of the cell (so it can be read by position, not only by colour); no text in the cell besides the date.
- [x] U2-3. (done 2026-12-13, SEEN: the card under the grid, a tap on it opens the day timeline, Back returns; legend collapses after the first day opened) Selecting a day shows a small card under the grid (distance, time in transit, steps if any, the dots with their names and durations), a second tap (or the card) opens the day timeline of D3; a legend row (the families with their colours) under the calendar, collapsed by default after the first use (PROPOSAL).
- [ ] U2-4. (cell descriptions SEEN in a UI dump, e.g. Yesterday, 12 decembre: Walk 1 h 14; unit tests for sizes, grouping, slots, month layouts 28 to 31 days, DST dates; TalkBack and keyboard NOT checked; the date words follow the phone language while the rest is English) Accessibility: each cell has a content description ("12 December: walk 1 h 10, car 25 min, 8,412 steps"); TalkBack and keyboard navigation work; unit tests for the dot sizing, grouping, slot order and the month layout (month starts, 28 to 31 days, DST days).

## U3. One colour palette for the activities (shared with the viewer)
- [x] U3-1. (done 2026-12-12, branch p1c-batch: days/ActivityStyle.kt + ui/ActivityDots.kt; used by trip card, timeline rows, Stats bars and the picker; the calendar dots and the optional coloured trace on the map are NOT built yet and will reuse it; not seen on a device) A single source `ActivityStyle` (colour for light and dark theme, label, fixed slot order, family) used by EVERY display: calendar dots, day timeline rows, trip card, Stats bars, the activity picker, the optional coloured trace on the map (a setting, default off), GPX names unaffected.
- [x] U3-2. (done 2026-12-12, ActivityStyleTest 4 tests: contrast at least 3:1 against hm_background, hm_surface and hm_surface_variant read from res/values and values-night, Machado simulation, CIE76 distance at least 10 for every pair under normal, protan, deutan, tritan vision; the Okabe-Ito hues were darkened or lightened to pass: values in DAYS.md item 33) PROPOSAL, six families on the Okabe-Ito colour-blind-safe palette: Walk = bluish green (#009E73), Run = vermillion (#D55E00), Bike = blue (#0072B2), Car = orange (#E69F00), Public transport (train, bus, tram) = reddish purple (#CC79A7), Other = grey. The stats rows keep the exact activity names (car, train, bus...) with the family colour. Light and dark variants chosen so each dot has at least 3:1 contrast against its background; unit tests: contrast per theme, and a colour-vision-deficiency simulation (deuteranopia, protanopia, tritanopia) checking that every pair of the six stays distinguishable (a minimum colour distance written in the test); the fixed slot and the legend are the second cue besides colour.
- [x] U3-3. (done 2026-12-12, docs/DAYS.md section 12 item 33) Write the palette table (names, hex, slot, family mapping of the nine activities) in docs/DAYS.md so the viewer uses the same values.

## U4. Steps: permission information and discreet count on the map
- [x] U4-1. (done 2026-12-13, dev7, explanation reworded and SEEN on the dev phone before the system dialog; tour step 5, About, README and ARCHITECTURE updated; there is no F-Droid metadata folder in this repo, so no description text to change; nagging unchanged: Days line and Settings row only) The permission is Android's "Physical activity" (`ACTIVITY_RECOGNITION`). Say it plainly everywhere the owner or a user can meet it: the explanation shown before the system dialog (exists; re-check the wording: used only for the step count, stored on the phone, sent to the desktop viewer only inside the day summaries and only if that switch is on, never to a third party), the Help guided tour, About and the privacy notes in the docs/README, the F-Droid description text; no nagging (asked from the Days/Journal line and the Settings row only).
- [x] U4-2. (done 2026-12-13, dev7; SEEN: the live listener starts when the map is shown and stops when it is left (log lines), the permission flow; NOT seen: the chip with a number, the phone had 0 steps today) A discreet steps chip on the Map (PROPOSAL: small, muted, semi-transparent, top-left under the toolbar, e.g. "4,210 steps"): shown only when the permission is granted and the day has steps; the value is today's stored total plus the live counter delta; the live listener is registered ONLY while the Map is visible (no background cost); tap = open today in Days; a setting "Show steps on the map" (default on when the permission is granted); nothing shown when refused (no "0 steps").
- [x] U4-3. (StepsTodayTest 5 tests: stored plus live, reboot, midnight, no baseline, hidden at 0 / without permission / switched off; the listener lifecycle is checked by the on-device log lines, not by a unit test) Tests: today's total across midnight and a reboot (the counter resets), chip hidden without permission, no listener when the map is not visible (a unit test on the registration lifecycle where possible, a log line plus on-device check otherwise).

## U5. Viewer parity (viewer WORKPLAN V-U1..)
- [ ] U5-1. The viewer's Days tab gets the same month calendar with the same dots, slots, sizes and colours (values from the palette table of U3-3), the day card and the timeline; its Stats uses the same family colours; the steps total appears in the day card only (no chip needed on the desktop map).

## U6. Docs and checks
- [x] U6-1. (done 2026-12-13: DAYS-UX.md As built U1 and U2 sections with sketches, WHATSNEW Unreleased, owner tests j1 j2 cal1 to cal3 steps1 steps2 in checklist.md) docs/DAYS-UX.md rewritten for the two-screen layout and the calendar (sketches), WHATSNEW.md entries, owner tests in the checklist (find Journal, open each card, calendar dots read correctly, colours with a colour-blind simulator or the owner's own eyes, steps permission flow, steps chip).
- [x] U6-2. (followed in this batch; U5 viewer parity stays with the viewer repo) Sequence: U3 (palette) and U1-1 (spec) first, then U1 and U2, then U4, then U5 on the viewer once the palette table is merged.

---
## U7. My icon: fix the solo marker, then let the owner choose (owner request 2026-12-12)
- **Bug found on the dev phone (manager, from the code, to be confirmed by a test):** with no group, the own position carries no `_login_hash`, so `MapActivity` keys it as a generic point (`pt:<n>`, style key `pt`) instead of `own:self`; `own:self` is the only key that always gets style 0 (green frog), every other key gets the FIRST FREE style of the stored list `loadMemberStyles(groupId = "")`; that stored list still holds leftovers from the earlier group tests (frog and toad taken), so the owner's own marker became the blue tadpole. On a clean install it shows the frog only by luck.
- [x] (done 2026-12-12, dev12, JVM tests StyleKeysTest; not seen on a real device) U7-1. Fix: in solo mode (no group) the own position uses the key `own:self` and always the owner's chosen style (default frog); never touch the style table of a deleted group; when a group is left or deleted its style table is removed (or the key space of "no group" is separated from a real group id); unit test with leftover styles; replay on the dev phone with a UI check (the marker colour).
- [x] (dev2, SEEN on the dev phone: Settings row, dialog with the eight looks, Tree frog chosen and the map marker turned purple at once, back to Frog; the greyed state is unit tested only, no group on the phone) U7-2. Setting "My icon" (Settings, near the account/phone rows, not in Advanced): a small picker with the eight styles (name, silhouette and colour, current one marked), shown with the same shapes as on the map; the choice is stored on the phone ("own:self" style) and applies at once to the own marker on the map and in the lists.
- [x] (StyleAssignmentTest; no second phone: the payload and the clash are tests only, not seen between two real phones) U7-3. Sharing the choice with the group (PROPOSAL): the chosen style index travels as a small optional property in the position payload (`hopmap_style`, ignored by old apps and by the viewer if absent); other members and the viewer then draw this person with the chosen style when it is free on the receiving side; RULE for a clash (two people want the same style): the member who joined the group first keeps it, the other keeps the choice for their own phone but is drawn with the first free style by the others, and the picker greys out styles already taken in the group; a note in the picker says so; nothing breaks for members on old apps (they keep the automatic assignment).
- [x] (phone side: docs/STATUS-REPORT.md section 10 written; the viewer mirror V-U2 is NOT done, it is the viewer agent's) U7-4. Contract and viewer: document `hopmap_style` and the clash rule in docs (a short section in docs/STATUS-REPORT.md or docs/DAYS.md, whichever carries group payload properties; check where `_login_hash` and `hopmap_status` are documented) and mirror in the viewer (V-U2): the viewer draws the style from the payload when present and keeps its automatic assignment otherwise; the colour-blind rule stays (silhouette AND colour differ, see U3).
- [x] (StyleAssignmentTest 10 tests: old payload, clash, solo with leftovers, purge keys; persistence of own_style seen only by reopening Settings, not unit tested because SecureStore needs Android) U7-5. Tests: own marker is style 0 (or the chosen one) in solo with leftover styles; picker persistence; clash rule (first joined keeps it); old payload without `hopmap_style`; the group purge of the style table.
Plan U7-2..U7-5 (branch st1-u7, after ST1; phone agent, 2026-12-14). Decisions taken while refining:
- Own choice: SecureStore `own_style` (0..7, default 0), applied to the own marker (key own:self) in solo and in groups, to the phones list and the picker.
- Payload (group only): two optional properties in the position feature properties, next to `_login_hash` and `hopmap_status`: `hopmap_style` (integer 0..7, index in AnimalStyles) and `hopmap_joined` (epoch ms, when this phone joined this group; the only data every reader, including a viewer, has to apply the clash rule the same way). Old apps ignore both; absent or out of range = no wish. A phone that joined before this version records the moment of its first stamp (a later date than the true one; stated in the doc).
- Clash rule (pure `StyleAssignment.resolve`): members ordered by `hopmap_joined` (absent = last), then by key; each wish is granted if the style is still free; the others keep their stored automatic style when free, else the first free; all eight taken: reuse. The loser keeps the choice on its own phone (the picker says "your choice is taken, others see you as X"); its OWN marker is drawn with the style the others see, so that two markers never look the same on one screen.
- Picker: a dialog from a Settings row "My icon" (with the current icon), eight rows (bitmap as on the map, name, "current" mark, taken ones greyed with the note); no new activity.
- Purge: pref keys of a group's style table and hidden phones come from `StyleKeys.purgeKeys(groupId)`, used by clearGroupSession and tested; the own choice (not a group table) survives.

## U8. Trace view: find the position at a given date and time (owner request 2026-12-12)
- [x] U8-1. (done 2026-12-12, dev3, SEEN on the dev phone: the clock icon in the trace panel, the standard Material date picker then time picker; Material 1.12.0 was already a dependency, nothing added, F-Droid unchanged) In "My trace" (the Trace card of the Journal, U1; before U1 exists, on the current trace screen) add one "Find a moment" action (a search/clock icon in the trace toolbar, no new button on the map): it opens the standard Android date picker, then the standard time picker (the platform Material pickers, no custom control, no new library if the app already carries the Material components; check the dependencies first and say if one must be added; F-Droid compatible).
- [ ] U8-2. (code done; SEEN on the dev phone: the date picker disables every day outside the period shown (7 to 12 December enabled, others greyed) and opens on the last day; NOT seen: the refusal message for a time outside the period, only unit tested through MomentFinder.Bounds; the phone turned to landscape during the test, which recreated the screen) The date picker is RESTRICTED to the displayed period: the first and last day of the trace currently loaded in the view (the selected range, e.g. Last 24 h / Last 7 days / date range), days outside are disabled; days without any recorded point are shown as selectable but marked in the result (PROPOSAL: they stay selectable, the result explains); the time picker proposes the first/last time of the first/last day and refuses times outside the displayed period with a plain message.
- [ ] U8-3. (code done; SEEN: the map centres on the closest point, its popup, the line "The closest point is 14 h 24 before what you asked", the activity line and, for a still period, "The phone stayed here from 21:35 to 13:54"; the still-period wording was corrected afterwards (no distance in time, the period reaches its replaced time) and that correction is not seen yet; NOT seen: the two-neighbour gap case, unit tested only; the gap threshold is the existing trace stay minimum setting, no new setting) Result: the map centres on the CLOSEST recorded point in time (filtered trace by default, the raw trace when the raw view is on) and shows it with its popup: the point number, its date and time, the accuracy and the activity at that time (if known), and the distance in time to the requested moment ("12 min before what you asked"). Gap rule: if the requested moment falls inside a gap or a still period, show BOTH neighbours (the point before and the point after, with their times) and say which is the closest and that nothing was recorded in between, with the gap reason when known (F5), so that the owner is never misled by a nearest point that is far in time (setting-free, wording is a proposal).
- [ ] U8-4. (code done, unit tested: exact time, equal timestamps (the last one drawn wins), before the first and after the last, DST 23 h and 25 h days and the nonexistent and doubled hour, the minute that holds the first point; an empty trace keeps the panel with the action disabled and the line "No point recorded in this period", not seen on a device; the trace screen has no raw view, only the filtered trace is searched) Edge cases: empty trace (the action is disabled with the reason), a requested moment before the first or after the last point of the period (refused by the picker), daylight-saving days (local times, the 23 h / 25 h day), a point exactly at the requested time, two points with the same timestamp (the one drawn by the display rules wins), hidden non-GPS or coarse points are not selected unless they are shown.
- [ ] U8-5. (MomentFinderTest 10 tests, including a 30-day trace of 43,200 points answered by binary search; the button has the description "Find a moment" and a 48 dp target; TalkBack and the large font NOT checked) Accessibility and speed: works with TalkBack and a large font; a 30-day synthetic trace answers in well under a second (binary search by time on the sorted trace, no scan); unit tests for the closest-point search (sorted array, ties, before/after, gap detection, DST day) and for the picker bounds; one on-device check with a UI dump (dialogs open, bounds applied, result popup).
- [ ] U8-6. Viewer parity (V-U3): the same action in the viewer's trace panel with a date-time input restricted to the displayed period (the browser's standard datetime control with min and max, no custom widget), the same closest-point and gap rule, the same wording.

## Owner decisions 2026-12-13 (manager, to apply)
- [x] (od2 branch, dev8; tests + default seen on the dev phone) OD-1. Check interval while still (F6-5/F9-6) = 5 minutes: set the default and the Advanced setting default, adjust the battery estimate in the docs.
- [x] (od2 branch, dev8; CLARIFIED by the owner: group never gets the level, the solo status of the own viewer keeps it; tests only) OD-2. Never share the battery level with the group: remove it from the group payload and from the status sentences sent to members (check docs/STATUS-REPORT.md and say what stays for the owner's own solo status); remove any related setting or switch, migrate stored values, tests, WHATSNEW.
- [x] (od2 branch, dev8, phone side; tests only, viewer mirrors itself) OD-3. No 'Not recorded' rows anywhere (phone Days timeline and viewer): a silent period is simply not drawn as a row; the gap reason stays available in the trace view, the find-a-moment answer and the status sentence; keep the stored gap flags in the data (contract unchanged); update docs/DAYS-UX.md, tests, WHATSNEW; the viewer mirrors.
- [ ] OD-4. Viewer: Days tab opens on the calendar (default), list one click away; dot sizes stay four steps; keep the phone's gap wording.
## ST1. Status text only on touch, warning badge, "Here / Probably here" (owner decisions 2026-12-14)
Plan (branch st1-u7, worktree ../hopmap-wt-st1, from main at 0.1.0-beta33; phone agent, 2026-12-14). Decisions taken while refining:
- The map line `tvStatusLine` stops carrying the status sentence. It stays ONLY as the transparency chip "Someone is watching ..." (F6 watch banner): a person being watched must see it without touching anything. The step chip is untouched.
- The sentence goes into the popup (snippet) of the marker: the own marker (key own:self) from the local status, group members from their `hopmap_status` property (same rule as the viewer). A warning badge is drawn into the marker bitmap (AnimalStyles.bitmap with badge) for the problem codes and for "late" (overdue). Markers are MapLibre annotations that TalkBack cannot reach, so the map container gets a contentDescription "Map. <own sentence>" ("Warning: ..." for a problem), refreshed with the status.
- Fresh or late: own phone, late = now past the announced next check (loadNextFixDueTs) plus the contract slack; a reader, late = now past `nextNewsBy`. New keys `status_here_still` (since, checked, source), `status_here_still_nosrc`, `status_probably_still` (since, last check) replace status_still, status_overdue_still, status_own_still, status_own_still_now; status_night_quiet is reworded; `status_overdue` (state not still) and the moving sentences keep their wording. New optional status field `lastFixSrc` (provider of the last fix, no coordinates); absent: the `_nosrc` sentence.
- [x] (dev1, SEEN on the dev phone: no line on the map, popup shows "Here, still since 22:47 (checked 23:22, GPS)."; the watch chip is kept) ST1-1. The status sentence (still, moving, next check) leaves the always-visible map line and appears ONLY in the popup of the marker the owner touches (phone and, in the viewer, V-ST1). The wording of the sentences stays (docs/STATUS-REPORT.md).
- [x] (dev1, SEEN with recording switched off: amber "!" badge and map description "Warning: Recording is switched off ..."; the badge was clipped at the icon edge, corrected in dev2, not re-seen; the other codes are unit tested only) ST1-2. A PROBLEM (no network, no GPS, uploads failing, location off, permission missing, recording off, overdue, battery saver) shows a small warning badge on the marker, visible without touching; the full sentence stays in the popup. No banner.
- [x] (StatusReportTest; the late wording is unit tested, not seen on a device) ST1-3. Wording: "Here, still since HH:MM (checked HH:MM, GPS)." when the last check is within the expected interval; "Probably here, still since HH:MM; last check HH:MM." only when the check is late; the position source (GPS, network, fused) is shown in the popup. Update docs/STATUS-REPORT.md sentence rows, strings, tests; the viewer mirrors (V-ST1) with the same rule (late = past the announced next-news time).
- [x] (StatusReportTest: fresh vs late, source, badge only for problems and late, none for normal; the TalkBack text is the map description, read from the UI dump, not with TalkBack itself) ST1-4. Tests: fresh vs late sentence, badge only for problem codes, nothing always-visible for normal status, TalkBack text of the badge; device check with a UI dump.

## Owner decisions 2026-12-14 (manager)
- q5 no push (checking every 5 minutes stays). q11 default data mode Full. q12 battery and data modes = two separate choices on one Modes screen (Priority 3, M1-M3). q10 (default battery preset) stays open until the day-long battery measurement. U7-2..U7-5 (My icon picker shared with the group) are in the next batch.
## U9. Trace view: a newly recorded point must not move the camera (owner request 2026-12-18) - DONE on branch bf-fixes-main (dev6). Main already had "frame once" (UI-A3b-11, traceFramed); U9 adds CameraPolicy, the guard in drawLastKnownOwnPosition and the re-tap of the trace button
Owner: "In trace mode, I don't want the map to zoom on a newly acquired position. That behaviour belongs to the live view only."
Cause (manager, from the code): in trace mode every new point (poll at `MapActivity.kt` ~753, manual refresh ~935) calls `redrawTrace()`, and the trace branch of the drawing code (~1611) calls `moveCamera(newLatLngBounds(...))` on every redraw. It does NOT check `userMovedCamera`, even though its comment says "unless the user panned/zoomed manually". So the view jumps while the owner looks at a part of the trace.
- [x] U9-1. (dev6, ui/CameraPolicy.kt on top of traceFramed) In trace mode, fit the camera to the trace only ONCE: when trace mode opens (or the displayed period/range changes, or the owner asks for it). A live redraw caused by a new point only adds the point to the line, heatmap and timeline and keeps the camera as it is (centre and zoom), whether or not the owner has panned.
- [x] U9-2. (dev1) Auto-follow (recentre plus zoom 15 on the new own position) stays in the live view only, with its existing `userMovedCamera` rule. Leaving trace mode for live restores follow as today (the focus button re-enables it).
- [x] U9-3. (dev1: drawLastKnownOwnPosition, drawPoints and renderHeatmap all go through CameraPolicy; the focus button is live-only) Check that no other path moves the camera in trace mode: the U8 "Find a moment" centring is the only allowed one, because the owner asked for it.
- [ ] U9-4. (JVM CameraPolicyTest done, 5 tests; on-device: panned view kept while idle, but no new point arrived in 5 min, so NOT ticked; checklist bf-t1) Tests: a JVM test of the camera decision (trace + initial open = fit; trace + new point = no move; live + new point + not moved = follow; live + user moved = no move), and an on-device check on the dev phone: open My trace, pan or zoom, wait for or force a new fix (refresh), and see that the camera stays put. WHATSNEW entry.
- [ ] U9-5. (NOT done here: separate repo, to be handed to the hopmap-viewer agent by the manager) Viewer parity (V-U4): if the viewer's trace panel refits or recentres on each new point, apply the same rule (fit once, then never move on a new point).

---

# PRIORITY 3 (LATER, not started) - Use modes: battery, free fixes from other apps, data (owner idea 2026-12-12)

Do not start before the Priority 0b bugs (battery proxies fixed and measured by the owner on a full day, checklist d3) and Priority 1b are done: the numbers of the day-long measurement decide the preset values below. Rule: the owner sees TWO simple choices; every underlying value stays an Advanced setting, and changing one of them marks the mode as "Custom".

## M1. Battery modes (economical / accurate)
- [ ] M1-1. Two presets that set the update frequency of every activity at once: PROPOSAL (values to confirm with the owner's measurements): ECONOMICAL = stopped every 15-30 min with night mode (after 60 min still, 15 min or longer), walking every 3-5 min, vehicle every 60 s with NO continuous GNSS (distance-based), upload slot 15 min, watch lease 20 s fixes kept; ACCURATE = stopped every 5-15 min, walking 1-2 min (today's defaults), vehicle 15-30 s with continuous GNSS 5-10 s (F3-2 relaxation kept), upload slot 5 min. The shipped default stays today's behaviour until the owner picks (PENDING decision: which preset is the default on a new install).
- [ ] M1-2. One screen "Battery mode" (two radio choices plus a one-line estimate of the effect, measured from the hourly counters: expected GNSS minutes and wake-ups per hour); "Custom" appears by itself when an Advanced value differs from the chosen preset; "Reset advanced settings" returns to the chosen preset; the preset is stored and applied by the existing settings (no new code path in the recording loop).
- [ ] M1-3. Tests: each preset sets exactly the documented values; Custom detection; migration of existing installs (their current values become Custom or the nearest preset, never silently changed).
- [ ] M1-4. Measure each preset on a full day on the dev phone (batterystats commands of F1-4 and the F9-7 counters) and write the numbers in WHATSNEW; the day-long check on the beta phone stays an owner test.

## M2. Free fixes while another app (navigation) uses the GPS
- Facts (manager, 2026-12-12): Android delivers to a listener on the PASSIVE provider every location that another app obtains, at no extra GNSS cost to us (the app already uses borrowed fixes: FixReuse, the `borrowed` counter); the system also reports when the GNSS engine starts or stops (`GnssStatus.Callback` onStarted/onStopped, API 24+) without saying which app; no extra permission beyond the existing location permission; such fixes arrive about every second, so they must be thinned.
- [x] M2-1. (SM-C) Add a passive listener (minTime and minDistance chosen per movement state, thinned to the recording interval of the ACCURATE preset or better) while the GNSS engine is on; every fix goes through PositionAcceptance/PositionGate (F2) like any other; nothing is requested from the GNSS by HopMap itself.
- [x] M2-2. (SM-C; no `GnssStatus` listener: it would call every second while a GPS runs, and the passive listener alone tells what is needed) Behaviour: while another app holds the GNSS (detected by GnssStatus start/stop and by passive fixes arriving), HopMap may record at the higher rate (setting: "Use the GPS when another app already runs it", default on in ACCURATE, on in ECONOMICAL too since it is free); stop the extra recording when the GNSS stops.
- [ ] M2-3. (SM-C: counters and the restricted registration are done, the measure on a phone is still to do) Cost check: the passive listener must not wake the CPU more than the borrowed fixes do today: measure the wake-ups per hour with and without it (UsageStats counters: passive fixes seen, kept, thinned) and keep the listener registered only when it brings benefit (for example registered only in WALKING/VEHICLE states or when a GNSS start was seen); document the result honestly (if the saving is small, say so).
- [x] M2-4. (SM-C, docs/ARCHITECTURE.md section 7) Privacy: HopMap knows that the GNSS is on, not which app uses it, and stores nothing about it; say it in the privacy notes.

## M3. Data modes (minimum vs full)
- [x] M3-1. (SM-D; the estimates were not measured and are not shown) Two presets, independent of the battery mode: MINIMUM ("find my phone") = only the latest position, the status sentence and the watch request answer (pos.bin, status.sealed, watch check); no history files, no viewer copy, no day summaries, no parking file; the phone keeps its full local trace, Days and Stats on the phone are unaffected; the desktop viewer shows the last position and status only. FULL ("webapp with history") = history, viewer copy (base plus deltas), day summaries and parking if their own switches are on, as today. Estimated traffic (manager, from the counters of the exports, to be measured): MINIMUM about 1 MB a day or less (a 1.2 KB position every 5 minutes is about 0.35 MB a day plus checks), FULL a few MB a day with the small-files layout (owner target q2: under 5 MB a day); both numbers are measured and shown to the owner, not promised.
- [x] M3-2. (SM-D, without the estimate) One screen "Data mode" (two choices, the estimate in one line, what the viewer will show in each); in MINIMUM the existing switches for summaries and parking are shown disabled with the reason; the viewer shows a plain line explaining what it receives ("This phone shares only its last position").
- [x] M3-3. (SM-D) Both modes interact cleanly with the battery mode: fewer uploads also lengthen the radio-off time; the UI shows the two choices side by side on one screen "Modes" (battery and data), nothing else.
- [x] M3-4. (SM-D) Tests: nothing but the minimum files is written in MINIMUM (in-memory WebDAV); switching FULL to MINIMUM removes or stops updating the history and viewer copy files and says what happens to the old ones (the owner may delete them; best-effort removal is explained like the days upload switches); migration of existing installs (keep FULL).
- [ ] M3-5. Viewer (V-M1): read the declared data mode when present (a small field in status.sealed, contract in docs/STATUS-REPORT.md) and show the right explanation; never show "no history" as an error.

## Open decisions for the owner
- q10. Default battery preset on a new install (accurate or economical), after the day-long measurement.
- q11. Default data mode (full today; minimum for a user who only wants "find my phone").
- q12. Whether the two modes are one combined choice (for example "Find my phone only") or two separate ones (proposed: two separate, shown on one screen).

# PRIORITY 3b (LATER, PARKED, do not start) - Publish on F-Droid (and so in App Lounge), then on Google Play (owner decision 2026-12-27)

**Parked by the owner: tracked only. No agent starts any item below until the owner comes back to it.**

Findings (manager, 2026-12-27): App Lounge (/e/OS) has no documented developer submission. It lists open source apps from the F-Droid catalogue, commercial apps from Google Play, and a curated list of web apps ([doc](https://doc.e.foundation/os/apps/app-lounge/)). Recommended route: F-Droid. No F-Droid build has been tried yet.

- [ ] FD-1. OWNER DECISION, signing. (A, recommended) reproducible build, so F-Droid ships the APK with our own signature; (B) F-Droid signs with its key, and beta users must uninstall first (risk of losing local data). In both cases, check which key signs the published betas (`docs/RELEASE-BETA.md` says the debug key) and move to a proper release key, with a backup, before the first stable version. Plan how beta users keep their data if the key changes.
- [ ] FD-2. Project age: F-Droid asks for about 6 months of public development, with exceptions ([policy](https://f-droid.org/en/docs/Inclusion_Policy/)). The GitHub repository dates from 2026-11-27, so about end of May 2027 unless an exception is accepted.
- [ ] FD-3. Store texts in `fastlane/metadata/android/` (en-US, fr-FR): short and full description, icon, screenshots, changelog per versionCode.
- [ ] FD-4. Check that every dependency, transitive ones included, is free software and comes from an accepted Maven repository; list possible F-Droid anti-features (map tiles, Murena servers).
- [ ] FD-5. Tag a first stable release (F-Droid is for stable versions only, see `docs/RELEASE-BETA.md`).
- [ ] FD-6. Fork `gitlab.com/fdroid/fdroiddata`, add `metadata/io.github.vipemee.hopmap.yml`, run `fdroid lint` and `fdroid build`, open the merge request ([guide](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/)).
- [ ] FD-7. Once on F-Droid, check that HopMap appears in App Lounge; if not, report it to the e Foundation.

**Second route: Google Play, after F-Droid.** Reason: F-Droid is not a usual way to install an app for a standard Android user (owner, 2026-12-27). Cost: US$25 once per developer account, not per app ([guide](https://support.google.com/googleplay/android-developer/answer/6112435?hl=en)). Check all the rules again before starting.

- [ ] GP-1. Signing, decide together with FD-1: use the same key on both stores so users can move between them without uninstalling. This needs reproducible builds on F-Droid, and giving Google our own key (Play App Signing) instead of letting it generate one.
- [ ] GP-2. OWNER: create the developer account (US$25, identity check; decide which name and contact details are shown publicly).
- [ ] GP-3. OWNER: closed test, required for new personal accounts: at least 12 testers, opted in for 14 days in a row ([rule](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en)).
- [ ] GP-4. Raise `targetSdk` (34 today) to the level Play requires, 36 or more according to `docs/RELEASE-BETA.md`, and retest background work on the phone.
- [ ] GP-5. Background location: justification, demo video and privacy policy for Google's review. Main risk of refusal for HopMap.
- [ ] GP-6. Data safety form (shared location, end-to-end encrypted) and store page, reusing the texts of FD-3.
- [ ] GP-7. Check Google's developer identity checks for apps installed outside Play on certified phones: possible effect on F-Droid installs and on the APK betas.
- [ ] GP-8. OWNER DECISION: publish FrogTick first as a trial, since it does not use location?

If HopMap uses `pond-kit` by then, F-Droid needs it as a git submodule or as a published Maven artifact. The same applies to FrogTick.

---
# PART A — FindMe Android app

## A0. P0 fixes — stability ("App not responding"), data loss

### A0-1. Main ANR cause: the sync alarm receiver holds its broadcast for minutes
- **Code:** `sync/SyncScheduler.kt:43-113` (SyncReceiver).
- **What happens:**
  - `goAsync()` is called first, and `finish()` is only called after a full daemon cycle. That cycle includes accelerometer and step sampling (2 s + 2 s), a location fix (up to 15 s), several WebDAV calls (20 s OkHttp timeouts, no overall limit) and MLS work.
  - Then **l.77-107** deliberately waits `AdaptiveInterval.next()` for significant motion: **5–15 min when stopped**.
  - Android's broadcast limit is about 60 s (10 s in the foreground), so this ends in an ANR. The process is killed, which also kills the location service; that explains the `recording_gap` events.
- **Made worse by:**
  - the alarm being re-armed on every service cycle (`LocationForegroundService.kt:146, 288`);
  - the stopped heartbeat every 1–2 min;
  - `setAlarmClock` (l.419), which breaks Doze and shows an alarm icon.
- **Fix:**
  1. Remove the significant-motion wait from the receiver. Arm a wake-up `TYPE_SIGNIFICANT_MOTION` trigger from the service instead.
  2. Put the receiver's work inside `withTimeout(25 s)` and always call `finish()` after it. Better: hand the work to a short-lived FGS or JobScheduler/WorkManager.
  3. When `LocationForegroundService` is running, the receiver returns immediately and the service stops arming alarms.
  4. Replace `setAlarmClock` with `setAndAllowWhileIdle` or an inexact window.

### A0-2. Whole traces stored in EncryptedSharedPreferences
- **Code:** `auth/SecureStore.kt:337-383` (`appendTracePoint`), plus `logEvent` (l.466) and the outbox.
- **What happens:**
  - Every fix decrypts, parses, deduplicates and re-encrypts the **whole** 30-day trace JSON, then rewrites the whole prefs file. This happens up to 3–4 times per point (service l.163/229, `GroupSync.kt:83`, `SoloSync.kt:152`).
  - `apply()` writes are flushed **on the main thread** in `QueuedWork.waitToFinish()` (activity stop, service start), which causes ANRs.
  - The same file also holds the app password, the MLS states and the pairing key, so first access (`prefs()` l.95-112, under a lock) is slow on cold starts.
- **Fix:**
  - Move the trace, event log and outbox to **Room/SQLite** (SQLCipher, or per-row AES-GCM with a Keystore key) as **append-only** storage.
  - Write each point once per cycle.
  - Keep encrypted prefs only for small secrets. Migrate away from the deprecated `security-crypto` (Tink + Keystore, or DataStore + Tink).

### A0-3. MLS state is not saved after epoch changes (group breakage)
- **Code:** `saveMlsState` is called only on create/join: `HomeActivity.kt:276, 367, 469` and `SyncScheduler.kt:163`. It is never called after:
  - `processRelayedMessage` (`GroupSync.kt:209-219`)
  - add-member commits (`GroupAdminActivity.kt:272`)
  - `removeMember` (l.319)
  - `encryptApplicationMessage`
- **Effect:**
  - After any restart (frequent, because of A0-1) the engine is back at an old epoch.
  - The relayed commit is skipped forever, because its ETag is already cached. Members get stuck and can't decrypt.
  - Admin add/remove commits are lost.
  - *(verify with mls-kmp)* Sender-ratchet generations may be reused, which would mean AES-GCM key/nonce reuse.
- **Fix:**
  - Persist `exportState()` atomically right after **every** state-changing call, under the engine lock.
  - Mark an ETag as processed only after the state is saved.
  - Rewrite `MlsKmpEngineTest.kt:84-110`, which currently enshrines the limitation, into a persistence test.

### A0-4. Solo MLS group may be recreated after a restart *(verify at runtime)*
- **Code:** `SoloSync.prepare` (`SoloSync.kt:99-130`).
- **What happens:**
  - If `config.bin` can't be decrypted, the code treats the solo group as non-existent and calls `createGroup`, overwriting config.bin.
  - The code itself says its own blobs become unreadable after a state restore, so this probably happens after every restart. Earlier history becomes undecryptable.
- **Related race:** both `FindMeApp.kt:120-129` and `prepare` (l.83-96) can assign `MlsEngines.soloEngine`.
- **Fix:**
  - Distinguish "missing" (404) from "undecryptable".
  - Never overwrite when the file is merely undecryptable.
  - Use a single engine initialisation (`Mutex`/`lazy`).

### A0-5. Only one MLS engine and one state, but the UI allows several groups
- **Code:** `MlsEngine.kt:62`, `SecureStore.kt:49`, `HomeActivity.kt:103-150, 353-367`.
- **Effect:** creating, joining or switching groups overwrites the previous group's state, so earlier groups become cryptographically dead.
- **Fix:** keep an engine and a persisted state **per groupId**. Until then, hide multi-group in the UI.

### A0-6. Leaving a group regenerates the device memberId
- **Code:** `clearGroupSession` removes `KEY_MEMBER_ID` (`SecureStore.kt:1060`). That key is shared with `getOrCreateMemberId` (l.266-270).
- **Effect:** the solo folder `FindMe/solo/<memberId>` changes and the old history is orphaned.
- **Fix:** use a separate key for the stable device id, plus a migration.

### A0-7. Other main-thread work (ANR when the UI is in use)
- **`MapActivity.kt`:**
  - l.605-629: the 45 s trace poll decrypts and parses the trace on `Dispatchers.Main`.
  - l.886-892 `showTrace`, l.738-742.
  - l.941-1041 `drawHeatmap`: **one Polyline annotation per segment**.
  - l.646 `logEvent` on main.
  - **Fix:** load and parse on IO, build the geometry off the main thread, render with a single `GeoJsonSource` + `LineLayer` (data-driven colour). Cache settings in memory.
- **`SettingsActivity.kt:289-291`:** the diagnostic export (2 MB log + traces, `toString(2)`) runs on the UI thread. Move it to IO and show a progress indicator.
- **SecureStore reads in `onCreate`/`onResume`:** `HomeActivity` (≈20 call sites), `SettingsActivity` l.494-553 (≈25 loads, plus a save on every keystroke), `AccountActivity`, `GroupAdminActivity`. Load them through a ViewModel on IO.
- **`FindMeApp.kt`:**
  - l.94: `System.loadLibrary("maplibre")` (13 MB) runs on every process start, including alarm wakes. Load it lazily in MapActivity.
  - l.66-83: the "watchdog" runs on the main looper, so it captures its own stack. Replace it with `ApplicationExitInfo.getTraceInputStream()` (API 30+) to collect real ANR traces at the next start.

### A0-8. Foreground service robustness
- **Code:** `LocationForegroundService.kt:77-111`.
- **Problems:**
  - `onCreate` builds `MovementDetector`, which reads SecureStore on main, **before** `startForeground`.
  - Exceptions from `startForeground` are rethrown, which crashes the app (Android 12+ `ForegroundServiceStartNotAllowedException`, Android 14 `SecurityException`).
  - l.117-123: if the MLS engine isn't ready yet (cold sticky restart), the service **stops permanently** (B1).
- **Fix:**
  - Call `ServiceCompat.startForeground(…, FOREGROUND_SERVICE_TYPE_LOCATION)` first thing.
  - Catch the exception and `stopSelf`.
  - Await engine init instead of exiting.
  - Consider `START_NOT_STICKY`.

### A0-9. History upload: quadratic traffic and data loss
- **Code:** `PublishSerializer.appendHistPoint` (`PublishSerializer.kt:208-234`).
- **What happens:**
  - Each point does a GET plus PUT of the **whole day's file**.
  - Any GET error is treated as 404, so a transient error **overwrites the day file with a single point**.
  - `SoloSync.backupLocalTrace` repeats this per point on the first login.
- **Fix:**
  - Only a real 404 means "empty".
  - Use `If-Match` ETags.
  - Store one file per hour or per batch (also reduces the metadata leak, see A1).

### A0-10. Other bugs
- `WebDavClient` builds **a new OkHttpClient per instance** (`WebDavClient.kt:49, 64-71`): no connection reuse, a TLS handshake every time. Use one shared client.
- Unsynchronised read-modify-write in `appendTracePoint`, `enqueuePendingPosition`, `logEvent` and `addGroupSession`, called from 3–4 threads, so points and events are lost. This disappears with Room (A0-2) or a single writer.
- `MapActivity`:
  - `mapView.onDestroy()` is never called (native leak on every rotation).
  - The MapView is created in `doOnPreDraw`, so its `onStart`/`onResume` are missed.
- In the service, `speedAgeMs` is always about 0 (l.183 then l.191), so old speeds count as fresh.
- After an error, the service calls `getFreshLocation` a second time (l.275): another 15 s.
- `SettingsActivity.confirmDeleteTrace` uses an unscoped `CoroutineScope` (l.421).
- Logout (`AccountActivity.kt:93-98`):
  - no confirmation;
  - doesn't stop the service or alarms or reset the engines;
  - doesn't revoke the app password (`DELETE /ocs/v2.php/core/apppassword`);
  - wipes the local trace, which ADR 17 calls the primary store.
- Pairing (the Android side of the viewer bug, see W0-2):
  - The deep-link path never calls `Pairing.publishIdentityPub` (`SettingsActivity.kt:208, 250-256`), so the viewer waits forever. Fix: publish at the start of `completePairing` (`Pairing.kt:195`).
  - The 20 s wait (`Pairing.kt:219`) is too short; use 60 s.
  - Auto-detect counts `phone-pub.json` as a pending request (`Pairing.kt:208`), so the "no file id" path always fails.
  - The TTL check accepts a `createdAt` in the future.

## A1. P0/P1 — E2E encryption & security

| # | Problem | Fix |
|---|---|---|
| A1-1 | **Desktop pairing can be intercepted by the server (MITM)**: the phone key is fetched from server-writable `phone-pub.json`; a substituted key plus a 6-digit code can be brute-forced offline. The fingerprint is shown *after* the trace has been sealed. | Redesign: the QR carries the viewer's ephemeral X25519 key plus a 128-bit secret; the phone encrypts back to it, which removes `phone-pub.json`. Bind the metadata as GCM AAD. Confirm fingerprints *before* sealing. |
| A1-2 | **A `findme-pair://` deep link silently completes pairing** (exported SettingsActivity). | Accept the code only from the in-app scanner, and always show a confirmation. |
| A1-3 | **Positions are not bound to the MLS sender**: `decryptApplicationMessage` returns `.content` only (`MlsKmpEngine.kt:112`). Every member can write `pos/<other>.bin`, so a member can forge or hide another member's position. | Return the sender leaf. Require sender == file memberId == entry in the committed member map. |
| A1-4 | **Join verification by `sha256(login)` can be defeated**: any member can write `keypackages/<hash>.bin` (shared folder, perms 15). | Check the file owner (`oc:owner-id` via PROPFIND) == expected uid. Put the uid in the MLS credential. |
| A1-5 | **The joiner accepts any Welcome in `mls/`** (`GroupRepository.kt:253-266, 316-321`), so it can be pulled into an attacker's group. | Check `groupId == invite.groupId` before accepting. |
| A1-6 | **Fuzzy account resolution** (`resolveAccountUid` l.151-158, `contains` / first suggestion): "bob" can resolve to "bobby". | Require an exact uid or e-mail match, and confirm the resolved display name. |
| A1-7 | **Invite link shows no inviter, no group and no server**. After Accept, the position is published automatically. | Show `uidOwner` and the group name. Require an explicit per-group "share my position". |
| A1-8 | **No safety numbers**; `MlsGroupPolicy.Permissive`. | Per-member safety number and QR verification, a warning when a key changes, the MLS epoch authenticator for group-wide comparison, strict policy *(verify what Permissive relaxes)*. |
| A1-9 | **`guardPath` uses `contains("/FindMe")`**, so `/FindMeX/` and `/FindMe/../Documents` pass (the ADR 18 claim is overstated). | `URI.normalize()` plus an exact segment prefix. Never trust PROPFIND hrefs without checking them. |
| A1-10 | **Personal data in `findme.log`**, which is copied to public Download/ on crash: logins, shared uids, WebDAV URLs, Login Flow token URLs, QR contents (`SettingsActivity.kt:189`). | Redact or hash. Never log QR contents or tokens. Keep the log in private storage; export only on request. |
| A1-11 | **Legacy `keystore.sealed`** (sealed with the Murena password, i.e. offline brute force of the account/SSO password) may still be on servers. Docs and the `account_benefits` string still promise it. `keystore.sealed.viewer`, `pairing/*`, `config.bin` and old `solo/<id>` folders are not deleted by "Delete all my trace". | Delete them on upgrade and on "delete all". Add "Unpair". Warn that Nextcloud **versions and trash** keep ciphertexts (or purge them via the trashbin DAV). |
| A1-12 | **Metadata leaks**: the same memberId in every group and in solo; write cadence reveals the motion state; the size of the daily file reveals the fix count; KeyPackage names use an unsalted `sha256(login)`. | Per-group pseudonymous ids, padding to fixed buckets, fixed-cadence batched uploads, salted hashes. |
| A1-13 | **The LoginFlow WebView allows any HTTPS host and has no URL bar.** | Allow-list the server and SSO hosts, and show the host. |
| A1-14 | **`docker-compose.yml:25` uses image `docker.io/binwieder/ntfy:latest`**. The official image is `binwiederhier/ntfy`, so this is a typo or typosquat risk, and it is unpinned. | Fix the name and pin a digest. |

### Signal-inspired roadmap (P2)
- **Safety numbers and QR verification** per member, with a "key changed" warning (A1-8).
- **Disappearing positions:**
  - Retention is enforced by everyone.
  - A **time-boxed share** (15 min / 1 h / 8 h / until I stop), as in WhatsApp.
- **Reduced precision per group:** rounded coordinates or a geohash.
- **Forward secrecy and post-compromise security:**
  - A periodic self-update commit (daily or every N messages).
  - Delete old epoch secrets; keep `decryptFormerEpoch` only within a bounded window.
- **Padding and fixed cadence:** Signal pads messages, and sealed sender has no WebDAV equivalent, so minimise what file names, sizes and timing reveal (A1-12).
- **Linked devices** as separate MLS leaves, added through a QR with an ephemeral key, as Signal does with Linked Devices. Never copy keys.
- **Post-quantum:**
  - mls-kmp supports only ciphersuite 0x0001 (X25519/AES128/Ed25519).
  - Track `draft-ietf-mls-pq-ciphersuites` (ML-KEM-768 + X25519 hybrid).
  - Design ciphersuite agility now: location *history* is exposed to harvest-now-decrypt-later.
- **At-rest security:** Keystore-wrapped database, `dataExtractionRules` (API 31+), optional app lock.
- **Publish a threat model** that says what Murena sees (account, IP, timing, sizes), and seek an external crypto review.

## A2. P1 — Location accuracy, latency and battery

How it works today:
- One `getFreshLocation` per cycle: fused (GMS or microG) HIGH_ACCURACY 5 s, or raw `requestSingleUpdate` GPS+NETWORK, with a 15 s timeout.
- A fix "qualifies" only if it has **speed AND bearing** and accuracy < 20 m.
- **The passive provider is never used.**
- States: STOPPED / WALKING (≥ 0.5 m/s) / VEHICLE (≥ 3 m/s). Upgrades need 60 s, downgrades need 300 s.

Problems and fixes:
1. **Requiring a bearing to qualify:** a stationary phone never qualifies, so the GPS stays on for 5–15 s every cycle. Drop the bearing requirement, and require speed only when moving.
2. **Trip start detected late:**
   - From STOPPED, confirming a move needs a second evaluation 5–15 min later.
   - Fix: when the candidate state is higher than the current one, schedule the next cycle at the candidate's interval (about 30 s).
3. **The GPS is switched on and off for up to 15 s per cycle.** Without assisted GPS (common on degoogled phones), the time to first fix is longer than that.
   - In VEHICLE mode, keep **one continuous request** (about 5–10 s interval, 20–50 m minimum distance) with `setMaxUpdateDelayMillis` batching, and upload once per batch.
4. **Use `PASSIVE_PROVIDER` (free: reuses Google Maps / OsmAnd / Strava fixes):**
   - Register it permanently with a `PendingIntent`.
   - If a passive fix of 30 m or better arrived within the current interval, **skip your own active fix**.
   - This answers your question: **yes**, the app can reuse GNSS fixes produced for other apps. On /e/OS, microG's network fixes also come through the platform NETWORK provider.
5. **Remove `play-services-location`.** It is proprietary, blocks F-Droid and contradicts "no Google". Use instead:
   - `LocationManagerCompat`
   - `LocationManager.FUSED_PROVIDER` when present (AOSP, API 31+)
   - otherwise GPS + NETWORK. On /e/OS, NETWORK = microG + BeaconDB.

   microG's fused client has known bugs with stale fixes (GmsCore #3035, #2949), and CoMaps disables it by default. If you keep it, put it in a separate flavour and cross-check its fixes against GPS. Reference design: the Traccar Client SDK, released July 2026 (FLP if present, LocationManager otherwise, a `preferPlatformProviders` flag). `requestSingleUpdate` is deprecated, so use `getCurrentLocation`.
6. **Battery:**
   - The stopped heartbeat every 1–2 min (a Doze-breaking alarm plus 3–5 HTTPS calls on new TLS connections) is probably **the largest drain**. Default it to 15 min or more, cache `findAccountBase` and `SoloSync`, and share one OkHttpClient.
   - The accelerometer runs continuously on the main looper in the service. Replace it with the wake-up significant-motion trigger plus batched sampling only when needed.
   - The map re-downloads every member file every 45 s. Use ETags / `If-None-Match`.
   - Coroutine `delay` stalls in deep sleep (no wakelock), so cycles overlap with alarms. Use a single scheduler.
   - The heartbeat re-stamps old coordinates with "now" (`Heartbeat.kt:17-27`). Send `last_fix_ts` separately so a phone without a fix doesn't look fresh.
7. **Smoothing:** a constant-velocity Kalman filter (accuracy as measurement noise) plus speed and impossible-jump rejection. Merge it with `PositionPolicy`, and remove the unused `PositionFilter.kt`.
8. **Not recommended:** `GnssMeasurementRequest.setFullTracking` (dual-frequency L5). It disables GNSS duty cycling for the whole device and costs much more power. Use `GnssStatus` for diagnostics only.

How others do it:
- **Life360:** geofence and Wi-Fi/cell when stationary; GPS only after motion is detected.
- **OwnTracks:** Quiet/Significant/Move modes plus passive.
- **e-mission/OpenPATH:** an exit geofence duty-cycles tracking; explicit high-frequency duty cycling *increased* drain.
- **Garmin UltraTrac:** sparse GNSS plus dead reckoning.
- **GPSLogger:** a "passive" mode that borrows fixes from other apps.

## A3. P1 — Motion type detection (walk, run, bike, vehicle…), no Google

Constraints:
- AOSP has **no public activity-recognition API**.
- **microG does not implement Activity Recognition** (GmsCore #2539 is open).
- So the app has to do it itself. Today running and cycling are classified as **VEHICLE** (threshold 3 m/s).

Proposed hierarchical design, cheapest signal first:
1. **STILL:**
   - No GNSS.
   - A wake-up `TYPE_SIGNIFICANT_MOTION` trigger (or `TYPE_MOTION_DETECT`/`TYPE_STATIONARY_DETECT` if present).
   - A passive listener.
   - A slow heartbeat.
   - Optional: `addProximityAlert` around the last position, with hysteresis.
2. **On wake:**
   - Read the `TYPE_STEP_DETECTOR` cadence, plus 10–20 s of accelerometer at 25–50 Hz **batched in the sensor hub** (`maxReportLatencyUs` ≈ 10 s).
   - Steps at 1.4–2.2 Hz means **walk**; above 2.5 Hz with high impact means **run**.
   - High vibration with no steps means a bike or vehicle candidate.
3. **Confirm with speed** (network fix, then GNSS):
   - under 7 km/h: walk
   - 10–30 km/h with no steps and a pedalling periodicity: **bike / e-scooter**
   - over 30 km/h: **vehicle**
   - over 250 km/h, or altitude/pressure profile: plane
4. **Optional on-device ML** (LiteRT/TFLite, runs offline, FOSS-friendly):
   - A model trained on the **SHL dataset** (still/walk/run/bike/car/bus/train/subway, about 86–95% F1 on 60 s windows).
   - Ready-made models: `PhilippMatthes/tmd` (check the licence).
   - Run it only in the ambiguous moving state.
   - Barometer: detects tunnels and subway.
5. **Hysteresis:** N agreeing windows before switching state. Map each state to a location strategy:
   - still: passive only
   - walk: 2–5 min balanced
   - run/bike: 30–60 s GNSS
   - vehicle: continuous GNSS with batching
6. Add `ACTIVITY_RECOGNITION` permission handling (needed for the step sensors on API 29+). Add per-mode markers on the map and per-mode segment colours in the trace.

## A4. P1 — UX

1. **Members can't be identified on the map** (an emoji plus a time). Show a name, colour or initials, and a member list.
2. **Excluding a member is effectively impossible:** it needs the full 32-hex id typed by hand, the member list is never updated after approvals, and there is no confirmation. Build the list from `engine.memberIds()` plus the uid map, with an "Exclude" button per row and a confirmation.
3. **The join flow is long, and the admin isn't notified of pending requests.**
   - Auto-approve requests that match a declared member.
   - Show a "join pending" status card.
   - Restore "copy invite link". `no_mail_app` points to an action that no longer exists.
   - Consistent wording: login vs e-mail.
4. **First launch stacks 4 dialogs** (onboarding, permission, welcome, tour). Sequence them, with a prominent disclosure **before** asking for background location.
5. **OnboardingChecker:** one row per missing item, each with its own action and live status. "Don't show again" must not hide critical problems.
6. **Recording and sharing are coupled in one FAB.** Separate "record my trace" from "share with <group>", and show a "sharing with X" banner.
7. **Map:**
   - "Live" hides the other members.
   - Auto-follow resets the zoom to 15.
   - Grey out stale positions by age.
   - De-emphasise multi-km accuracy circles.
   - The trace panel's hard-coded colours break dark mode.
8. **Accessibility:** 22 dp status icons (use 48 dp), Toasts (use Snackbar/inline), list rows without a role or ripple.
9. **i18n:** about 51 hard-coded strings and only English. Add `values-fr`, and show friendly error messages instead of raw `e.message`.
10. **Settings:**
    - 20 raw engineering fields, saved on every keystroke (typing "15" saves "1"). Move them to an "Advanced" screen with validation, sliders and "reset".
    - Retention never reaches `config.bin` or the other members.
11. **Misleading copy:** the tour points to wrong button positions, `account_benefits` describes a removed feature, `delete_all_trace_confirm` overpromises.
12. **Empty states:** replace the "No positions yet" Toast on every refresh with an overlay. Pending-join errors are silently swallowed.

## A5. P2 — Dead / legacy code, build hygiene

- **Remove the legacy public-link design** (ADR 19 replaced it): `DavMode.PUBLIC_LINK`, `GroupSession.publicToken/publicPassword`, `DavCredentials.PublicLink`, the PUBLIC_LINK branch in `GroupSync.forSession`, the `InviteLink` token/pw parameters, and the public.php branch of `guardPath`.
- **Functions with no call sites:**
  - `WebDavClient.createPublicShare`, `publicBase`, `listOutgoingShares` / `OutgoingShare`
  - `MlsEngine.exportKeyPackage`
  - `SoloSync.publishSealedTrace`
  - `Pairing.listPendingPairingIds` (or use it to fix the auto-detect bug)
  - `SecureStore.loadPairingIdentityPub`, `removeExpectedMemberEmail`
  - `GroupRepository.countPendingKeyPackages` (wrong file names)
- **Unused classes:** `location/PositionFilter.kt`; the unused HandlerThread in `SignificantMotionWatcher` (l.47).
- **Unused values:**
  - `CreatedGroup.keyPackage`: a KeyPackage is generated for nothing.
  - `Invite.server` is parsed but ignored, so cross-server invites fail silently.
  - `OnboardingChecker.KEY_DISMISSED`.
- **Wrong KeyPackage names:** `leaveGroup` and `removeMember` delete `keypackages/<memberId>.bin`, but the files are named by emailHash.
- **Unused imports** in MapActivity, SettingsActivity, Pairing and MlsKmpEngine.
- **Unused resources:**
  - Drawables: `ic_check`, `ic_paste`, `ic_refresh`, `status_dot_ko`.
  - 17 strings: clipboard and copy-invite leftovers, among others.
- **Stale or misplaced KDoc:** GroupRepository l.355-361, SettingsActivity l.35-44 and 573, MapActivity l.274 and 502-505, HomeActivity l.319-322. Also French comments (build files, PositionFilter, SoloSync, LoginFlowActivity, MurenaClient, server/docker).
- **The `MlsEngine` interface has a single implementation**, and callers downcast it. Keep it only if it gains the per-group and sender-identity API (A0-5, A1-3).
- **`server/` + `docker/`** are a stub (`/api/health` only, `TODO(MVP)`). Move them to a `v2` branch, or at least fix the ntfy image.
- **Build:**
  - **targetSdk 34 → 35/36** (Play requirement).
  - compileSdk 37 with AGP 8.5 needs a suppression flag: upgrade AGP.
  - Kotlin 1.9.24 plus `-Xskip-metadata-version-check` to consume mls-kmp built with Kotlin 2.4 is fragile: upgrade to Kotlin 2.x.
  - **`proguard-rules.pro` is missing**, while minify is on, so there are no keep rules for mls-kmp, zxing or org.json (risk of release-only crashes).
  - **The release is signed with the debug keystore** (`build.gradle.kts:24-36`, CI `DEBUG_KEYSTORE_B64`). Use a dedicated key, and fail the build if it is missing.
  - versionCode 25 ≠ versionName beta26.
  - Build a GMS-free `fdroid` flavour.
- **TODOs:** only 3, all for UnifiedPush/V2 (`build.gradle.kts:98`, `AndroidManifest.xml:115`, `server/src/index.ts:41`). There is no FIXME, HACK or XXX.
- **Tests:**
  - Add: GroupRepository join/approve/remove, GroupSync, `InviteLink.parse`, `guardPath`, pairing auto-detect, multi-group, MLS persistence.
  - `SealedKeyTest` covers a path the app no longer uses.
- **Docs:**
  - ARCHITECTURE, BACKEND-WEBDAV and the README still describe public links and a group `hist/`.
  - DECISIONS has two ADR "15"s and ADR 16 is not marked superseded.
  - There is no ADR for pairing.

---

# PART B — FindMe Viewer (Electron webapp)

## W0. P0 fixes

### W0-1. Why the button is unavailable at the end of pairing (confirmed)
- **Code:**
  - `src/main.js:1726-1730`: `setModalBusy(true)` disables **every** `.modal-actions` button except Cancel, **including `pairModalClose`**.
  - It is called in `renderCheckStep()` (l.1733), i.e. when you click "Connect" in step 1.
  - **`setModalBusy(false)` is never called anywhere.**
  - At the end, `renderDoneStep` and `renderFailedStep` (l.1785-1813) hide Cancel and un-hide Close (`hidden = false`) but leave it `disabled`.
- **Result:** the only button is greyed out, there is no Esc or overlay click, and the full-screen overlay (`style.css:178`) blocks the app until a reload.
- **Why it seems intermittent:** when the viewer was already connected (auto-reconnect), step 1 is skipped and Close works.
- **Fix:**
  ```js
  // after the connection check succeeds (renderQrStep / startPairSession):
  setModalBusy(false);
  // defensively in renderDoneStep(), renderFailedStep() and openPairModal():
  $('pairModalClose').disabled = false;
  $('pairModalCancel').disabled = false;
  ```
  Also remove the duplicated lines 1794-1795, and add an Esc key and overlay-click handler.

### W0-2. Other ways pairing never finishes (spinner forever)
1. **QR scanned with the system camera:** the phone's deep-link path never publishes `phone-pub.json` (Android A0-10), so the viewer stays in `wait-key` forever with no timeout (`main.js:1830-1839`).
2. **Race:** viewer polling (3 s) plus PBKDF2 600k plus a PUT must fit inside the phone's 20 s window.
3. **Several phones on one account:**
   - The viewer watches the *first* `keystore.sealed.viewer`/`pos.bin` it finds (`main.js:1846-1856`), possibly another device's folder.
   - `phone-pub.json` is one file per account.
   - Stale-file cleanup deletes only the first match.
4. **A custom `davRoot` breaks pairing**, because the phone hardcodes `FindMe/pairing`. Remove the option.
5. **Structural fix:** the A1-1 redesign (viewer key in the QR, phone encrypts back to it, phone writes its folder path into the reply). This removes 1–3 and the MITM.

### W0-3. After pairing, nothing works on relaunch or refresh
- **`boot()` (l.1940-1950):**
  - It calls `unlock(saved)` **before** `doDavConnect`, so it always fails with "not found".
  - `unlock()` (l.777-783) looks for `keystore.sealed`, while the pairing passphrase only opens `keystore.sealed.viewer`.
  - So you effectively have to re-pair on every launch.
- **`refreshScan()` (l.62) and `showStore()` (l.179):** they use the wrong file and the wrong key, so every 30 s the status shows "Unlock failed: Wrong passphrase". `sealedMtime` is never set after pairing.
- **The `.viewer` copy is written only once by the phone** (`Pairing.kt:250`), so it is a dated snapshot.
- **Fix:**
  - Use `keystore.sealed.viewer` everywhere, and connect before unlocking.
  - On the phone, keep the viewer passphrase (Keystore-encrypted) and re-seal `.viewer` on each publish. Otherwise, clearly label the trace as a "snapshot of <date>".

### W0-4. Security (P0)
- **The server can be crashed by any web page (confirmed):** `server.js:261` `decodeURIComponent` throws on `GET /%E0%A4%A`. Wrap it in try/catch and return 400.
- **The local API has no access control:**
  - DNS rebinding and CSRF (`POST /api/webdav/login` with a text/plain body) let a remote site read or write WebDAV through the proxy, or switch the session to an attacker server.
  - **Fix:** a random token at startup, passed to the page and required in a header. Check `Host` == `127.0.0.1:<port>` and check `Origin`.
- **Electron navigation:**
  - There is no `will-navigate` guard and no `setWindowOpenHandler`.
  - Clicking the OSM attribution link loads openstreetmap.org **with the preload**, so the remote page gets `electronSecret` and `electronWebdav` (passphrase and app password) and `readImport`.
  - **Fix:** `will-navigate` → `preventDefault`, open external links with `shell.openExternal`, and check `senderFrame.url` in every `ipcMain.handle`.
- **`findme-import-read` (main.cjs:397-402) reads any path:** any XSS becomes arbitrary local file read (`~/.ssh/id_rsa`). Restrict it to files picked through `dialog.showOpenDialog` in the main process.
- **XSS:**
  - Leaflet `bindTooltip`/`bindPopup` render HTML. `fmtTs` returns the raw timestamp string when the date is invalid, so an imported backup containing `<img onerror>` runs script.
  - `escHtml` doesn't escape quotes but is used in attributes.
  - `renderPhaseTimeline` (l.1189) outputs `ph.cat` unescaped.
  - **Fix:** escape everything; make `escHtml` handle non-strings and escape `"` and `'`.
- **No CSP:** add `default-src 'self'; img-src 'self' data: https://tile.openstreetmap.org; style-src 'self' 'unsafe-inline'; connect-src 'self'`.
- **Secrets:**
  - The WebDAV app password is stored at connect time, in **plaintext `sessionStorage`** in browser mode.
  - Cancel, Disconnect and "Forget saved account" don't clear it.
- **Pairing code** uses `Math.random()` (l.1742). Use `crypto.getRandomValues`.
- **`x25519.js`** doesn't reject an all-zero shared secret (confirmed). Add the check.

## W1. P1 — Bugs and robustness
- `refreshScan` (l.52-53) doesn't check `r.ok`. A 502 then makes `renderTree(undefined)` throw, so the UI shows "Connection failed" although the login worked, plus an unhandled rejection every 30 s.
- `pollPairing` race: cancelling during an in-flight request means `pairing` is null and a TypeError is thrown twice.
- `server.js:224-238`:
  - the PUT handler has no try/catch (unhandled rejection);
  - no body size limit;
  - a logout during the await gives a TypeError.
- `davJoin` (l.91-97) doesn't encode segments: `#`, `?` and spaces break, and `%2e%2e` gets past the `..` check. Apply `encodeURIComponent` per segment.
- **Performance:**
  - `davScan` (l.136-144) downloads every `hist/*.bin` (up to 5 MB) every 30 s just to count points. They are MLS-encrypted, so the parse always fails. Remove this.
  - PROPFINDs run one after another; parallelise them.
- PBKDF2 600k freezes the UI for about 1 s. Run it in a Web Worker.
- `toPtsLocal` throws if `timestamp` is a number.
- **Dependencies:**
  - **Electron 33 is end-of-life** (Chromium CVEs). Upgrade to a supported major; Chromium 133+ has native X25519 in WebCrypto, so `x25519.js` can be dropped.
  - Bump esbuild (0.17 has an advisory) and electron-builder.

## W2. P2 — Dead code & repo hygiene
- **`src/main.js`:**
  - `fetchJsonFile` (l.167) and `lastRawFeatures` (l.702) are unused.
  - `passphrase`/`unlockBtn`/`secretHint`/`unlockStatus` refer to elements that no longer exist in the HTML (l.778-806, 1552, 1558, 1976).
  - The `silent` parameter of `cancelPairing` is ignored.
  - The `#phonePubInput` manual key-paste field (l.1761) is confusing and lets users paste an attacker's key: remove it.
  - The header comments (l.1-4) are stale.
- **`src/decrypt.js`:** the `traceFeatures` export is unused; some messages are in French.
- **`server.js`:** the comment at l.42 is misplaced.
- **`electron/main.cjs`:** the comment at l.9 (`FINDME_DATA_DIR`) is stale.
- **`package.json`:**
  - The `leaflet` npm dependency is unused (Leaflet is vendored).
  - `build.files` includes `src/`, which is not needed at runtime.
  - `npm test` needs a running server.
- **`public/bundle.js` is committed build output** (currently in sync). Either git-ignore it and build in CI, or add a CI check that it matches the source.
- **README is stale:**
  - It describes the old local mirror `C:\share-murena\FindMe` and `FINDME_DATA_DIR`, and the removed passphrase/Unlock UI.
  - It says "import plaintext .geojson", but the UI only accepts backup JSON.
  - `test/scan.test.js` doesn't exist.
  - It says OSM tiles are the "only external requests", which is false.
- **CSS:** `style.css:202` `.modal-card p:has(button)` right-aligns the "use the 6-digit code" button, which overrides its intended centring.

## W3. P1/P2 — UX
- **Pairing modal:**
  - Esc and overlay click to close; step numbers.
  - Keep the e-mail when the connect step fails (l.1721).
  - Show progress in step 2.
  - Center the QR.
  - A timeout with help text in `wait-key` ("open FindMe → Settings → Pair, signed in to Murena").
- **Fingerprint:** show it on both sides with a "Matches / Doesn't match" choice **before** the passphrase is sent.
- **After pairing:**
  - Show "snapshot dated <exportedAt> / last updated".
  - Auto-select the paired device's folder.
  - Make relaunch work (W0-3).
- **Errors:** clear messages for 502 and expired credentials, with retry. Use one status area instead of `davStatus` serving two places.
- **Accessibility:**
  - `aria-label` on emoji-only buttons (🎯 ☰ ◀ ▶).
  - The modal needs `role="dialog"`, `aria-modal`, a focus trap and focus restore.
  - `aria-live` on the pairing body.
  - A visible hint for ← → navigation.
  - Low contrast of disabled `#3a4356`.
- **Map:**
  - Tile and decryption loading indicator.
  - Date-range and fit-to-trace controls for the timeline.
  - Per-mode segment colours, once A3 exists.

---

# PART C — Name: keep "FindMe" or rename?

**Recommendation: rename now, while the app is still in beta (v0.1.x, not yet on F-Droid).** The cost of renaming only grows afterwards.

Why:
- **"FindMe – Location Share" on Google Play** (`com.location.track.find.gps`, 1M+ installs) does exactly the same thing, plus another "FINDME" child-tracker app and many GitHub "findme" repos.
- **Very close to Apple's registered "FIND MY" trademarks** (USPTO 6897811, 6903635…) and to Google's former "Find My Device".
- **FMD "Find My Device"** (`de.nulide.findmydevice`) is on F-Droid and targets the **same no-Google audience**. Users will confuse the two.
- **The package `org.findme.app` uses a domain you don't own** (findme.org), and F-Droid prefers ownership of the reverse-DNS domain. Even if you keep the name, change the applicationId to something like `io.github.vipemee.<name>`.
- ADR 1 ("name not reserved for open source") is true legally for the code, but not for app-store listing, search discoverability or trademark objections.

Candidates (a quick web search found no location-app hits; **check EUIPO/INPI/USPTO, F-Droid, Play and GitHub before choosing**):
- **Waypact**
- **Hushtrail**
- **Waymesh**
- **Clavis** (or **Clavis Map**, from the Latin for "key", fits E2E)
- **Ostra**
- Ideas not yet checked: Tandmark, Kinward, Seelpath, Nidmap

Names already taken in this space (avoid): Kinfold, Covey, Cairn, Konvoi, Sigilo, VeilMap, SealPoint, Nearkin, TraceLock, Hearthmap, Lodestar.

When renaming, change together: applicationId, the deep-link schemes (`findme://`, `findme-pair://`), the WebDAV root `FindMe/` (with a migration), the repos, the viewer `appId`, and the docs. Do it in **one** release, ideally together with the A0 storage migration.

---

# Suggested sequencing

| Sprint | Android | Viewer |
|---|---|---|
| 1 (stability) | A0-1 receiver, A0-8 FGS, A0-7 main thread, shared OkHttp, heartbeat ≥ 15 min | W0-1 Close button, W0-4 server crash plus Electron navigation/IPC/CSP/XSS |
| 2 (data integrity) | A0-3 MLS persistence, A0-4 solo recreate, A0-6 memberId, A0-9 hist upload, A0-2 Room migration | W0-3 relaunch/refresh, W1 robustness |
| 3 (crypto) | A1-1/A1-2 pairing redesign, A1-3 sender binding, A1-4/5/6/7 join hardening, A1-9 guardPath, A1-10 logs | Pairing redesign (viewer side), fingerprint gate, drop phone-pub/manual paste |
| 4 (location) | A2 passive provider, drop GMS / fdroid flavour, continuous GNSS in vehicle, candidate-based scheduling | — |
| 5 (motion + UX) | A3 motion detection, A4 UX, A0-5 multi-group | W3 UX, Electron upgrade |
| 6 (release hygiene + rename) | A5 cleanup, targetSdk, signing, proguard, Kotlin 2, docs; **rename** | W2 cleanup, README, CI build |

---

# Status and residual actions — Android (2026-12-08, after beta26-dev29)

Detailed per-item notes (version, what was done) are in the shared TODO, section `# App`. Everything up to `b1bc877` is committed locally, **not pushed** (pushed with the beta27 release). The user's device test list is in `TEST-CHECKLIST.html` (git-ignored, repo root).

## Done
- **Sprints 1–4:** A0-1, A0-3, A0-4, A0-6, A0-8; A1-1 (phone side), A1-2 to A1-13; A2-1 to A2-5; fixed upload schedule (A1-12, optional).
- **Sprint 5 so far:** A0-5 (one MLS engine and state per group), A4-2 (member list with exclude + confirmation), A4-11 (tour, account text), A4-12 (empty states, friendly errors).

## 0. Gate before more group work — user device tests
Many group changes have never run with a real group: per-group MLS state (A0-5), verify members / safety numbers, per-group member ids and salted hashes (A1-12), the strict admin-only MLS policy, the map ETag cache, the named member list, background join. **Read the user's results in `TEST-CHECKLIST.html` (and the logs they send) first, and fix what failed before continuing.**

## 1. Rename (user's decision, see the checklist's answer)
- If the user renamed the GitHub repos (`findme` → `hopmap`, `findme-viewer` → `hopmap-viewer`) and the folders: check `git remote -v` in both, update paths in `AGENTS.md`, docs and `.claude/skills`, rebuild, and check Claude's memory folder was carried over.
- Still open, user side: trademark / domain check for "HopMap", optional frog icon.

## 2. Sprint 5 — remaining
| Item | What is left |
|---|---|
| A4-1 | Identify members on the map: name / colour / initials, member list, tap to focus (also TODO: per-user icons, per-group colours). |
| A4-3 | Join flow: auto-approve declared members, pending card, copy invite link. |
| A4-4 / A4-5 | First launch: one sequence of dialogs, prominent disclosure before background location; OnboardingChecker per-item rows. |
| A4-6 | Separate "record my trace" from "share with &lt;group&gt;". |
| A4-7 | Map: live mode keeps members, follow keeps zoom, stale greying, accuracy circles, dark mode. |
| A4-8 | Accessibility: 48 dp targets, Snackbar instead of Toasts, roles / content descriptions. |
| A4-9 | i18n: externalise the remaining hard-coded strings (HomeActivity, GroupAdminActivity…), `values-fr`, use `FriendlyError` everywhere `"Error: ${e.message}"` is shown. |
| A4-10 | Remainder: retention change propagated to `config.bin` and the members; maybe sliders. |
| A3 | Motion type detection (walk / run / bike / vehicle) without Google; per-mode markers and colours; needs real-world tests. |
| Admin UX | Pick a group first, then show its admin actions (TODO item). |

## 3. Partial items carried over
- **A0-2:** small secrets still in security-crypto prefs; move them off (trace / events / outbox already in SQLite).
- **A0-7:** remaining main-thread work.
- **A0-9:** history upload follow-ups (see TODO notes).
- **A2-6:** single scheduler; batched accelerometer.
- **A2-7:** Kalman smoothing merged into PositionPolicy, remove PositionFilter — do it with the user watching the results.
- **A1-1:** pairing — viewer side belongs to the viewer agent.
- **Viewer:** display `last_fix_ts` ("position measured") — viewer agent.

## 4. Sprint 6 — release hygiene
- A5 cleanup: legacy public-link code, dead functions / classes / resources, wrong KeyPackage names, French comments.
- A5 build: targetSdk 35/36, AGP + Kotlin 2.x, `proguard-rules.pro`, versionCode alignment.
- A5 tests (GroupRepository, GroupSync, InviteLink, guardPath, pairing, MLS persistence) and docs (ADRs, architecture, "server-free on Murena Workspace" explanation).

## 5. Release beta27 (on the user's "go")
Bump to `0.1.0-beta27`, update `WHATSNEW.html` (dev14 → dev29+ novelties by category), push branch + tag, check the CI signing (`release keystore restored`, cert fingerprint `0dfc3f4c…`), install on the dev phone, upgrade-over-beta26 test.

## 6. Design review: bring the "Pond" look and the multi-phone display to the whole app (2026-12-08)

**Reference:** `HOPMAP-ICON-CONCEPT.html` (the concept) and what the viewer already built from it (`hopmap-viewer`: tokens in `public/style.css`, `DEVICE_STYLES` / `frogShapes` / `addHopTrace` in `src/main.js`, "Phones" list with an eye per phone). Reviewed from screenshots of beta29 on the dev phone (map, group, settings) and the layouts.

### What the app looks like today
- **No design system.** `colors.xml` has 3 colours; the theme is the stock `Theme.Material3.DayNight`, so everything is default purple (switches, buttons, links) and a black action bar. The launcher background is blue (`#2962FF`): the app does not look like the viewer, and the frog identity exists only in the viewer.
- **Map:**
  - Other members are default **red pins** with a time in the title: no identity, no colour, no legend (A4-1).
  - A pill of 3 round icons at the top has no label and an unclear meaning.
  - 3 floating buttons in 3 different colours (white, blue, slate) with no grouping.
  - No list of members, and no way to hide or focus one.
  - Plain straight lines for traces, while the concept has dashed hop arcs and lily pads.
- **Group screen:**
  - The title "Group" appears twice (toolbar and heading).
  - The role is shown as a raw enum, `(MEMBER)`, with a text triangle as an expander.
  - "Create group" and "Leave group" have the same filled style, so a destructive action looks like the main one.
  - Hints are cut off in the field ("…invite (c").
- **Settings:** a long list of dropdowns where basic and "reference values (advanced)" are mixed, with long privacy paragraphs in body text (A4-10).
- **Strengths to keep:** Material 3 base, dark mode already works, the privacy wording is clear, and every screen has the same toolbar.

### Target: one design language, shared with the viewer
1. **D0 - Tokens.**
   - Write one tokens file (frog green `#2e8b57`, button fill `#247a4c`, lily pad `#5fae7a`, water blue `#2b6a96`, surfaces and ink as in `style.css`), used by both repos so they cannot drift (a `DESIGN-TOKENS.md` in `hopmap/docs`, the viewer links to it).
   - On Android: `colors.xml` + `values-night`, a `Theme.HopMap` on top of Material 3 (primary, containers, surface, 10 dp shapes), themed top bar and status bar.
   - Adaptive icon from the viewer's `icon.svg`, replacing the blue background.
2. **D1 - Animals instead of pins.**
   - Port `frogShapes` (frog, toad, tadpole, tree frog) to Android bitmaps registered as MapLibre images, one per style.
   - The silhouette differs as well as the colour, so it works for colour-blind users and small markers.
   - Add the initials or first name under the marker.
3. **D2 - Several phones of the same user, as in the viewer.**
   - Every device gets its **own animal and colour**, also two phones of one account. Remove the "one dot per account" merge from beta29 for the user's own devices; for other users keep one dot per account, unless they also choose to show their devices separately.
   - A **"Phones and people" panel** (bottom sheet): first "Me" (this phone) and my other phones, then the other members. One row each: animal, name, "seen 2 min ago", an **eye** to show or hide it, a tap to focus it on the map. "Fit" covers every visible one.
   - The animal is assigned once per member id and **stored** (the viewer lists "persist the choice" as open): `SecureStore` map memberId to style, first free style first. Needs more than 4 styles for a group: define 8 (4 animals x 2 colour sets) and decide the rule when it overflows.
4. **D3 - Traces:** dashed hop arcs with fading lily pads (one GeoJSON layer, arcs computed off the main thread, as in the viewer), the animal on the latest point, and the hop animation on the timeline.
5. **D4 - Map chrome:** one themed top bar; one group of 3 buttons with labels or tooltips (locate, trace, share) in the Pond colours; a calm status pill; an empty-state card with a call to action ("Create or join a group"), as in the viewer.
6. **D5 - Group and admin screens:**
   - Cards per group, with a role chip (Admin / Member) in place of the raw text.
   - Destructive actions (leave, delete, exclude) in an outlined danger style.
   - In the admin page, the status chips of members that beta28 added (joined, waiting, share failed) in the Pond palette.
   - Create-group fields with visible hints.
7. **D6 - Settings:** Basic screen plus an "Advanced" screen (links A4-10), grouped cards, short help text with a "Learn more" link, using the same tokens.
8. **D7 - Dark mode:** a dark pond theme (the viewer lists a dark map style as open too) and a night map style.
9. **D8 - Accessibility and language:** 48 dp targets, contrast checks of the tokens (the viewer already checked the button fill: 5.3:1), content descriptions on the animals, French (A4-8, A4-9).

### Status (2026-12-09, 0.1.0-beta29-dev3)
- **Done and checked on the dev phone:** D0 theme and tokens (light and dark, icon), D1 animal markers, D2 per-phone animal and colour with persisted style, "Phones and people" panel (focus, show/hide, persisted), danger style for "Leave group".
- **Built, not yet seen on screen:** D3 dashed hop arcs in trace mode (dev4); the phone is stationary so the trace has no hops to show.
- **Remaining:** D3 lily pads and hop animation, D4 map button colours and empty-state card, rest of D5 (cards, role chips), D6 settings split, D7 night map style, D8 French.

### Order and rules
- Do **D0, D1, D2 first** (identity and the multi-phone panel; this is where users feel the difference and it closes A4-1), then D3-D5, then D6-D8.
- Do this **before** section 7, because the "refresh now" and "live view" actions land in the new map chrome and the Phones panel.
- Nothing hard-coded for behaviour: palette sizes and animal styles are design data, but all intervals stay settings.
- Check each step on the dev phone, with two phones on one account and one group with another account, in light and dark.
- Open decisions for the user: the number of styles per group; whether a user's several phones merge for other users (default merged); whether to ship the animals as vector drawables or generated bitmaps (default: generated, one source of truth with the viewer).

## 7. Speed up the display of other members (found in the beta29 two-phone test)

**Symptom:** the test worked, but another member (or the second device) appears on the map only after a couple of minutes.

**Where the time goes today** (the delays add up):
1. The background position cycle runs about every 60-100 s while walking (longer when stopped).
2. The map re-reads `pos/` only every `loadMapPollMs` (45 s by default).
3. After an approval, the admin's position is republished only at its next cycle, and the new member's first position only at theirs.
4. The new member completes the join only at the next check of the waiting screen (the map poll interval), and the admin has to open the app and tap "Process join requests" (see A4-3).

**Fixes** (every interval below must be a user-editable setting, never a constant):
1. **Publish immediately on events:** the admin republishes its position right after approving a member (new epoch), and a new member publishes its first position right after the join completes.
2. **Refresh when the map opens or resumes:** one immediate `syncPositions(all = true)` instead of waiting for the next poll, plus a visible "refresh now" action.
3. **Live view:** while the map is on screen, shorten the position cycle and the poll to a "live interval" setting (a few seconds). Back to the normal intervals when the screen is closed, to save battery.
4. **Cheap polling:** poll with a PROPFIND on `pos/` only (ETag compare) and download only the files that changed, so a short interval costs little traffic.
5. **Faster join:** a shorter check interval on the join-waiting screen (own setting), and for the admin auto-approve declared members from the background cycle (A4-3) so nobody has to tap "Process join requests".
6. **Optional:** a notification to the admin when a join request is pending (no Google push available; use the cycle).

**Acceptance:** measure the delay from "position published on phone A" to "dot moved on phone B", with the screen on and with the screen off, and record both in the test checklist. The target values are settings with sensible defaults, not hard-coded.

**Done (dev5):** fix 2 in part: the map poll now syncs as soon as the map opens (it used to wait one interval) and redraws the markers after every poll (it used to fetch and discard the result). Not measured yet; fixes 1, 3-6 remain.

**Done (dev6):** fix 1 (position republished right after a join completes in the foreground or background, and after the admin approves members) and fix 3 in part (map poll default 45 s to 20 s, still the user setting "map poll"). Not measured; needs the two-phone test. Remaining: 4, 5, 6 and a separate live interval for the position cycle.

**Already done (beta29):** decrypted positions are cached (an MLS message key can be used only once), the publish guard is per group and per epoch, and a second device of the same account is shown as its own dot.


## Imported from the personal TODO file (2026-12-09)

Source: `FindMe TODO.md` (imported items were removed from it; backup in `C:\data\vincent\github\FindMe-TODO.backup-2026-12-09.md`). Items marked `[~]` carry their progress notes; some overlap items of the sections above (same A*/W* ids): merge when working on them.

- [ ] (MERGED into section PH, PH-1/PH-2) motion/phase validation method — APP side: same computation in MovementStateMachine (or a validator pass) over the same stamped fields (movement, speed_mps, steps, accuracy_m, sampling_interval_ms) and the same settings thresholds, so the phone can re-stamp or flag points/phases itself
- [ ] (MERGED into section PH, PH-1 refinement pass) Motion type should be refined afterwards using a few points to confirm or not the individual points
- [ ] add device model in murena backup so that if a user has many device, he can see its device name in desktop webapp
- [ ] in live mode, move bearing arrow live
- [ ] send logs to the developer on github
- [ ] make github participation easy
- [ ] (MERGED into section PH, PH-4: parking already built by D5/B2) detect parking
- [ ] (MERGED into section PH, PH-1) split the trace into transport / rest / sport sequences
- [ ] view the trace day by day
- [ ] choose the heatmap: frequency, speeds, freshness
- [ ] per-user max sharing duration and recording-off periods
- [ ] route to a pinned map point via the default navigation app (handle if not being installed)
- [ ] "find me" mode: pick a meeting point + people, zoom to fit all positions, refresh every seconds for 15 min (with extend prompt)
- [ ] GPX export
- [ ] reconcile encryption and sharing: group-specific encryption key?
- [~] A0-7 main-thread work (beta26-dev4: trace poll/refresh/trace button load+parse on IO, heatmap geometry on Default and rendered as ONE GeoJsonSource + LineLayer; manual_refresh logEvent on IO; diagnostic export built/written on IO; maplibre preload only for UI process starts; watchdog now samples the main stack from a background thread (watchdog_block_ms) + ApplicationExitInfo ANR traces logged at next start. REMAINING: SecureStore reads in HomeActivity/SettingsActivity/AccountActivity/GroupAdminActivity onCreate → ViewModel on IO)
- [~] A2-6 battery (beta26-dev4: stopped heartbeat default preset 15–30 min, findAccountBase cached, shared HTTP client. beta26-dev23: heartbeat now sends last_fix_ts (time of the last real measurement) beside the refreshed replaced_timestamp; the phone map shows "position measured <time>" in the marker details. VIEWER: should show last_fix_ts too)
- [~] A0-9 hist upload (beta26-dev6: only a real 404 = empty (typed NotFoundException), If-Match / If-None-Match:* conditional PUT with 412 retry; backupLocalTrace batched to one append per day using each point's own day. REMAINING: per-hour/batch files — needs a hist format change coordinated with the viewer agent)
- [~] A0-2 trace/events/outbox to Room (append-only, encrypted); secrets only in encrypted prefs (beta26-dev12: store/TraceStore.kt = framework SQLite, no new dependency, each row AES-256-GCM with a non-exportable Keystore key, dedup via Keystore HMAC of the timestamp, retention by UTC day; transactions fix the lost-update race; outbox dequeues by row id; one write per point (publish paths no longer re-write); one-time migration verified on the dev phone (5 filtered, 18 raw, 7 events moved, legacy keys removed). REMAINING: move small secrets off deprecated security-crypto)
- [~] A1-1 pairing redesign — with viewer agent (beta26-dev11: PHONE SIDE DONE — Pairing.kt v2: scan → confirm → code check → seal; v1 removed; periodic re-seal of keystore.sealed.viewer (setting viewer_reseal_interval_ms, 1 h); 8 tests incl. RFC 7748 + RFC 5869 vectors; shared test vectors in PAIRING-V2.md §13. Viewer side pending. Earlier, 2026-12-07: protocol spec written, docs/PAIRING-V2.md — QR carries viewer X25519 key + 128-bit secret + exp, phone answers pairing/<id>.resp.json with the viewer passphrase AEAD-encrypted (HKDF, transcript as AAD), 6-digit SAS compared on both screens BEFORE the phone seals. User approved. REMAINING: phone implementation + test vectors (PairingV2Test), viewer implementation by the viewer agent)
- [ ] Signal-style roadmap: time-boxed share, reduced precision per group, periodic self-update commits, linked devices, PQ agility, dataExtractionRules, threat model doc
- [~] A2-6 battery: accelerometer off main looper / batched, ETag on map polling, single scheduler (accelerometer: already on the service's sensor HandlerThread, not the main looper. beta26-dev24: map polling serves unchanged member files (same ETag) from an in-memory cache instead of re-downloading and decrypting them; not checked on device (no group on the dev phone). REMAINING: single scheduler (service coroutine delay vs alarm), batched accelerometer sampling)
- [ ] A2-7 Kalman smoothing merged into PositionPolicy, remove PositionFilter
- [ ] A3 motion type detection (walk/run/bike/vehicle) without Google, ACTIVITY_RECOGNITION permission, per-mode markers/colours
- [ ] A4-1 identify members on map (name/colour/initials, member list)
- [ ] A4-3 join flow: auto-approve declared members, pending card, copy invite link
- [ ] A4-4 first launch: sequence dialogs, prominent disclosure before background location
- [ ] A4-5 OnboardingChecker per-item rows
- [ ] A4-6 separate "record my trace" from "share with <group>"
- [ ] A4-7 map: live keeps members, follow keeps zoom, stale greying, accuracy circles, dark mode
- [ ] A4-8 accessibility (48 dp, Snackbar, roles)
- [ ] A4-9 i18n: externalise strings, values-fr, friendly errors
- [~] A4-10 Settings: Advanced screen with validation, save on commit; retention to config.bin (beta26-dev26: engineering values in a collapsed "Show advanced settings" block with "Reset advanced settings" (confirmation); a value is saved when committed — focus leaves the field, "Done", or the screen is left — never per keystroke; non-positive / non-numeric input refused with an inline error; clean number display; checked on device ("15" saved as 15). User-facing switches (fixed upload schedule, vehicle GPS) stay visible. REMAINING: sliders; retention change propagated to config.bin and the members)
- [ ] A5 remove legacy public-link code, dead functions/classes/resources, wrong KeyPackage names, French comments
- [ ] A5 build: targetSdk 35/36, AGP + Kotlin 2.x, proguard-rules.pro, versionCode alignment
- [~] A5 dedicated release key (2026-12-07: build.gradle.kts reads FINDME_RELEASE_STORE_FILE / _STORE_PASSWORD / _KEY_ALIAS / _KEY_PASSWORD from ~/.gradle/gradle.properties or env; CI restores FINDME_RELEASE_KEYSTORE_B64 + the 3 password/alias secrets. REMAINING: user creates the key and sets the secrets)
- [ ] A5 tests (GroupRepository, GroupSync, InviteLink, guardPath, pairing, MLS persistence) and docs (ADRs, architecture, pairing ADR)
- [~] Part C rename to HopMap (name picked 2026-12-07, frog mascot hopping between points) (beta26-dev10: Android done — applicationId/namespace/package io.github.vipemee.hopmap, class HopMapApp, WebDAV folder HopMap/, schemes hopmap:// and hopmap-pair, prefs/log/channel/actions/fileprovider, strings, docs, CI release key vars HOPMAP_RELEASE_*, skill hopmap-principles. NEW app side by side with the old one (new id): no server/data migration possible, old data is encrypted with keys inside the old app. docs/RENAME-HANDOFF.md lists what the viewer must change. REMAINING: rename GitHub repos (vipemee/findme -> hopmap, findme-viewer -> hopmap-viewer) + local sibling folder; trademark/domain/F-Droid check; frog launcher icon + in-app arc/frog marker; server/ and docker/ stubs not renamed; WHATSNEW rename note; user uninstalls the old org.findme.app after exporting a backup)
- [ ] make different icons for different users (propose different icons but by defaut use different ones for the different users of a group) [viewer 2026-12-08: DONE for the phones of one account (frog/toad/tadpole/tree frog, each with its own colour); group members still need the app's group data]
- [ ] see list of people in group and click on one or click on the map
- [ ] make different colors for different groups
- [ ] most of the group administration actions are linked to a group, so, as an admin, i should first pick a group name, and then see actions to do in this group (add,exclude users, delete group). The "join a group" section in the groups panel, which is only information should be removed.
- [ ] in documentation add explanation on the fact that the app is server free and rely on murena workspace, explain why this choice and what it means for group participation. [viewer README 2026-12-08: server-free explained + docs/THREAT-MODEL.md; group participation part still open]

## Checklist pass (2026-12-09, beta29-dev7)
- [x] s4 mismatch: the unpair confirmation mentioned only Trash, the checklist expects Trash AND Versions -> wording fixed (strings.xml `unpair_confirm_msg`).
- [x] r1 mismatch: the release workflow never printed the APK certificate fingerprint (only "release keystore restored"), so the checklist's `0dfc3f4c` could not be read from the log -> new step "Print APK signing certificate fingerprint" (apksigner verify --print-certs) in release.yml (effective from the next release run).
- [ ] r3 viewer-side: show `last_fix_ts` ("position measured") in the desktop app. VIEWER agent; contract: position property `last_fix_ts` (ISO-8601 UTC string of the last real fix, same format as `replaced_timestamp`, see PositionPolicy.PROP_LAST_FIX_TS; the viewer also tolerates epoch ms. Viewer done on branch feat/last-fix-ts). To mirror in the hopmap-viewer WORKPLAN.

### CR owner decision 2026-12-18: hist/ becomes a real, readable backup (HB)
- [ ] **HB1** Found by 10A: the phone can never read its own `hist/` files back (MLS keeps no key for its own sent messages, "Generation N already consumed"), so the Murena history cannot restore the trace. Owner decision: make `hist/` a real backup the phone can read back, encrypted with a phone backup key kept apart from the per-message MLS keys (key derivation, storage and recovery path to design; recovery must survive a phone reset, e.g. key derived from or wrapped by a secret the owner keeps). Write the contract first in `docs/UPLOAD-LAYOUT.md` (new seal version for `hist/`), mirrored in hopmap-viewer/WORKPLAN.md (HB1, the viewer does not read `hist/` today and keeps not reading it unless the contract says so). Then restore-from-Murena on the phone, with tests. Scheduled AFTER the deploy hold (Priority 0). This also makes q14 A (unpair keeps `hist/`) meaningful.

# PH. Phases and activities computed by the app, the viewer only reads them (owner decision 2026-12-12)

**Owner decision (2026-12-12):** the app now processes phases and activities itself, with refinement (confirm or refine individual points and phases afterwards). The desktop webapp must NOT process phases or activities itself: it only relies on what the app supplies.

Consequences: the viewer's own motion/phase code (the "validation method" imported on 2026-12-09) is to be dropped on the viewer side, and the phone becomes the single source of truth. This section MERGES the four imported items on motion/phase validation, "refine afterwards", "split trace into transport/rest/sport" and "detect parking" (marked MERGED in the imported list); it builds on F11 (speed between points), D5/B2 (parking) and the D0 day/trip records (docs/DAYS.md). Cross-project contract: the field list in PH-2 must be mirrored in the hopmap-viewer WORKPLAN (manager to do; hopmap-viewer is not edited from here).

- [x] (done 2026-12-20, branch phases-impl, 0.1.0-beta36-dev15, see docs/PHASES.md section 12) PH-1. Goal: the phone alone decides, on the device and without any server or Google service, which phases (rest, transport, sport, parking) and which activity type (walk, run, bike, vehicle, rest, parking) each stretch of the trace has, then runs a refinement pass that confirms or corrects individual points and whole phases using their neighbours (a few points before and after, the speed between points from F11, steps, the owner's own corrections of a trip). Start from MovementStateMachine, the F11 implied speed and the D0 trip records; extend the states to the six activity types; run the refinement after the live labelling, in the background, with no extra GPS time.
- [x] (done 2026-12-20, branch phases-impl, 0.1.0-beta36-dev15, see docs/PHASES.md section 12) PH-2. Goal: fix the exact fields the phone writes into the synced data so the viewer can read them without computing anything. PROPOSAL (to write in docs/PHASES.md and docs/DAYS.md, then mirrored in the viewer WORKPLAN):
  - DECIDED 2026-12-12 (owner, 1A): the per-point labels live in the existing filtered-trace and delta files, as fields on each point: `activity` (walk | run | bike | vehicle | rest | parking | unknown), `phase_id`, `activity_conf` (integer 0 to 100), `refined` (boolean: the point's activity was confirmed or changed by the refinement pass). Size control: every field is OMITTED when it has its default (`activity` unknown, `refined` false, `activity_conf` absent, `phase_id` absent); `phase_id` is a small integer counter per day, and a point whose `activity` and `phase_id` equal the previous point's may omit both (the reader carries them forward); expected growth is a few bytes per point, measured and reported before the format is frozen;
  - per phase (a record, for example in the day file days/yyyy-mm.sealed, no coordinates, or a small phases list beside the delta files): `phase_id` (stable, unique per device, never reused), `start_ts` and `end_ts` (UTC ms, equal to the first and last point timestamp so the viewer maps a phase to points without geometry), `activity`, `activity_conf`, `refined` (boolean), `refined_by` (auto | user), `user_activity` (what the owner set, if any; wins over everything), `distance_m`, `moving_ms`, `parking_ref` (id of the parking record when the phase ends in one);
  - per file: `phases_version` (integer, version of this contract), `refine_version` (integer, version of the refinement algorithm that last wrote the labels), `phases_complete_until_ts` (the phone has refined everything up to here; later points carry live labels only).
  - Rule: a phase may be re-written later by refinement, so the viewer replaces by `phase_id` and prefers the highest `refine_version`; a `user_activity` is never overwritten by the algorithm.
- [x] (done 2026-12-20, branch phases-impl, 0.1.0-beta36-dev15, see docs/PHASES.md section 12) PH-3. Goal: old data and old apps or viewers keep working. All fields are optional; a point or file without them reads as `activity` unknown, `refined` false, `phases_version` 0; the viewer then shows plain points (as today) and says "not analysed by the phone" instead of computing anything itself; a viewer older than the contract ignores the unknown fields; the phone may offer to re-process older local traces once (setting, off by default, bounded by the 30-day trace, only while charging) and never rewrites data already uploaded without the owner's choice. DECIDED 2026-12-12 (owner, 3B): when `refine_version` increases, the phone re-labels its LOCAL trace, but days already uploaded are re-uploaded ONLY when the owner taps "Re-analyse and share" (one button, shows how many days and roughly how many KB, then uploads only the files that changed); never automatic. New days carry the labels from the start.
- [x] (done 2026-12-20, branch phases-impl, 0.1.0-beta36-dev15, see docs/PHASES.md section 12) PH-4. Goal: no duplicate work. Fold into PH-1 the existing items: MovementStateMachine states and speed rules (F2-4, F11), the D0 trip `mode_guess` / `mode_user` and stay records (days become views of the phases), the D5/B2 parking rules (the parking record stays and gains `parking_ref` / `phase_id`), and make the heatmap and Days screens read the same phase records; remove or redirect any viewer-side computation (viewer WORKPLAN, via the manager).
- [x] (done 2026-12-20, branch phases-impl, 0.1.0-beta36-dev15, see docs/PHASES.md section 12) PH-5. Goal: the labelling is trustworthy. Tests with synthetic and replayed traces (the B2 replay on the dev8 export stays as a regression): walk, run, bike, car with a traffic stop, train with a GPS gap, long rest with a heartbeat, parking after a drive; refinement turns an isolated wrong point into its neighbours' activity and does not touch a user-set phase; phase ids stay stable across re-runs; contract round trip (write, read with a tolerant reader, old file without the fields); an unchanged day produces no new upload; a new `refine_version` produces NO upload until the owner taps "Re-analyse and share"; omitted defaults read back identically to written ones; the carry-forward rule round-trips.
- [x] (PH-2 follow-up, dev16: Settings switch for `phases_upload_enabled`)
- [x] (respected: dev builds on the dev phone only, nothing on the beta phone) PH-6. Goal: respect the deploy hold. Sequence after F1 to F10 are done (Priority 0, no new APK on the beta phone until then): PH-1 to PH-5 are built on a branch and checked by unit tests and local replays only, nothing installed on the beta phone; the contract (PH-2, PH-3) is written first so the viewer agent can start its reading side in parallel. Order inside: PH-2 before PH-1, PH-3 with PH-1, PH-5 along the way. DECIDED 2026-12-12 (owner, 2B): NOW only the contract documents are written (docs/PHASES.md: field names, types, enums, examples, versioning, old-file behaviour; plus the mirror in the viewer WORKPLAN by the manager); NO implementation until F1-F10 are done. Moving implementation ahead of the hold needs a new owner decision.
- [x] (done 2026-12-12, docs/PHASES.md, branch p1-phases-on-device) PH-7. Goal: the contract is written down before any code. Write docs/PHASES.md (doc only, no code, no APK): point fields, phase record, per-file versions, size rules (omitted defaults, carry-forward), old-file behaviour, "Re-analyse and share" rule, examples. Owner tasks: none now; when implemented, checklist entries will cover the "Re-analyse and share" button.
- [x] PH-8. (2026-12-20, branch phases-contract, doc only) docs/PHASES.md finalised as contract v1 for the viewer (V-C1 to V-C10): features with `properties` (not flat points), carry-forward per file with an explicit "group changed" rule and `phase_id` 0 = none, phase key = start epoch ms, phases from points when day summaries are off, refined labels only with a new base (reader tolerance for a higher `refine_version`), one vocabulary and timestamp table, old-file behaviour, and the exact list of what the viewer stops computing (section 9). Owner answers wanted: ph-q1, ph-q2, ph-q3 (checklist, lettered, recommended first). Implementation (PH-1 to PH-4 on the phone) starts only after the manager confirms the contract.

## BF. Beta36 field log (2026-12-20): moves missed on the beta phone (owner decision: do all three) - DONE in code on branch bf-fixes-main (0.1.0-beta36-dev6, rebased on origin/main); BF1 seen on the dev phone, BF2 not seen (needs a real move), BF3 was already fixed by F3 in beta36 (only the solo-root parent chain is new)
Source: `hopmap-backup-1797750084419.json` (beta36, Fairphone 6, Dec 16 to 20). Analysis by the manager, 2026-12-20. Owner complaint: "it doesn't wake up and missed almost all my moves". Times below are local (UTC+1) unless marked Z. Deploy hold (Priority 0) still applies: these go in the normal queue, no new APK on the beta phone before F1-F10.

### BF1. Recording switched off without the owner noticing (P1, main cause)
- **Evidence:** event `recording_off` at 2026-12-17 19:20:33 (18:20:33Z), emitted only by `toggleSharing()` (round button, `MapActivity.kt`), 9 s after the app was opened and 4 s after a manual refresh: most likely an accidental tap. Recording stayed off until the export on Dec 20 (`recordingActive=false`, status `recording_disabled`). In that time the owner ran about 20 manual refreshes; each one showed a fresh position, so the app looked alive. The diagnostic log has no line for the stop (the service just goes silent).
- [x] BF1-1. While recording is off, show a warning on the map screen that stays visible ("Recording is off since <date time>", with a "Turn on" action). A manual refresh while recording is off says so too.
- [x] BF1-2. (dev6, owner answer bf-q1 = B: no dialog, 8 s UNDO snackbar) Switching recording off asks for confirmation (or shows an undo snackbar for several seconds). Propose the wording to the owner (checklist question).
- [x] BF1-3. Log the stop and the start in the diagnostic log (`LogFile`), with the cause (button, notification, auto-start, permission lost).
- [x] BF1-4. (dev6, owner answer bf-q2 = B: reminder after 2 h, setting recording_reminder_hours default 2) Optional, owner decision: a reminder notification after N hours with recording off (default off or on?). Ask in the checklist.

### BF2. Motion wake-up that gets only a coarse fix goes back to sleep (P1)
- **Evidence:** of 56 cycles started by significant motion in the stopped state, 23 (41%) ended `outcome=coarse` after the 5 s wait (fused/network fix of 6-8 km, `REJECT_COARSE`), and the service then scheduled the next cycle in 1000-1800 s with no GPS retry. Example: 2026-12-17, the drive started about 07:52; motion triggers at 07:59:46 and 08:02:50 both got a 6,640 m fix, rejected; vehicle state only at 08:08:30, 16 minutes late (the trip start was back-filled later, but live sharing and sampling were late).
- [x] BF2-1. After a motion-triggered cycle with no acceptable fix, retry soon (for example GPS with a longer wait, or a second cycle in 30-60 s) instead of the stopped interval; cap the retries so a phone moved on a desk does not drain the battery. Count the retries in UsageStats.
- [x] BF2-2. Replay test from this export: motion trigger -> coarse -> expect a quick GPS retry, not a 15-30 min sleep.

### BF3. After "Delete all my trace", history uploads fail until a later recovery (P2)
- **Evidence:** 2026-12-17 06:48:31 `SoloSync: server-side solo trace fully deleted (... hist/)` (owner action). From 06:50:12 to 23:03:47 every history upload failed: `PUT hist/2026-12-17/... -> 409`, then `MKCOL hist/2026-12-17 -> 409` (parent `hist/` missing), 111 times, up to 500 points queued. It recovered only at 23:03 by `MKCOL hist -> 201`.
- [x] BF3-1. When MKCOL of the day folder returns 409, create the parent `hist/` (and the solo root if needed) then retry immediately; or recreate `hist/` right after the delete-all.
- [x] BF3-2. Test: delete-all, then one cycle: the next history batch is written (201), nothing waits in backoff.

## DN. Device name in the desktop viewer (owner complaint, 2026-12-20, top priority)

The owner asked several times to see the device NAME instead of an ID in the desktop viewer. Before DN the phone published no name at all: the solo folder is a hash (`HopMap/solo/<deviceId>`), `status.sealed` had no name field and the viewer copy envelope neither.

- [x] DN1. The phone always publishes `deviceName` (default "Maker Model" from `android.os.Build`, e.g. `Samsung SM-G973F`): optional field in the sealed viewer base, every delta, the empty base written after "Delete all my trace", and `status.sealed` (solo only, never a group). A name change forces a new status at once. Documented in `docs/UPLOAD-LAYOUT.md` section 5 and `docs/STATUS-REPORT.md` section 2. Tests: `DeviceNameTest`, `DeviceNamePublishTest`.
- [x] DN2. Settings field "Device name" (plain text, stored locally, empty = default); saving it forces a new viewer base and a new status. Device check on the dev phone.
- [ ] DN3. Viewer agent: read `deviceName` (newest of status, base, delta), show it instead of the id, fall back to the id when absent.

## OF. Owner feedback on beta37 (2026-12-26): simpler settings, journal, trace, guided tour, and the late or wrong sections

One item per owner request. An item is ticked only when it is finished AND verified; the note says how (unit test, dev phone). Base: 0.1.0-beta37. Trace source: a diagnostic backup of 2026-12-26 (beta37, Android 16); no content of it is in the repository, the tests use synthetic traces.

State on 2026-12-26 (released as 0.1.0-beta38): the code of every item is written, the release build passes and all unit tests pass. No screen and no recording has been checked on a device: only the items proven without a device are ticked.

**Device tests (owner decision, 2026-12-26):** the dev phone is no longer available. All device tests are now done by the owner on the beta phone, with published beta pre-releases. An item that needs a device is ticked after the owner confirms it on the beta phone.

### OF-A. Trace analysis and recording
- [ ] OF-A1. Stopped sampling set to 5-15 min but many points come later: list every overdue position with its cause; fix the ones that come from the code (the alarm finds the service asleep and waits for its grace period; inexact alarms while stopped).
- [ ] OF-A2. Battery: check the consumption, and that the fixes above do not cost more GPS time.
- [x] OF-A3. 25/12, two adjacent walks after place 13: why they are not merged, and merge them. (Unit tests; the real trace replayed locally gives one walk.)
- [x] OF-A4. 22/12: the run sections are vehicle sections. (Unit tests; the real trace replayed locally gives one vehicle section.)
- [ ] OF-A5. 23/12 00:02: the vehicle section started too late.
- [ ] OF-A6. 24/12 11:08:46: late vehicle start and near-duplicate point.
- [ ] OF-A7. A corrected section (bike): every point of the section shows the corrected type on the map.

### OF-B. Settings
- [ ] OF-B1. Two modes: Accurate (vehicle 15 s, walking 1 min, stopped 15 min) and Eco (2 min, 5 min, 1 h). Existing choices are kept ("Custom").
- [ ] OF-B2. Position frequency is ONE target value per move category (advanced), no range.
- [ ] OF-B3. Position sharing: one delay for all move categories, default 5 min, editable in advanced; text corrected ("stopped: shared..." was wrong).
- [ ] OF-B4. Basic settings = mode, icon, username, device name, steps. "My icon" leaves the reference values.
- [ ] OF-B5. Advanced = position frequency, sharing delay, accept watch requests, export diagnostic backup, delete all my trace. Debug = every other setting (none dropped).
- [ ] OF-B6. Username, shown when an icon is tapped on the map.
- [ ] OF-B7. See which Murena account a username is associated with.
- [ ] OF-B8. Steps counting is a normal switch; switched on without the permission: explain and open the permission request.
- [ ] OF-B9. "Associated device" menu for the desktop pairing (out of Settings).
- [ ] OF-B10. About: remove the note about steps.

### OF-C. Journal and map
- [ ] OF-C1. Journal > Days: the current day is selected under the calendar at opening.
- [ ] OF-C2. Remove every "at least ...".
- [ ] OF-C3. A tap on a place or a move section: the map zooms to the whole section or the place.
  - Still wrong in beta38 (owner, 2026-12-26). Cause found by reading the path from the tap to the camera: when the screen opened in trace mode, the last known own position was drawn first and `drawPoints` fitted the camera to IT, which used up the one fit of U9 (`traceFramed`); the trace loaded a few milliseconds later and was not fitted any more. The beta38 re-framing sat behind the same flag and never ran.
  - Fix (beta38-dev1): `TraceCamera` is the only gate for camera moves (a live position never moves the map nor uses up the fit in trace mode, and is no longer drawn over a trace); `TraceFit` computes one camera after the panel is laid out; Stats > All shows the whole trace instead of the last hours of movement (setting `trace_open_hours` removed); a place without a point of its own in the period is centred on its stored position. `CameraPolicy` (U9) is replaced by `TraceCamera`.
  - Log lines "camera: ..." (request, moved or refused, zoom, at rest) are in the exported backup. NOT ticked: waits for the owner's check on the beta phone.
- [ ] OF-C4. Journal > Trace card removed; Stats shows the trace of each period (All, Month, Week).
- [ ] OF-C5. The trace button only shows while a trace opened from Stats or Days is displayed; a tap goes back there.
- [ ] OF-C6. Card of an icon: no point number, no motion type, no tap hint, no "stayed here"; the username replaces the icon name.
- [ ] OF-C7. The group panel shows usernames instead of icon names.
- [ ] OF-C8. Hiding a warning hides its message too; a "Warning" menu entry shows it while it is still relevant and disappears after.
- [ ] OF-C9. Remove the debug-type messages ("Before this point: the app ...").
- [ ] OF-C10. Places have a small cross to remove them and merge the sections of the same type around them.
- [ ] OF-C11. A place can be named, and the name is used for later stays at the same place.

### OF-D. Guided tour
- [ ] OF-D1. A real interactive tour: solo and group mode, with and without account, desktop pairing (the only way to find a lost phone), basic settings, privacy, low battery use, and the permissions per mode with their reason and when they are used.

## AG. One "Account and groups" screen for HopMap, FrogTick and LilyPad Notes (owner, 2026-12-28)
Released in 0.1.0-beta49, with pond-kit 0.5.0, up from 0.2.1.
- [ ] The shared screen of pond-kit: account (sign in/out) first, then groups; the sharing switch and "show on the map" stay in each group's card; texts name the screen "Account and groups" (0.1.0-beta49; owner device test ag1)
- [x] Tag pond-kit v0.5.0 before the release (after merging)

## SEC. Folder confinement (owner, 2026-12-26: one Murena account per user)
- [ ] SEC-3. Folder guard: accept only the recorded paths of joined groups, not any 32-hex folder name (with tests). Goes into the shared library with FrogTick.

## Who reaches what (owner, 2026-12-29)
- [x] Sign-in text (pond-kit 0.5.1) and guided tour: the members of a group only reach the folder shared with the group (branch `group-access-text`)

## FJ. Joining a group without waiting (owner, 2026-12-30)
Branch `fast-join`, on top of `group-access-text`, with pond-kit 0.6.1. In 0.1.0-beta52.
The owner chose to keep the way keys are passed on (by the creator's phone, never through the server) and to make it faster.
- [x] FJ1. After an accepted invitation: "Joining the group…", no more "approval". While someone is expected, both phones look for each other, also with the app closed (pond-kit's own job, apart from the recording cycle).
- [x] FJ2. Tag pond-kit v0.6.1 before the release (tagged 2026-12-30).
- [ ] FJ3. Owner device test: accept an invitation while HopMap is closed on the creator's phone; the member comes in within a few minutes (checklist gf4).

## TG. Group folders out of the top of the files (owner, 2026-12-30)
Branch `tidy-group-folders`, with pond-kit 0.7.0 (on top of 0.6.0). In 0.1.0-beta52, which uses pond-kit 0.7.0.
- [x] A member's group folder is moved into the app's folder, groups already joined included; found again when it was moved
- [x] Leaving a group gives the share back; the files of the group are never deleted by it
- [x] Tag pond-kit v0.7.0 before the release (tagged 2026-12-30)
- [ ] Owner device test (checklist gf1 to gf3, gf5)

## RG. Rename a group (owner, 2027-01-02)
Branch `rename-group`, with pond-kit 0.8.0, the same in FrogTick and LilyPad Notes. For the next beta.
- [x] RG1. "Rename group" on the "Account and groups" screen, for the creator of the group; the name reaches every member, encrypted.
- [x] RG2. Tag pond-kit v0.8.0 before the release.
- [ ] RG3. Owner device test (checklist rg1).
