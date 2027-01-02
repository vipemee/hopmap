# HopMap — What's new

Per-release novelties, by category. Newest first. (Markdown mirror of `WHATSNEW.html`)

## 0.1.0-beta54 (vs 0.1.0-beta53), pre-release

### New features
- Settings has a new screen **Modes** with two choices. Battery: Accurate or Eco, as before. Data: **Full**, as before, or **Minimum**. With Minimum the phone sends only its last position and its status to your Murena storage: a paired desktop app shows where the phone is, without any history. Your phone records the same, and sharing with your groups does not change.
- When another app already uses the GPS (navigation, sport), HopMap uses its positions too: your trace is more precise in a walk or a ride, without HopMap turning the GPS on. HopMap does not know which app it is. It can be switched off in the Debug settings.
- The person who made a group can rename it: "Account and groups", "Rename group". The new name reaches every member, encrypted, at their next sync.

### Improvements
- Desktop app: the files HopMap writes for your paired desktop app have a new seal. The phone has less to compute for each of them, and the server can no longer pass off an older copy, or another file, as the current one without the desktop app noticing.
- Recording writes much less to the storage of the phone: the file with your account and settings is no longer written again at every check, and the encryption state is saved once per upload instead of once per position. Counted in tests with invented journeys; what it changes for the battery has not been measured.
- In a vehicle with no position at all for 30 minutes (long tunnel, underground train, GPS switched off), HopMap no longer says "in a vehicle" for hours: it says there has been no GPS signal since that time. No stop and no parking is invented, and the trip goes on with the first new position.
- Settings, Debug: the many reference values are now in closed blocks by subject. Every value is still there, with what you had set.
- Diagnostic export: the list of events keeps the rare, useful ones for much longer, because the routine ones (movement sensor, alarms) share one line per hour with their number.
- A drive without GPS signal while the recording service is not running (Android stopped it): HopMap now looks again soon and waits longer for the GPS, instead of keeping its slow pace. Android limits what an app may do in this case, so the recording service remains the reliable way.
- Diagnostic export: for each check without a GPS position, the log says what the phone answered and in which state it was, without any position.

### Good to know
- When you choose Minimum, the copies already on Murena stay there unless you tick the box to delete them. While Minimum is on they are not updated and not shortened to the history length you chose. The points recorded meanwhile wait on the phone and are sent when you go back to Full.
- Minimum with a paired desktop app needs **HopMap Viewer 0.1.0-beta10** or newer.
- Desktop app: the new seal starts by itself, once HopMap Viewer 0.1.0-beta10 or newer has asked the phone to follow it. Until then nothing changes. From then on an **older desktop app** can no longer read the files ("unknown format"): update it.
- At the first start of this version HopMap sorts what it has stored into several files. Your account, groups, pairing and settings stay as they are.
- Make a backup before this update: after the first start, an older version of HopMap cannot find the values that were moved.
- Not tried on a phone: checked with automatic tests only.

## 0.1.0-beta53 (vs 0.1.0-beta52), pre-release

### New features
- Parking: the card has a new choice, "Straight line to the parking". The arrow and one distance lead to the parking alone, whatever you walked since. The way back along your recorded steps is still there, now called "Back along my steps".
- Go to any place: touch and hold the map, then "Go to this point". The arrow points straight to it, with the distance. It works without a group and without an account. "Mark parking here" is in the same list.
- Go to a member of your group, or to your own other phone: "Direction" in their bubble. The arrow follows their newest known position, and the screen always says how old it is. If they stop sharing, the arrow stops too.
- Meeting point: touch and hold the map, then "Meet here", and choose the group. Before anything is sent, HopMap says who will see it. The members find a flag on their map, with who proposed it and until when, and get one notification that opens the direction. A group has one meeting point: a new one takes its place. Whoever proposed it can cancel it for everyone; the others can hide it on their phone. It goes away after 3 hours (Settings, Advanced). Your own position is not sent.

### Good to know
- The straight direction does not know streets, water or walls: it points as the crow flies.
- With TalkBack the direction and the distance are read aloud, at most every 10 seconds (Settings, Advanced). The direction screen also works in landscape.
- Meeting point: **every phone of the group needs this version.** An earlier one shows nothing of it, and goes on as before.
- Meeting point: with HopMap closed, the notification comes at the next upload slot, within about 5 minutes, later when Android holds a phone at rest. While recording is off on a phone, nothing comes until HopMap is opened there.
- Three new values in Settings, Advanced.
- Not tried on a phone: checked with automatic tests only.

## 0.1.0-beta52 (vs 0.1.0-beta51), pre-release

### Fixes
- Groups: on the Murena account of someone who was invited, the folder of the group is now in `HopMap/`, no longer at the top of their files under a name like `1c90173f…`. Folders already there are moved at the next sync. If it is moved by hand, the app finds it again.
- Leaving a group takes its folder out of your files at once.
- Someone who leaves a group no longer stays among its members. The others first see "has left the group" next to the name; the name goes, and the access with it, once the phone of the group's creator has synced. Someone who left with an earlier version is removed by the creator with "Exclude".

### Improvements
- After you accept an invitation, the app no longer says that the group's creator has to approve you: nobody has anything to approve. While someone is invited, the creator's phone looks for their answer by itself, every minute or so at first (Android may delay this on a phone at rest), so the new member comes in sooner. The creator's phone still has to be on and connected.
- Someone invited appears in the group at once, with what became of it: being sent, waiting for their answer, or why the server refused. "Cancel" takes the invitation back. An invitation no longer waits for a sync to end, and is not lost when the app is closed.
- The sign-in text and the guided tour say it plainly: the members of a group only reach the folder shared with that group, never the rest of your Murena account.

### Good to know
- **Update every phone of your groups.** Two phones on the same Murena account: one left on an earlier version no longer finds the folder of the group and forgets the group.
- Leaving a group needs a network now, so that the others are told.
- HopMap now uses the same version of the shared account and groups code (pond-kit 0.7.0) as FrogTick and LilyPad Notes.
- Not tried on a phone before this release: checked with automatic tests and a server in memory only, never on a real Murena account.

## 0.1.0-beta51 (vs 0.1.0-beta50), pre-release

### Fixes
- Drives are no longer lost while the phone is awake. When another precise position came before the GPS, HopMap stopped waiting for the GPS, then refused that other position: on one drive nothing was recorded for 15 minutes. It now goes on waiting for the GPS as long as planned. This also helps at the start of a drive.
- After a movement is noticed, the next check comes sooner, as intended. In a vehicle it used to come up to a minute late instead.
- When Android puts the recording to sleep, the backup alarm really takes over a check that is late. Until now it often skipped it.
- With the recording service off, the alarm now follows the same rules as the service: it knows when the phone lies still, counts the steps, sees a drive without GPS and finds the parking place. While you drive, it can check more often than once a minute.
- A parked phone no longer goes back to "in a vehicle" because of two positions without a speed.
- The start of a drive is no longer taken for a walk when the step counter saw no step, or when the position does not come from the GPS.
- No GPS signal: positions refused just after the last GPS position now count too, so the app says "no GPS" and slows down as it should.
- Days: after you correct a drive to a bike ride, the stay that follows is no longer called a parking in the shared trace. The days on this phone are labelled again; days already sent keep their labels until you tap "Re-analyse and share".

### Improvements
- When the GPS stays silent but other precise positions show a drive, the GPS stays on and HopMap checks every 30 seconds instead of every 3 minutes. Those positions are not recorded, shown or sent.
- The recording service, the backup alarm and the refresh of the map never measure at the same time. If a check is already running, the map shows the position of that check.

### Good to know
- Battery: while the phone moves, or up to 10 minutes after a GPS position, a check can keep the GPS on for some seconds more (usually 5 at most, 12 with a good signal, 30 for a retry after a movement). No change for a phone that has been still for longer.
- Battery: more GPS use while driving or walking with the service off, and a few more checks in a vehicle. Fewer checks caused by the motion sensor while you already walk or drive. A phone that lies still: no change expected.
- Five new values in Settings, Advanced.
- Not tried on a phone before this release: checked with automatic tests and recorded days only.

## 0.1.0-beta50 (vs 0.1.0-beta49), pre-release

### Fixes
- Recording starts again by itself after an update of the app, after a restart of the phone, and when the phone has stopped it. Until now it stayed reduced until HopMap was opened, and drives were partly missed. HopMap needs "location all the time" for this. If you switched recording off, it stays off.
- Group map: "still for 45 min" is no longer said of a phone that has travelled. The time starts again when the phone is at another place, and a phone whose last GPS position shows a speed is shown as moving.
- Group map: a position measured minutes ago is no longer taken for a new one. The frog waits until their phone has really measured its place or checked it again.
- The start of a drive is confirmed when a single fast GPS position is followed by a position clearly further away.
- Settings: with a large font, the buttons of "Export diagnostic backup" can be reached again: the text and the boxes scroll. The same goes for the phones list and "Open in another app".
- Days: a car in town right after another drive is no longer taken for a bike. The days on this phone are guessed again; your own corrections are kept.

### Improvements
- If Android refuses to start the recording again several times, one notification says so.

### Good to know
- After a tap on a member's icon, a first answer can still take up to about 5 minutes: their phone looks for requests at each upload.
- A real bike ride that begins within minutes of a drive can be shown as a vehicle: touch and hold the trip to change it.
- Both phones need this version for the group map fixes.
- Not tried on a phone before this release: checked with automatic tests and recorded days only.

## 0.1.0-beta49 (vs 0.1.0-beta48), pre-release

### Improvements
- "Account and groups" is the same screen as in FrogTick and LilyPad Notes: the account first, with sign in and sign out (which moved up from the bottom), then the groups.
- Map: the three status icons sit closer to the top, just under the title bar; the steps chip and the messages move up with them. Their size is unchanged.

### Good to know
- Not tried on a phone before this release: checked with automatic tests only.

## 0.1.0-beta48 (vs 0.1.0-beta47), pre-release

### Improvements
- A group member who does not move no longer looks lost. Their bubble says "Here, still for 35 min · checked 2 min ago" instead of the age and date of an old position; "Moving · position from 2 min ago" when they move; "Probably still here · last news 25 min ago" when news is late. The phones list says the same. Problems (location off, no network, ...) and members on an older version are shown with the age of their position, as before.
- The ages in an open bubble stay up to date.
- Days: tap anywhere on a line to open its menu (show on map, export GPX...); touch and hold to change the activity of a trip, or to rename or remove a place. The pencil and the cross are gone. TalkBack offers the same actions.
- Days: the activity of a trip is a picture; a tick means that you chose it yourself.
- "Vehicle", "Car" and "Other vehicle" are now one activity, "Vehicle", in the days, the statistics, the calendar and the exported tracks. Train, bus and tram stay separate. Your earlier choices are kept and counted.
- The Parking button is beside the round button at the bottom right: it no longer covers the timeline of My trace.

### Fixes
- The start of a drive is seen sooner: leaving a car park slowly, a short drive, or a car taken right after a walk. At most one more GPS fix per check, and only when a drive seems to start.
- Parking: when you drive away from the parked car, the parking is removed (a bus or a train taken within 100 m of the car removes it too). A short drive that was not noticed at the time now gives the new place.
- Parking: GPS lost inside the parked car no longer prevents the parking from being recorded.
- Group map: during an update, the members no longer disappear behind a "Member pt" with a default icon. That was your own phone, drawn without its name. The map now shows the last known position of each person at once, and keeps it when the update fails.
- In a vehicle, the group receives the newest position measured, not the one of the last recording check. No extra GPS and no extra upload. The phone in the vehicle needs this version.
- A place sent again without a new measurement keeps its own time in the bubble and in the phones list, and the bubble says that their phone answered without a newer place.

### Good to know
- A drive can still be seen up to about a minute and a half late.
- The desktop app of today still shows "Car" and "Other vehicle" for choices already sent.
- Not tried on a phone before this release: checked with automatic tests and recorded days only.

## 0.1.0-beta47 (vs 0.1.0-beta46), pre-release

### New features
- Group map: tap a member's icon (or their line in the phones list) and its bubble stays open. While their phone has not sent anything new, a small frog hops between two lily pads. When news arrives, the icon hops in place, or to the new place; the map moves only if that place cannot be seen. If nothing comes within about 5 minutes, or their phone refuses, the bubble says so.

### Fixes
- The bubble of a group member no longer closes by itself at each reading of the positions.
- After changing the group shown on the map, its members are asked for fresh positions at once, not up to 4 minutes later.

### Good to know
- Their phone may answer later than 5 minutes (night mode, Android sleep); the icon still moves if the bubble is open.
- Not tried on a phone before this release: checked with automatic tests only.

## 0.1.0-beta46 (vs 0.1.0-beta45), pre-release

### Improvements
- The app now says where to get the desktop app for your computer (Windows, Linux): the addresses of the download page and of the GitHub project, to type, copy, send to yourself or open. On "Associated device", and from the guided tour and About.

### Good to know
- Not tried on a phone before this release: checked with automatic tests only.

## 0.1.0-beta45 (vs 0.1.0-beta44), pre-release

### Fixes
- After a drive, walking away from the car ends "vehicle" at the second check that counts steps at a walking speed, about 1 to 4 minutes after the first steps, depending on how often the position is checked. It could take 7 minutes or more before.
- A short pause while walking away no longer restarts the 5 minute wait.
- In the journal, the walk starts at the first steps: its distance, time and steps are no longer counted in the car trip.
- The parked car is no longer placed further along your walk when you walk away quickly.
- The sign-in text and the guided tour said, or let you think, that your trace survives a lost or reset phone. That was wrong: its copy in Murena cannot be brought back to a new phone. Only a computer paired beforehand can still show your trace. Nothing else changes.

### Good to know
- This needs the step counter (Settings: Count my steps). Without it, "vehicle" ends as before.
- Days already recorded are not changed: the trips of 24 and 27 December are not repaired. The values are in the advanced settings.
- Not tried on a phone before this release: checked with automatic tests and by replaying a recorded trace on a computer.

## 0.1.0-beta44 (vs 0.1.0-beta43), pre-release

### Fixes
- Signing out lost your groups for good. They are now paused: sign in again to the same account on this phone and they come back, with their members, the group shown on the map, your choice to share your position, and what changed meanwhile.
- Signing in to another account neither shows nor touches the groups of the first one.
- A shared position that could not be deleted at sign-out, for lack of network, is deleted when you sign in again.
- A server that no longer shows your account's files is no longer taken for a deleted group.

### Good to know
- Groups already lost by signing out of beta43 cannot be recovered: create them again.
- Signing out still stops recording, and it does not start again by itself when your groups come back: start it when you want to share.
- To leave a group for good, leave it (or delete it) before signing out. The keys of your groups stay on the phone, encrypted, while you are signed out.

## 0.1.0-beta43 (vs 0.1.0-beta42), pre-release

### Improvements
- Account and groups are now one screen, the same as in FrogTick: sign in, create a group, invite, accept an invitation, exclude, compare the safety numbers, leave, sign out.
- Inviting is simpler: type the Murena account or e-mail address of the other person. The invitation appears by itself in their HopMap, under Account and groups; there is no link to send any more, and nobody has to approve by hand.
- Each group has its own switch "Share my position with this group". It is off until you agree, also for the person who creates the group. Agreeing sends your last known position at once, and someone who has just joined no longer waits for the next one.
- With several groups, "Show this group on the map" chooses the one the map shows.
- A tap on the icon of a member shows their Murena account, for everyone in the group.
- A position that could not be taken away from a group for lack of network (sharing switched off, recording stopped) is taken away later.
- The sign-in window adapts to large fonts and to landscape, and can also create a Murena account.
- On the Account and groups screen, pull down to refresh the groups and look for invitations.

### To do after the update
- Groups must be created again: one member creates the group and invites the others, and everyone needs this version. Your groups of earlier versions are removed from the phone, and HopMap says so once. Your account, trace, settings and associated device are kept.
- The encrypted folders of the old groups stay in the HopMap folder of their creator's Murena files: delete them there. HopMap only deletes your own last position from them.

## 0.1.0-beta42 (vs 0.1.0-beta41), pre-release

### Fixes
- Group invitations sent to another account are now looked for in the right place: HopMap expected the folder path as the person who shared it sees it, and so ignored them.
- A group folder that the server renamed with "(2)", or that sits in a share folder whose name has spaces or special characters, can be joined.
- Joining a group only uses a folder whose invitation matches the one you accepted, no longer any folder with the right name.
- A refused or cancelled invitation, or one for a group you left, is not offered again; a new invitation is.
- The invitation dialog no longer comes back while you are joining.

## 0.1.0-beta41 (vs 0.1.0-beta40), pre-release

### New features
- HopMap is available in French. It follows the language of the phone (English for any other language). On Android 13 and newer the language of HopMap alone can also be chosen in the phone's settings.

### Improvements
- Counts read correctly in the singular ("1 step", "1 trip"), and numbers follow the format of the phone's language.

## 0.1.0-beta40 (vs 0.1.0-beta39), pre-release

### Fixes
- The way back after a short stop is no longer lost: after a walk or a ride ends, the phone checks every 90 s for 20 minutes before going back to the normal stopped delay (every 2 minutes in Eco). Indoors, without a fix, it slows to every 3 minutes. During those 20 minutes Android's alarm icon stays visible.

### Improvements
- While stopped, the phone's motion-detect sensor (when there is one) can now also start a check, at most once per 3 minutes. The log says which sensor woke the app.
- Advanced settings: the duration and pace of the checks after a trip, and a switch for the motion-detect sensor.

## 0.1.0-beta39 (vs 0.1.0-beta38), pre-release

### The map shows the whole trip, place or period (OF-C3; dev1)
- A tap on a place or a trip in a day, or "Show the trace" in Stats, now shows all of it, clear of the buttons and the panel. Before, the map went to your present position instead. It then stays where it is until you move it: a new position does not move it any more.
- Stats > All shows the whole trace, no longer only the last hours of movement (the setting for those hours is gone).
- Technical: the log says why the camera moved and with which zoom, without any position.

## 0.1.0-beta38 (vs 0.1.0-beta37), pre-release

### Simpler settings (OF-B; dev1)
- Two modes: Accurate (15 s in a vehicle, 1 min walking, 15 min stopped) and Eco (2 min, 5 min, 1 h). The basic settings are the mode, your icon, your username, the device name and a normal switch for counting steps, which asks for the permission when it is missing.
- If you had chosen your own ranges, they are kept as "Custom" with the same average pace.
- Advanced: one target delay per movement, one sharing delay for all movements (5 minutes unless you had chosen another), watch requests, diagnostic backup, delete all my trace. Every other setting is under Debug.
- Sharing with the group: a vehicle is now shared every 5 minutes by default (was 1 minute).
- "Associated device" is its own menu. The note about steps left About.

### Username (OF-B6, OF-B7; dev1)
- The name you choose is shown on the map in place of the animal's name, to you and to your group. It travels end-to-end encrypted with your position, and only if you typed one. Older versions ignore it.
- A tap on an icon also shows the Murena account, when this phone knows it: yours, and the member who invited you or whom you invited.

### Journal and map (OF-C; dev1)
- Days opens with today selected. "At least" is gone everywhere.
- The Trace card left the Journal; Stats shows the trace of the period you look at.
- A trip, a place or a period is shown whole on the map. The trace button is only there while a trace is displayed, and brings you back to where you came from.
- Every point of a trip shows the activity of the trip, also after your correction.
- A small cross removes a place between two trips of the same activity and joins them (it can be brought back). A pencil names a place; the name is used at every later visit and is kept beyond the recording period.
- The card of an icon only says what is useful. A hidden warning hides its message; it stays in the menu "Warnings" while it is true.

### Recording on time (OF-A; dev1)
- When a check is due and the app sleeps, the alarm now wakes it at once instead of waiting up to 2 minutes; the alarm while stopped is exact when Android allows it.
- After a movement that turns out to be nothing yet (walking to the car), three quick checks follow, so the start of a ride is caught earlier. Two points one second apart are no longer both kept.
- A walk is no longer cut by one late check or one zero speed reading. Without step data, a slow ride is no longer called a run.

### Guided tour (OF-D1; dev1)
- A new interactive tour: alone or with others, with or without an account, who can see what, battery, finding a lost phone, your name and icon, and every authorisation with its reason. It ends on the real buttons of the map.

## 0.1.0-beta37 (vs 0.1.0-beta36), pre-release

### The phone labels your trace for the desktop viewer (PH-1 to PH-5; dev15)
- The phone now decides, on the device, what you were doing at each point of your trace: walk, run, bike, vehicle, rest or parking, and groups the points into phases (a walk, a drive, a stay). It sends these labels, sealed, only to your own desktop viewer (in the trace copy, and in the day summaries when you switched them on); the viewer no longer has to guess. Labels carry no position and no address. An older viewer ignores them, and an older trace has none.
- The newest phase of a trace is shown as "not final" until the next one starts; older ones are final.
- Settings has a new "Re-analyse and share" button. When a later version of the analysis labels your days differently, days already sent keep their old labels until you tap it (you see how many days and about how many KB). Today there is nothing to re-analyse.
- Settings has a switch "Send activity labels to the desktop viewer" (default on; dev16). When off, the viewer gets plain points.
- Technical: labels cost about 4 bytes per point on a real export of 86 points (1.3 percent of the trace copy; a group is written only when the phase changes, so denser traces cost less per point); a switch `phases_upload_enabled` (default on) turns them off.


### Choose your device name (DN2; dev14)
- Settings has a new "Device name" field. Type a plain name (for example "Vincent's S10") and tap Save: the desktop viewer shows it after the next upload. Leave it empty to use the maker and model. The name stays on the phone and is sent only sealed, to your own viewer.


### Your phone has a name in the desktop viewer (DN1; dev13)
- The phone now tells your own desktop viewer its name, by default the maker and model (for example "Samsung SM-G973F"), instead of leaving the viewer to show an id. The name travels sealed, in the same files as the trace copy and the status, so the server cannot read it, and it is written again after "Delete all my trace". Nothing is sent to a group. Older viewers ignore it.


### Comments corrected (CR-C5; dev12)
- Internal, no visible change: the class docs of the location service, boot receiver, sync receiver, significant-motion watcher and solo sync no longer mention WorkManager, a thread that is not used, or the old day-file layout.

### One distance function (CR-C6; dev12)
- Internal clean-up, no visible change: the great-circle distance existed three times (location filter, position policy, days); it is now one `util.Geo` object, with a unit test. `PositionFilter` no longer owns it, so it can be removed later (A2-7, A5).

### Less work per position upload (CR-C4; dev12)
- The phone no longer encrypts a position it does not send: the shared-group history copy is only sealed when history is uploaded, and the current position is only sealed when it is newer than the last published one. Fewer MLS operations (each also saves the group state), so slightly less battery. Nothing changes on the server.


### Recording-off banner readable (BF1 follow-up; dev9)
- The red "Recording is OFF since ..." banner now has its own light amber background with dark red text and a red outline, readable in the light and the dark theme (it was red on a dark chip).

### Battery: the viewer copy reads only the days it needs (CR-I3; dev10)
- A viewer delta and the rebuild of one history day no longer decrypt and parse the whole 30-day trace every 15 minutes: only the UTC days that can hold new points are read. The result is the same (unit tested against the whole-trace version). The full viewer base, written rarely, still reads everything.

### Viewer copy: a blocked delta number no longer blocks every later delta (CR-B8; dev11)
- If the phone died after a delta upload worked but before its number was saved, the next try used the same name, got "already exists" and every later delta failed the same way. The number now moves on to the next free one (the viewer tolerates gaps), up to a setting (default 20).

### Crash and ANR stacks are no longer cut to 400 characters (CR-B13; dev11)
- A crash, a failed start-up and the "main thread blocked" dump are written as one line with a larger cap (4000 characters, setting) and keep it in the diagnostic export, so most of the stack is there.

### Build: unused JitPack repository removed (CR-S4; dev11)
- The Gradle build no longer lists jitpack.io; nothing used it (the MLS library is on Maven Central).

### Device transfer no longer copies the encrypted data (CR-S2; dev11)
- On Android 12+ a phone-to-phone transfer or cloud backup copied the encrypted files without their Keystore keys, which could stop the new phone from starting cleanly. Nothing is copied now (rules file).

### Smaller stored position JSON (CR-C7; dev11)
- The GeoJSON of a fix is stored and padded compact instead of pretty-printed.


### Trace view: a new point no longer moves the map (U9; dev build 0.1.0-beta36-dev6/7, branch bf-fixes-main)
- In "My trace" the camera is fitted to the trace once, when you open it (or tap the trace button again to ask for it). A newly recorded point, a refresh or a poll only adds to the line and never changes the centre or the zoom, whether or not you panned. Recentring on your own position stays in the live view only.

### Battery: the main-thread watchdog only runs while a screen is visible (CR-I4; dev8)
- The ANR watchdog no longer wakes a thread and the main looper every second in alarm and service processes that never show a screen. It runs while an activity is visible (and always in debug builds).

### Gap reason kept when the first fix is rejected (CR-B14; dev7)
- The reason of a recording gap ("phone was off", "service killed", ...) is now cleared only when the point that carries it is accepted. Before, a rejected first fix after the gap (kept in the raw trace only) used it up, and the next filtered point, which Days and the viewer read, had no reason.

### Group history purge (CR-B15; dev7)
- The cleanup of old group history folders never deleted anything (the folder name was read as empty because the address ends with a slash). It now reads the day like the solo purge does; covered by a unit test.

### Missed moves on the beta phone: recording switch-off warning, motion retry, delete-all recovery (BF1-BF3; dev build 0.1.0-beta36-dev6/7, branch bf-fixes-main)
Found in the beta36 export of Dec 16 to 20: recording had been switched off by one accidental tap and nobody noticed for three days; many motion wake-ups got only a coarse fix and went back to sleep for 15 to 30 minutes; after "Delete all my trace" history uploads failed for 16 hours.

Fixes
- **Recording switched off without notice (BF1).** While recording is off the map shows a red banner "Recording is OFF since <date time>. Tap to turn on." (tap = turn on). A manual refresh while recording is off says that nothing is recorded. Switching recording off with the round button stops at once and shows an 8 s UNDO snackbar (owner answer bf-q1 = B; no dialog). Every start and stop is written to the diagnostic log and the event log with its cause (button, auto_start, ...). Reminder notification after 2 hours with recording off (owner answer bf-q2 = B): setting `recording_reminder_hours`, default 2, 0 = no reminder; turning recording on (or UNDO) cancels it.
- **Motion wake-up with only a coarse fix (BF2).** A cycle started by significant motion (or by its own retry) that gets no acceptable fix is retried after 45 s with a 30 s GPS wait, at most 3 times per motion trigger, instead of waiting the stopped interval. Settings `motion_retry_max` (3, 0 = off), `motion_retry_delay_ms`, `motion_retry_wait_s`. The hourly counters line shows `motion_retries=`.
- **History uploads after "Delete all my trace" (BF3).** Already fixed by F3 in beta36 (hist/ and the day folder are recreated, one attempt). New here: when the solo root is gone too, the parent chain is created as well.



### From cr-fixes-main (0.1.0-beta36-dev1, code review CR of 2026-12-17)

### Fixes
- **The trace can no longer be lost after one Keystore error (CR-B1).** When the stored key of the trace database could not be read at start, a new key was written over it and the whole trace became unreadable for good. Now the stored key is never replaced: the database is not opened and is retried at the next access; only a Keystore key that is certainly gone lets a new key be made, and the old one is kept aside. Nothing is uploaded from an unreadable store (the viewer copy is not replaced by an empty trace).
- **"Delete all my trace" deletes the upload queue too (CR-B2).** The queued points were uploaded again after the deletion. The queue, the point held back by thinning, the acceptance and speed windows (last accepted coordinates) and the last status go with the trace.
- **"Delete all my trace" on Murena, step by step (CR-B3).** One failed step (for example the history folder) no longer stops the others. What could not be deleted is remembered and retried at the next upload, and nothing else is uploaded before it is done. The history folder goes with one request.
- **Unpair follows the contract (CR-B16, 3A).** Unpair writes a sealed "unpaired" marker for the desktop app, deletes the viewer copy and its delta files, and starts the viewer copy state from zero. "Delete all my trace" keeps the pairing: the desktop copy becomes an empty trace instead of disappearing, so the desktop app no longer forgets the phone. A new pairing starts a fresh base (also cures CR-B7: no day-long wait for deltas after a re-pairing). Contract: docs/UPLOAD-LAYOUT.md section 5.1.
- **No ciphertext leaves when the MLS state was not saved (CR-B5).** A failed save of the encryption state was ignored, so a restart could reuse a key and nonce. Now the encryption fails instead (decryption stays tolerant).
- **The low battery warning ends (CR-B4, second half).** It is cleared when the phone charges or is back at 20 % (Advanced setting), even if the "battery OK" broadcast was missed. (The shutdown half was fixed in beta36, F2.)
- **One alarm per upload slot, not two (CR-B9).** The safety-net alarm set while a slot runs no longer fires again 1 second later.
- **The alarm cycle is not put to sleep halfway (CR-B10).** A partial wake lock with a hard limit (Advanced setting, 120 s) keeps the CPU on until the cycle ends. New permission: WAKE_LOCK (normal permission, no prompt).

### Security
- **Plaintext exports are deleted (CR-S1).** The diagnostic backup (the whole trace in clear) and shared GPX files are deleted 10 minutes after the share (Advanced setting) at the next start or return to Settings, and at once by "Delete all my trace".

Tests: CrB1DataKeyTest, CrB2WipeTest, CrB3ServerWipeTest, CrB4BatteryGaspTest, CrB5PersistTest, CrB9SlotAlarmTest, CrS1ExportFilesTest. Not seen on a device (deploy hold).

### Improvements (owner decisions 2026-12-18)
- **My trace opens on your last movement (UI-A3b, 8B; dev2 opened on the latest day, 3A).** The map frames the last hours of movement (3 hours before your last move, Advanced setting) and the place where you then stayed, so a stay of several days no longer opens on one lone pad; the frame sits above the info panel. Zoom out to see everything; the time slider and Find a moment still reach every point. A period opened from Days still shows that whole period. Tests: TracePondTest (7).
- **The animal is never hidden behind the panel (UI-A3b, 9A).** A pad behind the info panel or the buttons counts as off-screen: a hop, a tap on a pad or the slider pans the map so the animal shows above the panel. Test: TraceHopTest (4).
- **No more log flood when My trace opens (10A).** Opening My trace downloaded every upload file of `hist/` and wrote one line per point "undecryptable ... (local cache used)" (about 480 lines on the dev phone, also in beta34): this phone cannot decrypt the points it encrypted itself (MLS forward secrecy: a sender keeps no key for its own messages), so the reading was useless. It is now off by default (Advanced setting "also download the server history"), and when on it writes one summary line per refresh and does not fetch an upload file again once it proved unreadable. Faster opening, less data and battery. Nothing on the phone is lost: the local trace holds every point.
- **The frog stays where you hopped (UI-A3b-11, owner feedback on dev3).** While My trace was open, the map poll (every 20 s) drew the trace again and put the frog back on the newest pad and the camera back on the opening frame. Now the trace is drawn again only when it changed; the selected pad is kept by its time (a user on the newest pad follows a new point, the others stay where they are) and the camera stays where you left it. In My trace the poll no longer downloads this phone's own position file (pos.bin, about 1 KB every 20 s), which only the live map shows. When a hop pans the map, the frog lands in the middle of the part above the panel, not at an edge (dev5: the map scale is per density-independent pixel; dev4 put the frog too high). Tests: TraceHopTest (6).
- **Unpair keeps your history on Murena (q14 A).** Unpair only ends the desktop pairing; the encrypted history (`hist/`) is deleted only by "Delete all my trace" (contract: docs/UPLOAD-LAYOUT.md 5.1, docs/PAIRING-V2.md 9).

### New features (from ui-a3b)
- **My trace looks like the viewer, and the animal hops (UI-A3b).** The trace screen now draws the viewer's pond instead of a blue line: a lily pad per point, fading with age, in the pad colours of your animal (Settings > My icon, the frog by default); ONE bigger pad per stay; dashed hop arcs between successive pads (the viewer's curve), coloured by activity with the shared palette (walk green, vehicle orange, still or unknown grey); the grey long dash across a data hole stays. Your animal sits on the selected pad. A tap on the left half of the map hops it back one pad, on the right half forward, with a short hop along the arc; a tap on a pad hops straight there; the map follows when the pad is off-screen. The buttons, the time slider, Find a moment and the info line stay; a first hint says "Tap the left or right side of the map to hop". Pans, zooms and taps on a marker or a popup are never hops.
- **My trace is one tap away (UI-A3b).** A new trace button next to the live-position button on the map (before, My trace was only in Journal > Trace).
- New Advanced settings (with Reset): the hop duration (450 ms), the share of the map width that hops (50 %, 33 % gives thirds), and the most arc points of a long trace (40000). Tests: TracePondTest (6), TraceHopTest (3).

## 0.1.0-beta36 (vs 0.1.0-beta35)

### Fixes from the 17 December beta35 log (F1-F8, UI-A3)
- **Steps (F1).** The recording service now keeps ONE batched step-counter listener (about 10 minutes of batching, the hardware counter does the counting, the battery cost is very low) instead of a one-shot read per cycle, which never received a value. Steps = 0 from a counter that never moved is treated as unknown, not as "no steps". The day total and the baseline are in the Days screen and the diagnostic export.
- **Shutdown warning (F2).** A "shutdown" warning from before a restart is dropped at the first start after a new boot; tapping the warning on the map offers to hide it until the reason changes.
- **Upload after "Delete all my trace" (F3).** The history folder on the server is recreated when it is missing, an empty server trace is no error, and a cancelled job is never shown as an error.
- **Activity guess (F4).** A walk of 5.9 km/h without step data is a walk, not a bike (the no-steps bike branch needs 8 km/h), and a single GPS spike no longer inflates the distance.
- **Vehicle ends sooner (F5).** The vehicle state holds 5 minutes after a slow ride (15 minutes only after a fast one: train, car in a tunnel), ends when few satellites are used for 2 minutes, and one slow reading with a low speed between fixes downgrades after 1 minute.
- **Missed rides and walks (F6).** A move proven by the distance between two fixes (at least 2.5 m/s, at least 5 times the accuracies, over 2 minutes) asks for one extra GPS fix and upgrades at once; a walk read as zero speed is checked the same way; a fix borrowed from another app must be GPS and at most 10 seconds old; the next check comes within 1 minute after a displacement.
- **Fewer holes, a quicker car (F7).** The 12 second fix wait also applies while stopped, a cycle that ended coarse is retried once after 60 to 90 seconds, the continuous GPS in a vehicle has no minimum distance (was 20 m), a real jump in a vehicle is no longer rejected as drift, and the continuous GPS starts at the first credible reading.
- **Log (F8).** One line per movement evaluation (state, candidate, speed and provider, implied speed, displacement, probation); the first upload failure with its verb and HTTP code; the gasp and the server history folder state in the export.
- **Trace screen (UI-A3).** My trace uses the viewer's design: a grey long dash across a data hole, one marker per stay (a stay that was merged into one point is a stay, not a hole). Two buttons and a tap on the left or right third of the map move the highlighted point to the previous or next one; the info line shows number, date and time, accuracy, source and activity.
- Every threshold is an Advanced setting with Reset. Tests: F1StepsTest, F2GaspTest, F3UploadAfterDeleteTest, F4GuessTest, F5VehicleEndsTest, F6MissedMovesTest, F7HolesTest, F8LoggingTest, TraceDesignTest, TraceHopTest.

## 0.1.0-beta35 (vs 0.1.0-beta34)

### The map point shows the whole-trace number, also inside a period (EX2)
- Touching a point of the trace now shows its number ("#1760 ..."): the number among all the points of the trace, the same as the `row` of the diagnostic export, the issues list and the viewer. Before, a period filter made the map count from 1 again. The "Find a moment" answer ("nothing recorded between ... (point N)") uses the same numbers. The count inside the period is dropped.
- Tests: Ex2Test (4 tests).

### A trip is no longer built across a long data hole (D-SPLIT)
- A drive that had an 85 minute hole in the middle (no GPS signal) used to be shown as one 98 minute trip. A data hole longer than 20 minutes (Advanced setting, 0 = never split) now splits it: a trip before the hole and a trip after it, each with its own time, distance and activity. The hole stays recorded in the day (its reason, and the "at least" figures), it is just not drawn as a trip. A shorter hole stays inside one trip as before.
- Contract (viewer): no field change, the day summary has more and shorter trips: docs/DAYS.md, section D-SPLIT. Tests: DSplitTest (5 tests).

### The continuous GPS in a vehicle no longer takes coarse fused fixes (MV13)
- In the vehicle state the continuous position request now asks for the GPS provider only. Before, it also asked the fused provider, which delivered coarse fixes (10000 m) that were rejected but could keep the vehicle state alive. The fused provider is still used when GPS is switched off. The points keep `src` = own_continuous.
- One Advanced setting restores the old behaviour (Reset restores the new one). Tests: Mv13Test (5 tests).

### Fix wait experiment: 10 s instead of 5 s with many satellites (MV12)
- The beta34 log had 41% of the fresh-fix cycles ending without GPS after 5 s, half of them with 8 or more satellites used. For one-day experiment the wait after the first fix is now 10 s instead of 5 s, only while 8 or more satellites are used in the fix and the phone is not still (the stopped state keeps 5 s). Cost: at most 5 s more GPS in such a cycle.
- Each cycle logs one line: "fix wait: N ms (base 5000 ms, extended=yes/no, satellites used=N), outcome=GPS|coarse". After one day count the lines with outcome=coarse against the total (41% before).
- Advanced settings (on by default, Reset restores): on/off, the longer wait, the satellite count. Tests: Mv12Test (5 tests).

### The alarm takes over a late vehicle cycle sooner (MV11)
- When the foreground service is late (its timer sleeps with the phone), the alarm used to wait 120 seconds before running the cycle itself, so a vehicle cycle planned at 15-30 s could run only after 2-3 minutes. The wait is now 2 times the planned interval (at least 30 s, never more than 120 s), so such a cycle is taken over after about 30-60 s. The 60 s motion debounce is unchanged. The log line says which grace applied.
- Two Advanced settings (factor 2, minimum 30 s; factor 0 = the old fixed 120 s). Tests: Mv11Test (4 tests).

### Motion type: a plain "Vehicle" to choose, no "?", bold when you set it (UI-A1, UI-A2)
- The correction list now has "Vehicle" (the detector's own word) between Bike and Car, so a vehicle trip can be confirmed without choosing car, bus or train. Car and Other vehicle stay. A confirmed "Vehicle" keeps the Car colour and counts as "vehicle" in the statistics.
- The motion type is shown as a plain word: the "?" after a guessed type is gone (trip card, day timeline, Stats). The word is bold when you changed or confirmed it, normal when it is only the app's guess.
- Contract: docs/DAYS.md section 2 lists `vehicle` among the corrections (`mode_user`). Tests: Ui1Test (5 tests) and the existing label tests updated.

### A point of the diagnostic export carries its row number (EX1)
- Each point of `traceFiltered` has `row`: its 1-based number among the points of the whole stored trace, in time order, the number "#N" of the issues list. The export is simplified (points on a straight line are dropped) but the points that remain keep their original number. Events have none. A raw point has `row` only when it was stored (same time as a filtered point and not rejected or provisional).
- Contract for the desktop viewer: docs/POINT-FIELDS.md section 2. Tests: Ex1Test (5 tests). Note: with a period filter on the map, the map counts from 1 again inside the period; the exported row is the number in the whole trace.

### Each point says where its position came from (PS1)
- A stored point can carry the optional property `src`: `own_fresh` (a fix the app waited for), `own_continuous` (the app's own continuous GPS in a vehicle: the 5 s grid) or `borrowed` (a fix another app obtained, reused to save the GPS, or the last-known fallback). Old points have none and read as "unknown". It costs a few bytes per point and no GPS time.
- Contract for the desktop viewer (task V-I5): docs/POINT-FIELDS.md. Tests: Ps1Test (5 tests).

### The status tells the real last check, never "GPS" for a coarse one (ST2)
- The status now carries `lastCheckTs` (the time of the last position check, a cycle that tried for a fix) and `lastCheckSrc` (`gps`, `coarse` or `none`). The sentence on the phone says "checked 20:16, approximate" for a coarse fix, "checked 20:16, GPS" only for a good GPS fix, and no source when the check found nothing. Before, "checked" was the time the status was written (a heartbeat) and the source was that of the last accepted fix, so the sentence could say "checked 20:26, GPS" while the real check at 20:16 was a coarse fix.
- Old data and old phones: unchanged sentence. Contract (for the desktop viewer, task V-I4): docs/STATUS-REPORT.md sections 2 and 11. Field names are camelCase like the rest of the status; the viewer reads `last_check_ts` / `last_check_src` too.
- An upload answered HTTP 423 (locked by a concurrent writer) is retried once after 1.5 s (Advanced setting, Reset restores it); the log of 2026-12-15 had 6 of them. Tests: St2Test (10 tests).

### No "walking" without evidence (MV9)
- The log of 2026-12-15 had three false walks (16:27, 17:57, 19:36): a significant-motion trigger plus a coarse or network fix with 0 steps turned "stopped" into "walking" through the accelerometer branch, and the "walking" points moved 2 m. Now walking needs steps, or a GPS speed of 0.5 m/s or more from an accurate fix (30 m), or the speed between good fixes; the accelerometer alone never changes the state.
- The speed field of a non-GPS fix (fused, network) is ignored by the movement state (spikes of 69, 80 and 318 m/s were seen with 3-5 m accuracy), and by the marker's motion icon. Trip statistics (mean, p50, p95) never read that field: they come from the distance between stored points.
- Days: a move that lasts longer than the stay time (5 minutes) and whose mean speed is below 0.5 km/h is a stay, not a trip: the 1h54 "walk" of 249 m and the 1h49 "bike" trip that were stays are no longer trips. A trip across a flagged data hole is unchanged (kept whole, the hole is flagged).
- Advanced settings (Reset restores them): "walking needs evidence" on/off, and the slow-trip speed (Days, 0 = off). Tests: Mv9Test (12 tests, synthetic).
- Side effect: a phone without the step-counter permission now finds a walk only by GPS speed; the steps permission row in Settings is the remedy.

### A still phone leaves "vehicle" within about 2 minutes, even with no good GPS fix (MV8)
- The log of 2026-12-15 showed the state stuck on "vehicle" for 38 and 25 minutes after the car stopped. Cause found in the code: after 3 cycles with only coarse or non-GPS fixes the "no GPS signal" mode stopped feeding the movement state machine, so nothing could end the vehicle state (before that, a coarse fix kept the 15 minute hold).
- New rule: state "vehicle", the accelerometer reports stillness (the existing still delay, 90 s) and the cycle brought no good GPS fix (nor does the continuous GPS have one): the state becomes "stopped" at once. A good GPS fix is never overruled. Same rule in the background worker.
- The "no GPS signal" mode (cycles every 3 minutes instead of 15-30 s) starts at the FIRST coarse cycle while the phone is still in vehicle state.
- Two Advanced settings (Reset restores them): the rule on/off, and "no GPS signal at the first coarse cycle". Tests: Mv8Test (9 tests, the two cycle shapes of 2026-12-15 with invented numbers).

### Diagnostic export keeps a whole day of log (MV7)
- The diagnostic backup now holds the last 10000 log lines instead of 3000 (setting export_log_lines unchanged, only its default). 3000 lines covered only about 9 hours of a driving day.

## 0.1.0-beta34 (vs 0.1.0-beta33) (branch st1-u7, dev builds 0.1.0-beta33-devN)

### The status is told when you touch the marker, with a warning badge for problems (ST1)
- **No more status line on the map.** The sentence about this phone ("Here, still since 14:10 (checked 14:25, GPS).") appears only in the popup of the marker you touch; the same for a group member's marker, from the status they share.
- **A small amber badge with "!" on the marker** when something needs attention: no network, no GPS, uploads failing, location off, permission missing, recording off, battery saver, or a late status. Nothing is drawn when all is well. TalkBack reads the sentence from the map itself ("Map. Warning: ...").
- **"Here" or "Probably here".** While the phone checks in on time: "Here, still since 14:10 (checked 14:25, GPS)." When the announced next check is late: "Probably here, still since 14:10; last check 14:25." The position source (GPS, network, fused) is shown; older phones simply leave it out.
- **The "Someone is watching" chip stays on the map**: being watched is never hidden behind a touch.
- Contract: new optional field `lastFixSrc` in the status, new sentence rows in docs/STATUS-REPORT.md.

### My icon: choose your look, shared with the group (U7-2 to U7-5)
- **Settings > My icon** shows the eight looks as drawn on the map (name, silhouette and colour); the current one is marked with a word, the ones already used in your group are greyed with a note. The choice is stored on the phone and applies at once to your marker and the lists; in solo mode too.
- **The group sees it.** The chosen look travels as a small optional property of your position (`hopmap_style`, with `hopmap_joined`); old apps ignore it and keep their automatic look. If two people choose the same look, the member who joined first keeps it; the other keeps the choice on their own phone but everyone, including that phone, draws them with the first free look. Documented in docs/STATUS-REPORT.md section 10.

## 0.1.0-beta33 (vs 0.1.0-beta32) (branch mv-fixes, dev builds 0.1.0-beta32-devN)

### Vehicle detection catches bikes and trains sooner (MV1)
- **One credible reading is enough to ask again.** A single GPS reading of a vehicle speed (accurate to 15 m, 4 m/s or more, or 2.5 m/s or more with almost no steps) now makes the phone take ONE extra fix 12 seconds later; if it agrees, the state becomes "vehicle" at once instead of waiting for the next cycle (about 5 minutes later). Estimated cost: about 5 seconds of GPS per such event (a few per ride), nothing while still or walking.
- **Bikes at 2.5 m/s.** With few steps (under 0.3 per second) two good readings of 2.5 m/s or more count as a bike; with steps or without a step count the threshold stays 4 m/s. Walking speeds (the highest seen in the owner's data is 1.4 m/s) never qualify.
- **A coarse GPS fix can prove a ride.** A fix up to 100 m accuracy counts as vehicle evidence when its speed is 4 m/s or more AND the distance from the previous fix is at least 5 times the sum of the two accuracies and agrees with that speed (a train with 90 m accuracy at 38 m/s).
- **No more teleports at train speed.** A GPS fix accurate to 30 m or better may imply up to 100 m/s before it is rejected (it was 40 m/s); other fixes keep 40 m/s.
- **The continuous GPS stays open at a station.** After a speed above 10 m/s it is not closed during the next 5 minutes of standing still.
- All of it is in Advanced settings (Reset restores the defaults); the evidence is written in the movement log line.

### The state follows the end of a ride sooner (MV2)
- **A speedless fix no longer resets the downgrade timer.** After a ride the phone often gets a fused fix without speed between good GPS fixes. That used to keep "vehicle" for the whole 15 minute hold AND restart the 5 minute downgrade clock each time (rides were labelled vehicle up to 18 minutes after they ended). Now such a fix is "no information": it neither counts nor resets a pending downgrade.
- **The newest continuous GPS speed is preferred** over the cycle's own fused fix when it has no speed.
- **Two good slow readings shorten the delay.** Two good GPS readings under 0.5 m/s in a row shorten the downgrade from 5 minutes to 2 minutes (Advanced settings, Reset restores them). A red light of 2 minutes or more can now end the vehicle state; the next fast reading brings it back through the quick check of MV1.

### Parking is found after a wait, a late timer or a missed walk (MV3)
- **A late timer no longer cancels a parking.** A recording gap labelled "timer late", "service overdue" or "alarm late" between the end of the drive and the walk is ignored by the parking rule when the points around it are at most 10 minutes apart; and a cycle that ran late is no longer flagged at all when the fixes stored in between (the continuous GPS of a ride) are less than 2 minutes apart. Real holes (location off, phone restarted, no fix) still prevent a parking.
- **Waiting in the car is allowed.** When the walk starts within 150 m of where the car stopped, it may follow by up to an hour (before: 10 minutes).
- **A long still stop is a parking too.** A "stopped" state lasting 3 minutes after the car came to rest records the parking without waiting for a walk.
- **The detection is retried.** It runs at the first ACCEPTED walking point (not on whatever fix the state change happened on), or after the 3 minute stop, and a few times at most.
- **Replay of the owner's beta export (counts only):** 0 parking records before, 2 for the two rides of 14 December (rest points 08:31 and 18:48) now.

### "No GPS signal" instead of a wrong guess (MV4)
- When the cycles run but only coarse or network positions arrive (3 in a row, setting), the phone no longer falls back on the accelerometer and says "walking": the movement is "unknown", the status says "No GPS signal since HH:MM", and the cycles slow down to one every 3 minutes (less GPS searching during a hole: about half the attempts). The first good fix afterwards carries the reason "there was no GPS signal" in the Days and trace views.

### A log that explains the day (MV6)
- The hourly counters line and the export now show the phone's battery level and whether it is plugged in. The export has the upload status and a list of the outcome of every recording cycle of the day (time, provider, accuracy class, verdict, state; no coordinates) that outlasts the text log. A GPS wait that ends without a GPS fix logs how many satellites were used and seen. The alarm scheduling lines (785 of the last 3000 log lines) are shown once per 5 minutes with a count, so the log covers a full day. Two new Advanced settings: ring size and log throttle.

### The upload "412 storm" is gone (MV5)
- After a network loss the queued positions are sent as ONE history file (up to the batch cap) instead of one file per point, and the phone remembers the next free file name of the minute instead of trying -0, -1, -2 ... again for every file. In the owner's log 251 of 424 requests in one day were refused names (235 of them in 6 minutes); 20 queued points now cost 1 to 3 requests. The hourly counters line shows hist_batches and hist_names_taken.

## 0.1.0-beta32 (vs 0.1.0-beta31) (vs 0.1.0-beta31; dev build 0.1.0-beta31-dev8)

### Owner decisions of 2026-12-13 (OD-1, OD-2, OD-3; dev build 0.1.0-beta31-dev8)
- **Check every 5 minutes while still (OD-1).** The default of "Stopped: shared position update" is now a fixed 5 minutes (new choice "5 min (fixed)", last in the list; it was 15-30 min), and the Advanced setting "Status renewal while still" defaults to 5 minutes (it was 30). The phone wakes about four times more often while still, a few small network calls each time (an estimate; the owner's day-long measurement gives the real cost). Nothing was stored for an install that never touched these settings, so it moves to 5 minutes by itself; a value you chose yourself is kept (the old 15-30 min and 30 min stay selectable). "Reset advanced settings" restores 5 minutes.
- **The battery level never reaches a group (OD-2).** The status that travels in a group's position file never carries a battery level or charging state, whatever the setting. The switch is now named "Share the battery level with my own desktop viewer only" (default off, as before): only your own paired desktop viewer can receive it, in its "battery low (about N %)" message. A viewer or phone that receives a battery field from an old phone in a group ignores it.
- **No "Not recorded" rows in Days (OD-3).** The day timeline no longer draws a row for a silent period; it shows what was recorded. The reason of a silence is still in the trace view, in the find-a-moment answer and in the status sentence, and the gap flags stay in the stored data (no contract change).

### Two screens: Map and Journal (U1; dev build 0.1.0-beta31-dev5)
- A bottom bar with two entries, Map and Journal. The Journal has three big cards, Trace, Days and Stats, each with one live line (for example "Today: 3.2 km, 4,210 steps"). Days and Stats left the 3-dot menu and the My trace button left the map: the Trace card opens the map with your trace. Back goes Journal, then Map.

### A calendar in Days (U2; dev build 0.1.0-beta31-dev6)
- Days opens on a month calendar (the list is one tap away: List / Calendar). One dot per activity family and per day, always in the same place of the cell (walk, run, bike on the top row; car, public transport, other below), the colour of the activity, the size by the time spent (under 15 min, up to 1 h, up to 3 h, over 3 h). A day with a ring only was recorded without a trip; a day with nothing was not recorded. Tap a day for its card, tap again to open it. A legend sits under the calendar. TalkBack reads each day, for example "Yesterday, 12 December: Walk 1 h 14".

### Steps: clearer permission text and a discreet count on the map (U4; dev build 0.1.0-beta31-dev7)
- The text shown before Android asks for "Physical activity" now says what it is for (the step count only), where it stays (on your phone) and that it leaves the phone only inside the day summaries, if you switch those on, never to a third party. The help tour, About, the README and the architecture notes say the same.
- A small muted chip on the map shows today's steps (tap = open today). It needs the permission and at least one step, never shows 0, and can be switched off in Settings ("Show today's steps on the map"). The step counter is listened to only while the map is on screen.
### The recording notification only shows up when you switch recording on (N1)
- Android requires a notification while recording runs, so it cannot be removed, but it was posted again at every restart of the recording service. Now there are two notification channels: "Recording (started by you)", used only when you switch recording on, and "Recording (restarted automatically)", used for every other start (system restart, map reopened, boot): lowest importance, no sound, no pop-up, no status-bar icon. The log says why each start happened and why the previous process ended; the hourly line counts starts by cause (`service_starts=user:1,system_restart:2`). Unit-tested rule; checked with `adb dumpsys notification` (see checklist).

### Trips merged after a correction (D6-5)
- When you correct a trip so that it has the same activity as its neighbours (walk, drive, walk; the drive corrected to "Walk"), the three become ONE walk trip: one row in the day, one in the statistics, one GPX track, one "Go back this way" path. Nothing recorded is changed: "Use the app's guess" splits them again. Not merged: a stay or a flagged gap between them, or a change of day. The trip card says how many were merged; the activity you pick applies to all of them. Contract: docs/DAYS.md section 12 item 32 (optional `parts`, the viewer shows what it receives and never merges). Checked by unit tests only (TripMergeTest, 11 tests); not yet seen on the phone.

### Find a moment in My trace (U8; dev build 0.1.0-beta31-dev3)
- In "My trace" a clock button next to the time line opens the standard date picker, then the standard time picker. Only the days of the period shown can be picked, and a time outside that period is refused with a plain message. The map then centres on the closest recorded point and opens its popup, with how far it is from the time you asked ("The closest point is 12 min before what you asked") and what you were doing. If the moment falls in a silence the two points around it are shown with their times and the reason when known ("Nothing was recorded between 14:02 and 16:40"); inside a still period the line says the phone stayed there, so nothing is missing. The search is a binary search (instant on 30 days). Only the filtered trace is searched. Date and time pickers come from the Material library the app already uses. Checked by unit tests and partly seen on the dev phone.

### Today's day has no "Not recorded" rows
- Owner request: the timeline of today no longer lists "Not recorded" rows (the day is still being recorded); the other days keep them with their reasons.

### Waiting indicators (D9; dev build 0.1.0-beta31-dev2)
- A task that lasts longer than 0.4 seconds now says what it is doing: a small box with a spinner and one plain line ("Preparing the export...", "Deleting your trace...", "Preparing the GPX file...", "Loading your trace...", "Pairing with the desktop viewer...", "Unpairing the desktop viewer..."), gone when the task ends; a failure gives one plain line ("That did not work: ..."). The sign-in page shows "Loading the sign-in page..." while it loads. Faster tasks show nothing. The 0.4 s is an Advanced setting (with Reset). The work is off the main thread. The list of every task looked at, with the timings already recorded (trace opening 1.8 s cold, Days first build 2.9 s once), is in WORKPLAN.md D9-1. Done from the code, not measured or seen on a phone.

### One colour per activity (U3)
- The same activity has the same colour everywhere: a small dot before the activity name in the day rows, on the trip card and in the activity list, and the colour of the bar in Stats. Six colour families chosen to be told apart by people with colour-blindness (walk, run, bike, car, public transport, other); train, bus and tram share one colour and keep their own names. The text label is always there, so colour is never the only clue. The table of colours is in docs/DAYS.md (section 12 item 33) for the viewer. Checked by unit tests (contrast of at least 3 to 1 on the app's real light and dark backgrounds, and a colour-vision-deficiency simulation); not yet seen on the phone.

## 0.1.0-beta31 (vs 0.1.0-beta30)

### My own marker in solo mode (U7-1; dev build 0.1.0-beta30-dev12, branch b1-b2-fixes)
- Without a group, your own phone is always the green frog, even when you tested groups before (it used to take the first free animal of a list that kept leftovers of old groups). Leaving or deleting a group now also removes that group's animal table.

### Battery: motion triggers, connection errors, fix wait, old switch (B3; dev build 0.1.0-beta30-dev11, branch b1-b2-fixes)
- The "significant motion" sensor could fire about 100 times an hour and each firing pulled a recording cycle forward. Now only one firing per 3 minutes (Settings, Advanced) may do that; the others are counted, and one that came during the wait is delivered when it ends, so a real start of movement still gets its cycle.
- After a real connection error the app waits 1, 2, 5, then 15 minutes (Advanced) before the next upload slot, instead of trying every slot: no request, no radio. It ends at the first answer from a server or when Android reports a network again.
- A lone coarse fix no longer keeps the GPS on until the 15 s timeout: the wait ends after the maximum wait (default 5 s) counted from the start when the best fix is coarser than the maximum accuracy.
- Phones that had "fixed upload" switched OFF are moved once to the paced schedule on update (it is logged; the switch is still in Settings).
- The hourly counters line now also shows motion triggers and suppressed ones, coarse-fix cycles with the GPS seconds they cost, skipped slots and failed requests.
### Movement: no false vehicle, no false parking (B2; dev build 0.1.0-beta30-dev10, branch b1-b2-fixes)
- A vehicle speed now counts only from a GPS fix accurate to 30 m, and only when a second reading follows within 3 minutes (or the speed between good fixes agrees). One coarse fused or network reading (the cause of the false 30-minute car rides on the dev phone) no longer starts a ride or the 15-minute hold.
- Walking speed between good fixes for 2 minutes ends the vehicle hold at once. Default vehicle speed is 4 m/s (was 3). All of this is in Settings, Advanced (with Reset).
- The movement-change log line and the movement_state event now say why (speeds, accuracy, provider, hold age; no coordinates).
- Parking needs a real drive: the median speed while moving must be at least 10 km/h (setting). Correcting a trip to walk, run or bike removes the parking made from it.
- The diagnostic export has a days block (dates, trips, guessed and corrected mode, distances, durations; no coordinates).
### A damaged history file no longer blocks uploads (B1; dev build 0.1.0-beta30-dev9, branch b1-b2-fixes)
Found in the beta phone's export: the server copy of the day history file was cut at exactly 98,304 bytes, every upload slot failed on it, the log said "network still unavailable?", the status said "no network" for hours, the queue grew to 300+ points, and each slot downloaded the 98 KB file three times (about 12 MB per hour).
- **Fixes.** A parse error of a server file is its own failure class (`remote_corrupt`), read once and not retried; only real connection errors mean "no network", and any answer of the server (even an error status or a 304) ends the "no network" state. A damaged day file (unreadable twice with the same size, the cut-off start of one of ours) is MOVED aside to `hist/<day>.corrupt-<time>.bin` (nothing deleted), and the day is rebuilt from the phone's own trace; a file that does not look like ours (an error page) is never touched. After repeated failures the history waits 5, 10, 20, then 60 minutes (setting, back to 5 after a success); the current position, the viewer copy and the purge do not wait for the history file; the position queue is capped (setting, default 2000, the oldest thinned with a log line, the local trace keeps everything). The log lines now say the failure class and the size of the day file.
- **Improvements.** The small-files layout 2 (create-only batch files, no download, no rewrite of a growing file) is now the default for new installs, and an existing install is moved to it once on update (the Advanced setting can still select layout 1). After the move the legacy day files of today and yesterday are checked once (one listing, a download only if one exists). New status reason `upload_failing` ("Uploads have been failing since 12:26: a history file on the server is damaged; the phone is repairing it" / "...the server refused them"), distinct from `no_network`; it is recomputed after every slot.
- **Owner workaround before this build (B1-7).** In the Murena Files web page delete or rename `HopMap/solo/<id>/hist/<today>.bin`; the next slot then writes the queued positions. Not needed with this build.
### Fixes after the first look at the screens (dev build 0.1.0-beta30-dev8, branch p1-fixes)

Fixes
- **Days list showed only two old days.** Cause: a phone that sits still indoors gets the same network position again and again, and the position filter (F2, "stale repeat") rightly keeps those out of the filtered trace, so after the last accepted point there was no point at all for days and the Days were built from nothing. The phone now also reads the raw fixes that were rejected as "same place again while stopped" and uses them to extend the stay (they are never drawn, exported or uploaded). A day inside a stay shows "Place 1 00:00 - 15:15" and "no trip". Seen on the dev phone: Today, Yesterday and the days back to Dec 7 are listed.
- **"next check in about 0 min"** is now "next check any moment" (and "next position any moment" while moving).
- **Tiny values read naturally:** "about 2 m", "under 1 min"; "at least" only appears before a real figure over a real gap. Movement of a few metres is no longer a trip, and a day with only noise says "no trip". The statistics skip such noise trips (also in days stored before).

Improvements
- **The map's parking button is an icon only** (a parking sign "P", content description "Parking"). The card says "Parked at HH:MM - N m from you" with "Open in another app" and "Forget"; the arrow screen now says "Walk back to the parking".

New features
- **Optional upload of day summaries to the desktop viewer (off by default).** Settings: "Send day summaries to the desktop viewer" (durations, distances, speeds, steps, activity; no positions; recording period only) and, separately, "Send the parking position to the desktop viewer" (a real position, stronger wording). Sealed like the desktop copy, at most one write per 60 minutes (Advanced setting), only when a day changed. Switching a switch off, "Forget", "Delete all my trace" and unpair remove the files from the server (best effort, retried at the next upload). Counted in the usage statistics as `days` and `parking`. Not tried against the real server: the switches are off on the dev phone.

Tests
- New JVM tests: `DaysUploadTest` (16: layout, sealing round trip, off, removed when turned off, only when changed, rate limit, no coordinates, parking), `StillDaysTest` (5), `DayTextTest` (5), one more in `DaysTest` and `StatusReportTest`.

### The way back: arrow screen, GPX and hand-off (D8; dev build 0.1.0-beta30-dev4, branch d8-return)

New features
- **Arrow screen (D8-1).** Trip card: "Go back this way". Car card: "Walk back to the car" (it follows the reversed walk since you left the car; when the parking was marked by hand or no walk was recorded it points straight at the car). One big arrow turning with the compass, the distance to the next point, the distance left, a line "You are N m away from the path" when you leave the path, and the path on a plain map below. If the phone has no compass the GPS direction is used while you move, otherwise it asks you to walk a few steps. The next point counts as reached within 15 m, never less than the accuracy of the fix.
- **Light simplification (D8-2).** The reversed line is simplified by 5 m only (the shape stays), for the arrow screen and the GPX.
- **GPX of the way back (D8-3).** Menu "Share the way back (GPX)": the reversed line, split at gaps, named "Back to ...", through the share sheet.
- **Open in another navigation app (D8-4).** Menu entry, only when you ask: first the plain warning "This app will compute its own route over roads and may not follow your steps", then a geo: link (default) or a web directions link with at most 9 waypoints, in the Android chooser. No Google library or API in HopMap. The coordinates go only to the app you choose.

Improvements
- Costs: the screen stays on, the fix lease (one position every 5 s) and the compass run only while the screen is open and in front; they stop when the screen turns off or you leave it. No new permission, nothing recorded by this screen, the same F2 acceptance rule judges every position.
- Six new Advanced settings "Way back: ..." (also reset by "Reset advanced settings").

Tests
- 10 new JVM tests in `ReturnPathTest`: reversal order, next-point advance with accuracy and lookahead, distance left, off-path distance, bearing maths, simplification keeps the corner and the end points, geo: encoding, waypoint cap and spacing, GPX validity (reversed order, gap segments, no time, escaped name).
- Not seen on the dev phone: it was locked (isKeyguardShowing=true), so the arrow screen and the earlier D3 to D7 screens were not looked at; manual tests are in the owner checklist.

### Activity guess, correction and Stats (D6, D7; dev build 0.1.0-beta30-dev3, branch d6-d7)

New features
- **Activity guess (D6-1).** Each trip is now guessed as walk, run, bike or vehicle (a train, bus, tram or car stay "vehicle" until you say which), from its typical and fast speed, the movement states, and, only if the phone gives steps, the step rate. It works without steps (permission not granted): speed alone says walk, fast pace, bike or vehicle, and says so with a low confidence when it cannot tell a jog from a slow bike. Steps only add evidence: steps at a foot pace mean walk or run, no steps at a bike pace mean bike. A trip with a gap or a few seconds of movement gets a lower confidence. Every threshold is an Advanced setting ("Activity guess: ...") and the existing "Reset advanced settings" resets them. Days built before this update are re-guessed once, from what is stored (no trace read; time and distance unchanged); changing a threshold re-guesses the days at the next opening of Days or Stats.
- **One-tap correction (D6-2).** Tap the activity label of a trip (on the trip card, where it is underlined, or in the day timeline) and choose Walk, Run, Bike, Car, Train, Bus, Tram, Other vehicle or Other ("Use the app's guess" takes it back). The card and the rows then say "Car" instead of "Vehicle?". The choice counts in every statistic and in the GPX track name; the original guess stays stored. It is kept when today or yesterday is rebuilt (matched by the trip's start time, else by the largest overlap), and a finished day is never rebuilt.
- **Stats screen (D7).** Menu "Stats": Week, Month or All (the whole recording period), under it "Last 12 days" with the real number of days. One row per activity with time and distance and a thin bar for its share; tap a row for trips, mean speed while moving, typical, fast (95th percentile) and slow (5th percentile) speed. A "Steps" row (daily mean and best day) only if a day has steps. Days with a gap make the totals "at least" and are counted; the number of guessed trips is shown. Never the single maximum speed. Read-only, computed on the phone from the day summaries (histograms merged bin by bin, exact to 1 km/h), nothing sent. Fast and slow percentiles are Advanced settings.

Improvements
- A walk followed by a drive is no longer "fast": the interval that ends on the first point of the next mode counts as time and distance but not as a speed sample.
- Contract notes for the viewer: `docs/DAYS.md` section 12 items 17 to 21 (guess, new optional trip fields `step_rate`, `vehicle_share`, phone-only `guess_fp`, correction rules, stats rules).

Tests
- 19 new JVM tests: `ActivityGuessTest` (11: walk 1.4 m/s with and without steps, jog, bike 5 m/s without steps, a car with a traffic jam, a train with a GPS gap, slow bike versus fast walk, settings change the guess, re-guess of stored trips, correction survives rebuilds and moves the totals, correction follows a moved or split trip) and `StatsTest` (8: merged percentiles over a synthetic month against the exact percentile of the raw samples, tolerance 1.0 km/h; slow never 0 and no maximum field; week/month/all labels; corrections in the totals; "at least"; steps mean and best; empty). Whole suite passes.
- Replay on the owner's export, locally, counts only (no coordinates left the machine): 2,708 filtered points, 3 days, 13 trips, no gaps and no step values in that export (it predates the permission). Guessed: 9 vehicle, 3 walk, 1 bike, 0 run; all 13 with confidence 0.7 or more (the export has no gaps and no very short trips). Compared with the old two-class label, 2 trips whose stored state said "walking" were fast enough to be called vehicle. How many of these 13 the owner would correct is unknown until the owner looks (checklist act1).
- Not seen on the dev phone: it was locked (the Days, activity picker and Stats screens were not looked at).

### Steps permission and "Where is my car" (D2-3, D5; dev build 0.1.0-beta30-dev2, branch d5-parking)

Fixes
- **Steps now have a chance to work (D2-3).** Checked on the dev phone: the app never declared the Android permission "Physical activity" (ACTIVITY_RECOGNITION), and since Android 10 the step counter delivers nothing without it (the system log said so). So steps per day, and the step hint of the movement state, had never worked. The permission is now declared, and asked only when you tap the "Count your steps?" line at the top of the Days screen or the Steps row of Settings, after a plain explanation (what it is used for: only the number of steps per day, kept encrypted on the phone, deleted with your trace, nothing sent, no Google service). Never asked at first launch; the Days line goes away for good after your first answer; the Settings row always asks again (or opens the system page if Android no longer shows its dialog). If you say no, everything else works and steps are simply not shown. Without the permission the app does not read the counter at all.
- "Reset advanced settings" now also resets the Days settings (they were missing from the list).

New features
- **Car button (D5).** When a drive ends and you start walking (within 10 minutes of the car coming to rest), the phone keeps where the car stopped (a good fix only, no extra GPS, no notification). A "Car" button appears on the map only when a parking is known: tap it to centre the map on the car and read "Parked at 08:42 - 350 m from you", with "Open in another app" (a geo: link to the app you choose) and "Forget". A long press on the map offers "Mark parking here?" for the cases the detection misses. A stop in traffic, a drive followed by a gap (train underground, phone off), a very short drive and a position without a good fix give no record. One record kept (setting); stored encrypted in the phone, deleted with the trace retention and by "Delete all my trace" (the confirmation says so). Nothing is uploaded: the optional upload to the viewer copy is not built. The detection thresholds are Advanced settings.
### Days, trips, stays, steps and GPX (Priority 1: D1, D2, D3, D4; dev build 0.1.0-beta30-dev1, branch d1-days)

New features
- **Days screen (D3).** Menu "Days": one card per day that has data, newest first ("Today", "Yesterday", "Mon 9 Dec"), one detail line ("12.3 km - 2 h 10 in transit", "at least" when the day has a recording gap) and the steps when the phone has them. Tap a day: the timeline of stays ("Place 1  22:10 - 07:40") and trips ("Vehicle?  25 min - 18 km"), flagged gaps in a muted row with the reason in plain words. Previous / next day by buttons or swipe. Tap a stay or a gap: the map opens on that part of the trace only (Back returns to the day; the live-position button leaves that view). Tap a trip: a card with the times, the numbers and two actions, "Show on map" and "Export GPX" (tap the numbers for typical, fast and slow speed; never a maximum). Long press a stay to name the place ("Home"); the name stays on the phone. "Change activity" and "Go back this way" are not shown (D6, D8). Computed on the phone from the filtered trace, no network, no new permission.
- **Stays and trips (D1-1).** The filtered trace is cut into stays and trips with the stored movement states: a stop shorter than 5 minutes between two moves is a pause inside the trip, a move under 100 m is noise, a lasting change between walking and vehicle starts a new trip, and every flagged gap (F5 reason, or any silence over 3 hours) is listed inside the stay or trip that spans it. Two stays on either side of a gap far apart are joined by a gap-only trip shown as "Not recorded". No distance is ever counted across a gap. The activity is "walk" or "vehicle" for now ("Vehicle?" with a question mark: guessed), D6 will refine it. All thresholds are Advanced settings with these defaults.
- **Day summaries (D1-2, D1-3).** New encrypted table `days` (data key of F4, database version 3, migration keeps all data) with the summary of each day (totals, per activity seconds, metres, speed histogram, stays, trips; NO coordinates) and a place table (index, centroid, optional name). Today and yesterday are rebuilt when the Days screen opens, older days are final. Retention: the purge that deletes the trace of a day deletes its summary in the same transaction (a shorter retention setting is applied when the Days screen opens). "Delete all my trace" now also deletes the summaries, steps, place names and exported GPX files; the confirmation dialog and the done message say so (the sign-out dialog too).
- **Steps per day (D2).** Every read of the hardware step counter now also adds the difference to the day total; after a reboot the counter value itself is added and becomes the new baseline (never negative, never counted twice); a read across midnight is split by time. Nothing is shown when no total exists (never "0 steps"). Note: Android only delivers the step counter to an app that holds the activity-recognition permission, which the app does not declare and this batch does not add; on a phone where the counter does not report, days simply show no steps.
- **GPX export (D4).** A trip, or a whole day (menu of the day screen), as GPX 1.1 through the system share sheet: one track per trip named "Vehicle 2026-12-11 08:42", one segment per continuous part (a gap starts a new segment, points are never joined across it), UTC times, altitude only when the point has one, coordinates rounded to 6 decimals, filtered trace only. The code also exports any time range (no screen for it yet). The temporary file lives in the app cache and is deleted by the next export and by "Delete all my trace".

Improvements
- The trace screen accepts a time range (from the Days screens) and then reads only that part of the store.
- Debug builds: bench command `daysrefresh` times the cold build of 30 synthetic days in the separate synthetic store.

Tests
- 24 new JVM tests (`DaysTest` 21, `GpxTest` 3; the whole suite of 243 passes): home, commute by vehicle, walk and back; red light vs real stop; GPS drift is noise; overnight stay and midnight carry-over; a day with two points; gap between places, gap inside a stay, gap inside a trip, silence without reason; walk/vehicle/walk; places reuse; mode_user survives a rebuild; summaries hold no coordinates and no maximum speed; daylight-saving day; JSON round trip and unknown version; step counter normal, first read, reboot, midnight, no sensor; GPX validity (parsed as XML), segments split at gaps, time order, altitude, escaping; histogram percentiles; parser on compact and indented JSON.

Measured on the dev phone (synthetic store, 30 days, 24,180 filtered points, never the real store): cold build of all 30 days 2.9 s once (about 0.95 s reading and decrypting the rows); reading the stored summaries a screen needs 44 ms; the rebuild of today and yesterday that happens at each opening 0.3 s. So the Days list is on screen well under 1 s; the very first opening after the update pays the 2.9 s once, in the background, with the list filling when done.

### Planning

- **Days, trips, stays, parking and statistics: contract and UX spec (Priority 1, D0-1, D0-2, D3-1).** `docs/DAYS.md` is the shared contract with the viewer: day summary, trip, stay and parking records, the statistics rules (percentiles merged from 1 km/h histograms, tolerance 1 km/h, mean speed while moving, never a maximum, "at least" for days with gaps), GPX rules, retention (summaries are purged with the trace of their day, nothing outlives the recording period), privacy (no coordinates in summaries) and the optional sealed upload file `days/<yyyy-mm>.sealed` (off by default, owner decision q7). `docs/DAYS-UX.md` sketches the Days, day timeline, trip card, Stats and arrow screens; wording is a proposal for the owner. No code yet.

## 0.1.0-beta30 (vs 0.1.0-beta29)

### F10 (branch f5-f6-f10): "probably here, still since ..."

- **The phone announces why it is quiet (F10-1, F10-2).** Contract in `docs/STATUS-REPORT.md`. A small status (movement state, still since, last fix time and accuracy, the declared quiet period `declaredMs` and the latest time news is expected `nextNewsBy`, mode normal/watched/night, a reason code, optional battery) is sealed like the other data: solo `status.sealed` for the paired desktop viewer, group the optional property `hopmap_status` inside the position payload. It is written only when it changed, when the promise runs out (a still phone: one tiny write every 30 minutes, setting), or with a watch answer; no pairing and no group means nothing is written. Reason codes: `still`, `night_quiet`, `location_off`, `no_network`, `battery_saver`, `permission_missing`, `recording_disabled`, `last_gasp`, `none`.
- **Last gasp (F10-3).** While recording, the service listens for low battery, battery OK, shutdown and the location switch, and writes a status at once. Verified on the dev phone with the real broadcasts (`dumpsys battery`); the status itself is written only for a paired viewer or a group, so the dev phone logged the broadcast only. Offline: after a failed upload for lack of network the status says `no_network` since the first failure and a normal status follows on reconnect.
- **Sentences (F10-4), wording is a PROPOSAL (owner decision q3 pending).** On the map screen: "Probably here, still since 02:10; next check in about 15 min", "Moving; next position in about 20 s", the reasons ("Location is switched off on this phone since ...") and, while watched, "Someone is watching: updating every 20 s until 14:35". The same rules are written for the viewer in the contract (announced, overdue, reported problem are three different cases; an overdue phone is never shown as a position).
- **Privacy (F10-5):** the battery level is shared only with the new switch (default off), phone-wide; the status carries no coordinates except the single fix of a watch answer. Section 9 of the contract says what a reader learns.
- **Tests (F10-6, `StatusReportTest`, 11):** next-news arithmetic, JSON round trip and padding, reason priority, a still phone writes once then stays quiet until the promise runs out, and synthetic histories: still overnight (as declared), tunnel (overdue while moving), location switched off (reported problem), battery death (last gasp stays), old phone without status (falls back to last seen).
### F6 (branch f5-f6-f10): watch request on Murena only

- **Ask a phone for fast updates, with no new server and no push (F6-1 to F6-5).** Contract in `docs/WATCH-REQUEST.md`. The paired desktop viewer (solo) or a group member writes a tiny sealed file with a lease (10 minutes by default): solo `HopMap/solo/<deviceId>/watch.req` (HKDF-SHA256 + AES-256-GCM keyed by the viewer passphrase, bound to the device folder, no slow key derivation), group `watch/<memberId>.bin` (an MLS message; the MLS sender must be the member the file is named after). The phone looks at it once per upload slot with a conditional request (If-None-Match: 304 without a body, 404 when nothing; a group costs one listing), then, while a lease is active, takes a fresh fix every 20 seconds, uses the exact alarm, and answers each fix at once (solo: `status.sealed` with the fix inside; group: the position file), until the lease ends. First answer: next slot (about 5 minutes), not instant.
- **Rules (all settings, Advanced):** lease at most 10 minutes, at most 30 minutes watched per hour, a request from more than 5 minutes in the future is refused, an expired or replayed request (its `issuedAt` not newer than the last accepted) is ignored and cannot extend a lease, an unknown version or kind is ignored; switch "Accept watch requests" (default on) refuses them and the answer says so; a deleted request file ends the lease; renewal check every 60 seconds while watched.
- **Unit tests (16, `WatchRequestTest`):** seal round trip and bindings, RFC 5869 HKDF vector, expiry, future, replay, renewal, hour budget, refusal, unknown version, one small request when there is no request, 304 without a body, deleted file, wrong key or wrong device or expired file, a real two-member MLS group (grant, no re-download when the ETag is unchanged, forged file name refused, no `watch/` folder costs one listing).
- **Not tested on a device:** the dev phone is not paired with a desktop app and still has the old per-cycle upload switch stored OFF, so no upload slot runs there; the request path was exercised only against the in-memory WebDAV. A real request needs the desktop viewer (V-F7) or a second account for the group case.
- **Group requester on the phone:** `GroupSync.requestWatch` writes the member's request (renewed about every 4 minutes by the caller); wiring into the map screen is in the F10 commit.
- **Cleanup:** unpair and "delete all my trace" delete `watch.req` and `status.sealed`.
### F5 (branch f5-f6-f10): long gaps while stopped

- **Why 440 minutes passed overnight (F5-1), from the owner's export, analysed locally, counts and times only.** The raw trace shows real GPS cycles at 22:30, 03:03 and 05:49 (UTC, Dec 9 to 10): 273 and 166 minutes apart while the stopped setting was 15 to 30 minutes. The filtered trace shows 440 minutes (22:30 to 05:49) because the 03:03 fix was a "replaced" fix (same place: the stored point only receives `replaced_timestamp`), so there was a cycle in the middle that the trace did not show. The event log of that night is lost (the exported events start on Dec 10 17:45; the log was one 199 KB line, F1). The code has no deliberate long sleep: the loop only waits 15 to 30 minutes. What it waits with is a coroutine timeout on the UPTIME clock, which stops while the CPU is in deep sleep, and the sync alarm (wall clock, wakes the phone) deliberately did nothing while the foreground service was running ("cycle left to it"). So the most likely cause is deep sleep stretching the service's wait to hours while the alarm that should have forced the cycle was ignored. Process death for part of the night cannot be excluded and cannot be proven or disproven without the log: this is the mechanism the code allows and the numbers fit, not a proof.
- **A bug found on the way (paced upload mode, introduced with F9):** the alarm receiver first re-armed the schedule, which pushed the "next fix due" time forward, and then compared "now" with the pushed time, so a sync alarm NEVER took a fix in the paced mode (default since F9): with the app closed, nothing would have been recorded by the daemon. The receiver now reads the due time before touching it (tested, `CycleDecisionTest`).
- **The alarm takes over an overdue service (F5-3).** When the foreground service is more than 2 minutes late (setting `service_overdue_grace_ms`), the alarm runs the cycle itself. The service re-reads the stored due time after each wait and waits for the rest, so a cycle run by the alarm is not repeated. An overdue fix re-arms the alarm after 60 seconds (setting `overdue_retry_ms`) instead of every second.
- **A visible reason for each gap (F5-2).** The cycle after a gap now writes `recording_gap` with a reason code and the system sleep state (`bucket` = app standby bucket, `batteryOpt`, `idle`, `saver`), and stamps the optional property `gap_reason` on the first point after the gap (filtered and raw). Codes: `process_restarted`, `alarm_late`, `service_overdue`, `timer_late`, `location_off`, `permission_missing`, `recording_off`, `no_fix`, `unknown`. A cycle that cannot run on purpose writes a `cycle_skipped` event (same reason again only after one hour). The gap is measured against the previous cycle, not against the last stored point (a still phone keeps its point).
- **The declared quiet period (F5-2).** When the phone enters "stopped" it writes the event `quiet_declared` ("stopped, check every 15-30 min, upload slot 5 min"), only when the declaration changes.
- **The trace screen says "Stayed here from 22:30 to 03:03" (F5-2)** for a point that was confirmed in place for 10 minutes or more (setting `trace_stay_min_ms`), and "Before this point: <reason>" for a point after a gap. The export keeps the points that carry a `gap_reason`.
- **Doze: what the delay can be (F5-4, F5-5).** Facts from the dev phone's `dumpsys alarm` (the same AOSP defaults as stock Android 12 and later): the app targets API 34, so `setAndAllowWhileIdle` is limited to 72 alarms per hour (about one per 50 seconds), no longer the old one per 9 minutes; the alarm is inexact and the system may delay it by up to its window (the stopped alarm showed a window of about 75 percent of the requested delay: 15 minutes asked, up to about 26 minutes); and the app standby bucket adds a separate quota that applies unless the app is exempted: active 720 per hour, working set 10 (one per 6 minutes), frequent 2 (one per 30 minutes), rare 1 and restricted 1 (one per hour). So the worst case in sleep mode is one wake-up per hour for an app in the rare or restricted bucket, about 30 minutes in the frequent bucket, and the setting "15 to 30 min when stopped" is a target, not a guarantee. The dev phone has HopMap exempted from battery optimisation (bucket "exempted"), so its numbers are the best case. If the owner's Fairphone delays the checks, the cheapest fix is the new Advanced switch "Wake exactly while stopped" (`stopped_alarm_clock`, default OFF, unchanged behaviour): it arms the exact alarm (alarm icon, exempt from the standby quotas) also while stopped. The other fix is the battery-optimisation exemption that onboarding already asks for.
- **New Advanced settings:** service overdue grace, alarm late threshold, overdue retry delay, stayed-here minimum, skip repeat interval (read from the store, defaults above), and the switch "Wake exactly while stopped".

### F4 (branch f11-f4): trace weight

- **"My trace" opens in seconds instead of minutes (F4-1).** Measured on the dev phone with 30 days of SYNTHETIC data (24,180 filtered points, in a separate benchmark store): reading the trace took 246 s (of which 237 s were decryption: every row used the Android Keystore, about 10 ms per row on this phone) plus 7.5 s of JSON parsing. Now: the rows are encrypted with a random data key that is kept wrapped by the same Keystore key (the confidentiality at rest is unchanged: the data key is only in memory while the app runs), the rows are read as text and only the position, accuracy and time are scanned (no full JSON parse), decrypted on several cores. Same 24,180 points: 1.06 s to read plus 0.70 s for the geometry on a cold start (0.78 + 0.36 s warm). The map drawing time is logged on each opening (`trace screen: ... map idle after N ms`). Existing rows are re-encrypted in the background, in small checked batches, the first time the new version runs (verified on the dev phone: 237 rows converted, same counts).
- **Also fixed on the way:** every recorded point did a full scan of the trace to remove a duplicate timestamp (the comparison hid the index); and the purge of the oldest day decrypted every row of that day at each append (about 9 s per point with the old encryption once the trace is 30 days long): it now runs at most every 6 hours per trace.
- **Simplified line when zoomed out (F4-2).** The trace screen draws a Douglas-Peucker line (tolerance 10 m, at most 4000 points; the tolerance grows to fit) and switches to the detail line (the newest 8000 points) from zoom 14; the heat segments are computed on the simplified points. 24,180 points give a line of 3280 points. Settings (Advanced): tolerance, point cap, detail zoom, detail cap.
- **Fewer points stored in a vehicle (F4-3).** In vehicle state a point is stored when the path turns by more than 20 degrees, after 25 m, or after 2 minutes; the newest point is held back until the next one decides (so the history, the stored trace and the upload queue only get final points, F9-5), and the current position is always the latest fix. Leaving the vehicle state releases the held-back point. The log counter line gets `vehicle_points_thinned`. The legacy unpaced upload path (setting off) still sends every point.
- **Raw trace kept 7 days, no coarse fixes (F4-4).** The raw trace is purged after 7 days (setting; 0 = like the trace retention) and measurements with an accuracy above 100 m (setting; 0 = store all) are counted (`raw_coarse_not_stored` in the hourly counters) instead of stored. On the owner export, 1008 of the 4764 raw rows (21 percent) were coarse.
- **Lighter diagnostic export (F4-5).** Filtered trace simplified by default (10 m; the points around a pause longer than 10 minutes, points with `gap_movement` and events are always kept), raw trace is a separate opt-in box, and both boxes show a size estimate. Coordinates are rounded to 6 decimals (0.1 m), accuracy to 0.1 m, no indentation inside the trace arrays (one compact feature per line). THE KEYS AND THE STRUCTURE ARE UNCHANGED (`traceFiltered` and `traceRaw` are arrays of GeoJSON features with the same properties), so the desktop viewer and the replay tests read the file as before; the new top-level block `traceFormat` says whether the filtered trace was simplified and whether raw is included. On the owner 3-day export (old file 3.83 MB): head with log 0.27 MB, plus simplified filtered trace (874 of 2708 points) 0.54 MB, plus raw 1.88 MB.
- **New Advanced settings (all with Reset):** vehicle trace thinning (distance, turn angle, shortest segment, longest hold), trace screen (tolerance, point cap, detail zoom, detail cap), raw retention days, raw accuracy limit, export tolerance and pause length.
- **Debug builds only:** a benchmark helper (`src/debug`, not in release builds) fills a separate synthetic store and can switch the trace screen to it.

### F11 (branch f11-f4)

- **Motion detection uses the speed between successive good fixes (F11-1, F11-2).** The phone keeps a short persisted window (6 by default) of the last good GPS fixes (real GPS, accuracy below 30 m, accepted by the F2 rule: a rejected or network fix never enters, so the filter and the movement state cannot feed each other). The speed implied between them (median of consecutive pairs, and the speed over the whole window) is upgrade evidence when the GPS gives no fresh speed (a network fix, a tunnel) and a cross-check when it does: a displacement that stays inside the accuracy circles is jitter and counts as zero, so a still phone with the accelerometer twitching no longer drifts to "walking", and a walking-speed reading that the fixes do not confirm is ignored. The hysteresis (fast up, slow down) and the 15-minute vehicle hold are unchanged.
- **A gap is classified from its average speed (F11-3).** After more than 2 minutes without a good fix, the average speed between the last good fix before and the first good fix after the gap decides: at vehicle level the state becomes vehicle immediately (no extra confirmation: the ride is already sustained), and the point after the gap carries an optional property `gap_movement` (`vehicle` or `walking`) in the filtered and the raw trace. The average is never used to lower a state. Gaps longer than 3 hours are not classified.
- **Settings (Advanced, all with Reset):** good-fix accuracy (30 m), window size (6, 0 = off), gap threshold (120 s), longest classified gap (180 min), pairs needed (3).
- **Replay on the owner export of Dec 9 to 11 (counts only):** 3806 raw points with a position; the Dec 10 train gap (filtered points 773 to 776, raw index 1380 to 1390) is a 15-minute gap at 17.8 m/s average: the state goes walking to vehicle at the first good fix after it (raw index 1387, filtered 775). A second vehicle-level gap of 4 minutes is found (11.9 m/s) and the state was already vehicle. State changes over the 3 days: 32 without the evidence, 33 with it (the replay proxies the accelerometer with the state recorded at the time, so it cannot show the still-phone benefit; that case is covered by the synthetic tests).

### F9 + F3 (branch f9-f3)

- **Uploads are separate from recording and run on a schedule (F9-1).** The phone records as before but contacts Murena once per slot (default 5 minutes, setting 1 to 30), and only when something is new (queued filtered points, a newer position, a desktop-copy step due); an unchanged position is no longer re-uploaded. The slot also carries a no-op hook for the future watch-request check (F6). A group in vehicle state uses a shorter slot (default 60 s, setting). The retention purge runs every 6 hours instead of at every upload. Night mode (after 60 minutes still, slots of 15 minutes) exists as a setting, OFF by default, pending the owner decision. Turning the schedule off restores the old per-recording upload.
- **Only the filtered trace leaves the phone (F9-3).** The desktop-app copy (`keystore.sealed.viewer`) and the account backup no longer contain the raw trace; rejected, provisional and coarse points are also filtered out of every upload, with a unit test. NOTE for the desktop app: it must accept an envelope without `raw` (see docs/UPLOAD-LAYOUT.md section 1).
- **Small per-batch history files, behind a setting (F9-2).** Setting `hist_layout` (Advanced, default 1 = legacy one file per day). Layout 2 writes `hist/<day>/<HHMM>-<n>.bin`, one small create-only file per upload, never read back or rewritten. The phone reads both layouts and the retention purge handles both. Default stays 1 until the desktop app reads layout 2.
- **Desktop copy as a daily base plus small updates, behind a setting (F9-4).** Switch "Desktop app copy as one daily file plus small updates" (default OFF). When on: the whole copy is re-sealed once a day, and new points go out as small `viewer-delta/` files at most every 15 minutes. When off: the whole copy is re-sealed hourly as before (without raw).
- **History upload can no longer lose a day (A0-9, tested).** Only a real 404 means "no file yet"; any other read error or unreadable body aborts and keeps the points queued; writes are conditional (If-Match / If-None-Match). Covered by tests against an in-memory WebDAV.
- **Upload counters (F9-7).** The log gets a daily line (uploads and bytes by kind: position, history, viewer copy, other; slots that uploaded; checks) and the export a matching `uploadsToday` block.
- **Less GPS in a vehicle (F3-2).** The continuous GPS request in vehicle state is relaxed from 5 s to 10 s while speed (within 1.5 m/s) and heading (within 10 degrees) have been steady for 6 fixes, and is closed after 60 seconds without movement (it re-opens when a regular cycle sees movement). Every fix still passes the F2 acceptance rule. Settings in Advanced (on/off, steady interval, stop delay, speed and heading bands).
- **Fewer exact alarms (F3-3).** The exact alarm (`setAlarmClock`, alarm icon) is now armed only while walking or in a vehicle; when the phone is stopped only the inexact while-idle alarm is used. The old code skipped the while-idle alarm on phones without the exact-alarm permission by mistake (that alarm does not need it).
- **One probe fewer per upload (F3):** the check that the solo folder's `config.bin` still exists (a GET at every upload, map refresh and heartbeat) now runs at most every 6 hours per process (setting).
- **Spec for the new upload layout** in `docs/UPLOAD-LAYOUT.md` (small per-batch history files, base plus delta desktop copy, pos.bin rule), shared with the desktop viewer.

### Fixes

- **Murena sign-in page fits the window width.** The Murena login page is laid out about 6 percent wider than the window, so two texts were cut at the right edge; the sign-in window now forces the page boxes to fit and wraps long button text.
- **No more false positions in the trace (F2).** One acceptance rule now decides what is displayed, stored in the trace and uploaded: network/fused fixes are refused while walking or in a vehicle and for 10 minutes after a GPS fix; a network fix repeating the same place for more than 2 minutes is dropped as a stale cache; duplicates (same place within 2 s) are dropped; impossible jumps (over 40 m/s, or over 10 m/s for a non-GPS fix) are dropped. Refused fixes stay in the raw trace only, with a `rejected` reason. All thresholds are in the Advanced settings.
- **Trace points are shown in time order (F2-5)**, even when GPS fixes were saved late.
- **A train no longer drops to "walking" when GPS is lost (F2-4):** the vehicle state is kept for 15 minutes (setting) after the last vehicle-speed fix.
- **No coarse position during a refresh (F8).** The map keeps the last definitive position, shows "Refreshing..." in the title bar and moves once, to the accepted fix. Coarse circles and the system's raw last-known fix are never drawn; if no acceptable fix arrives a message gives the last known time. Coarse or rejected fixes are never uploaded.
- **The diagnostic log can no longer be flooded by one huge line (F1-1).** Every log line is capped (400 characters by default, then "[+N chars]"); exception messages that embed a whole payload (a JSON parse error on a downloaded file wrote a 199 KB line) are shortened to the exception class and 120 characters.
- **The log export holds the last 3000 lines (F1-2)** across the rotated and the current log, instead of the last 200,000 characters.- **"Unpair" confirmation now mentions Murena Versions too**, not only the Trash, and says how to remove both.
- **Murena sign-in window (F7).** The header can no longer be drawn over the Murena page: the layout is now an XML layout that respects the status bar, navigation bar, camera cutout and keyboard; long texts wrap instead of being cut. The "Open in browser" button is removed (the external browser breaks the sign-in with "state token does not match"). "Cancel" is at the top left, and Back does the same. The "Page from: <host>" line stays.
- **"Unpair" confirmation now mentions Murena Versions too**, not only the Trash, and says how to remove both.

### Improvements

- **Hourly usage counters (F1-3)** in the diagnostic log and in the export: location cycles (continuous / borrowed / fresh), GNSS-on minutes, alarm wake-ups, HTTP requests by kind with bytes, minutes per movement state. In memory, written once an hour by the first event after the hour: no timer, no extra wake-up. Used to measure where the battery goes (commands in WORKPLAN.md, F1-4).- **Release workflow prints the APK signing certificate fingerprint** (apksigner), so the signing key can be checked in the Actions log.
- **Release workflow prints the APK signing certificate fingerprint** (apksigner), so the signing key can be checked in the Actions log.

## 0.1.0-beta29 (vs 0.1.0-beta28)

### Fixes
- **A member joining a group no longer gets stuck on "Still waiting for admin approval".** The group name file (config.bin) is re-encrypted when a member is approved, and an unreadable one no longer blocks the join.
- **Other members' positions now show on the map.** A position can be decrypted only once, so decrypted positions are kept (also across restarts) instead of being lost when two syncs read the same file.
- **Your position is re-published when a new member joins,** and the "not newer" guard is now kept per group (it was shared with solo mode, which made group publishes skip silently).
- **No more lock-in on the join-waiting screen:** the map no longer bounces back to it on every resume, and Home offers "Check now" and "Cancel join request" and re-checks by itself.
- **Stale invitations** of deleted groups are cleaned up and never offered again; a failing invitation no longer hides the next one.
### Improvements
- **Your other device on the same account shows as its own dot** ("Your other device") instead of being merged into one.
- Decrypt errors in the diagnostic log now keep the first failure.

## 0.1.0-beta28 (vs 0.1.0-beta27)

### Fixes
- **Inviting a member no longer depends on a clickable e-mail link.** The invitation reaches the invitee through the server and HopMap shows the accept/refuse dialog by itself when it opens.
- **Group creation no longer silently skips members it cannot find:** every address is looked up first and you confirm who will receive the group before anything is created.
- Account lookup also retries on the part before the "@" when the server does not index e-mail addresses.
### Improvements
- **Clear lookup errors** (no connection / sign-in expired / no match) instead of a single "no account" message, and a progress message during the lookup.
- **Picker when several accounts match** the typed address.
- **Member status in the admin page:** joined / folder shared, waiting / share failed, with the name you typed instead of a hash.
- The invitation e-mail is now optional ("Notify by e-mail"); the group name is not stored on the server.
### New features
- **Second phone on the same Murena account:** invite your own address to join a group from your other device (no share needed).

## 0.1.0-beta27 (vs 0.1.0-beta26)

### Fixes
- **Friendly error messages and visible pending-join errors**, plus a map empty state.
- **One MLS engine and saved state per group.**
- **Map polling reuses unchanged member positions** (ETag); the heartbeat keeps the last real fix time apart.
### Improvements
- **Location:** reuse recent fixes from other apps instead of starting the GPS; continuous GNSS while in a vehicle; trip starts confirmed at the candidate's pace; optional fixed upload schedule.
- **Settings:** advanced block, save on commit, validation and reset. Tour and account-benefits texts corrected.
- **Nextcloud:** warning that deleted copies stay in Trash and Versions.
### New features
- **Security:** safety numbers, key-change warning and strict MLS policy; authenticated join requests and explicit per-group sharing; group positions bound to the MLS sender; per-group member pseudonyms, salted login hashes, size padding; sign-in host allow-list and log redaction; encrypted SQLite store for trace, events and offline queue.
- **Pairing v2** on the phone.
- **Exclude members from a named list**, with confirmation.
- **Renamed to HopMap** (formerly FindMe; new application id `io.github.vipemee.hopmap`: installs next to the old app, no data migration).

## 0.1.0-beta26 (vs 0.1.0-beta25)

### Fixes

- **"App not responding" (ANR) largely eliminated.** All EncryptedSharedPreferences/Keystore access moved off the main thread and the prefs instance is now cached (one Keystore access per process); the map style loads on a background thread; the 13 MB MapLibre native library is preloaded on a background thread and map creation deferred until after the first frame; the APK is arm64-only (58 MB → 16 MB) so cold starts are fast (+440 ms measured).
- **Pairing fixed end-to-end.** QR-only pairing (a pairing link with an id and a code), scanner pinned to portrait, pairing file polled for up to 20 s, X25519 keys in raw wire format, PBKDF2 over raw bytes matching the viewer's WebCrypto.

### Improvements

- **Release pipeline builds release APKs.** Tag-triggered GitHub pre-releases now ship the minified arm64-only release APK (signed with the pinned debug key via `DEBUG_KEYSTORE_B64`), signature-compatible with local installs.

## 0.1.0-beta25 (vs 0.1.0-beta24)

### Fixes

- **Remaining main-thread disk reads on app open removed.** The MapLibre style (`osm-style.json`) was read from the APK on the main thread inside `getMapAsync` (StrictMode `ZipFile` DiskReadViolations, ANR contribution) — it is now loaded on a background thread.

## 0.1.0-beta24 (vs 0.1.0-beta23)

### Improvements

- **"Enable the PC webapp?" dialog removed.** The one-time prompt asking for the Murena password on sign-in/app open (and all the logic behind it: remembered-passphrase auto re-seal, sealed-key storage) is gone — desktop access now goes through the pairing flow only (`keystore.sealed.viewer`).

## 0.1.0-beta23 (vs 0.1.0-beta22)

### Fixes

- **Remaining ANRs ("App not responding") — root cause removed.** `SecureStore.prefs()` rebuilt the Android Keystore master key and the `EncryptedSharedPreferences` object on *every* call (Keystore disk I/O each time — visible as StrictMode violations even after beta20). The prefs instance is now created once and cached, so only the very first access (warmed on a background thread at startup) pays the Keystore cost.

## 0.1.0-beta22 (vs 0.1.0-beta21)

### Fixes

- **Crash on Android 16 when granting location permission — fixed.** The sync fallback alarm (`setAndAllowWhileIdle`, an *exact* alarm) threw `SecurityException: needs SCHEDULE_EXACT_ALARM/USE_EXACT_ALARM`; called unguarded from the foreground-service loop, it killed the app. The fallback is now skipped unless `canScheduleExactAlarms()` is true, and `SyncScheduler.enqueue` can no longer throw to its callers.
- **Crash-log export now includes the crash itself.** The log queue is flushed before the crash log is copied to `Download/`, so the `Crash:` stack trace line is no longer lost to the async writer race.

## 0.1.0-beta21 (vs 0.1.0-beta20)

### New features

- **Crash log auto-export.** On any uncaught crash, the app log is now also copied to the public `Download/` folder, as a dated crash log (MediaStore), so the log can be recovered over MTP **without developer mode or adb**.

## 0.1.0-beta20 (vs 0.1.0-beta19)

### Fixes

- **"App not responding" (ANR) when granting the location permission — root cause removed.** The diagnostic log showed bursts of main-thread Android Keystore disk I/O (EncryptedSharedPreferences via `SecureStore`) at startup and in the permission callback. All `SecureStore` access in the map screen and app entry point now runs on background threads (MLS engine restore, sharing flag, event log, sync alarm, status-icon account/session reads); the in-memory sharing flag replaces the on-main disk read in `toggleSharing()`.

## 0.1.0-beta19 (vs 0.1.0-beta18)

### Fixes

- **Crash diagnostics when granting the location permission.** A global uncaught-exception handler now writes the full stack trace of any crash (any thread) to the app log before the process dies, and every step of the location-permission callback (grant, background-location request, sharing flag, foreground service start, sync alarm) is logged and individually guarded — a failing step can no longer kill the app silently. Send the app log if a crash still occurs.

## 0.1.0-beta18 (vs 0.1.0-beta17)

### Improvements

- **Automated release pipeline.** Pushing a `v*` tag now triggers a GitHub Actions workflow that builds the APK and creates a pre-release named after the tag, with `WHATSNEW.md` as the description and the APK attached.
- **`WHATSNEW.md`** added (markdown mirror of WHATSNEW.html) so release descriptions render on GitHub.

## 0.1.0-beta17 (vs 0.1.0-beta16)

### Fixes

- **ANR / lag root cause removed.** StrictMode logging (debug builds) showed ~10 main-thread disk violations on *every* alarm cycle: the alarm and boot receivers did EncryptedSharedPreferences I/O (alarm rescheduling, event logging) directly on the UI thread. Receivers now go async first and do all disk work on a background thread; the StrictMode log now also records stack traces.
- **69-minute recording gap fixed.** A `setAlarmClock` alarm was scheduled but never delivered during deep sleep on /e/OS. A `setAndAllowWhileIdle` fallback alarm is now set alongside (separate PendingIntent), and duplicate deliveries are deduped — no more silent hours.

## 0.1.0-beta16 (vs 0.1.0-beta15)

### Improvements

- **Step counting feeds movement detection (free).** The hardware step counter (non-wakeup, counted in the sensor hub) is read at each existing cycle — zero extra battery. The per-cycle step delta is stored on every trace point (`steps`) and, when no fresh GPS speed exists (indoors, coarse fixes), steps > 0 is walking evidence (and 0 steps in a car corroborates "not walking").
- **Heading arrow under the pin.** When a fix carries a bearing, a small arrow is drawn under the pin pointing in the direction of movement.

### New features

- **Desktop↔phone pairing (app side).** Settings → "Pair a desktop app…" with the 6-digit code shown by the PC viewer: the phone fetches the pairing file from its Murena WebDAV folder, derives the shared key (X25519 + PBKDF2 with the code), decrypts a fresh passphrase and publishes the trace re-sealed for the viewer (`keystore.sealed.viewer`) — the phone's original sealed trace and passphrase never leave the phone. The phone's identity fingerprint is shown to compare with the viewer (safety number). Pairing files are one-time, expiring (TTL) and deleted after use; the code is never sent in clear or logged.

## 0.1.0-beta15 (vs 0.1.0-beta14)

### Fixes

- **Recording gaps after an ANR no longer happen.** The next wake-up alarm is now rescheduled *before* any disk/Keystore work in the alarm and boot receivers, so a process killed as "not responding" still leaves the next alarm scheduled instead of going silent for 20–30 min until the app is reopened.
- **"Stopped" is now detected when the phone is still but held.** A fresh GPS speed below the walking threshold is authoritative (candidate STOPPED) even if the accelerometer reports micro-vibrations; the accelerometer is only used when no fresh speed exists. Previously a still phone with speed=0 could stay classified "walking" for 20+ min because hand micro-motions kept the accelerometer flag on.
- **Diagnostic log no longer erases its own evidence.** The app log now rotates to an older copy at the size cap (a setting, default 2 MB) instead of being deleted — the log now keeps the history around an ANR instead of only the last few minutes.

### Improvements

- **ANR culprit logging (debug builds).** StrictMode detectAll with violations written to the app log and logcat, so a recurring "not responding" dialog leaves its cause in the diagnostic log.
- **Significant-motion storm debounced.** The one-shot motion sensor can fire dozens of times per minute; motion-triggered cycles are now debounced (min delay between cycles, a setting, default 60 s) instead of each triggering a full GPS + network publish.
- **Recording-gap events.** When a cycle finds the last point older than 2× the expected interval, a `recording_gap` event is logged with the gap length — visible in backups even after log rotation.
- **Kept (reused) points show the latest motion type**, not the stale one from when the point was first recorded.
- **Quieter recording notification** — silent, non-ongoing, minimal priority: it appears when recording is (re)activated and can be dismissed.
- **No more "fixing…" label** — a provisional (coarse) fix is displayed like a normal point (icon + datetime + accuracy) with a larger circle while it refines.

## 0.1.0-beta14 (vs 0.1.0-beta13)

### Fixes

- **No more "not responding" (ANR) dialog.** The UI thread could be blocked for seconds: location callbacks now run on a dedicated background thread instead of the main looper, the last-known-position lookup no longer blocks the UI thread, and diagnostic log file writes are now asynchronous.

### Improvements

- **Reliable position publishing.** Concurrent publishers (app open + background daemon + manual refresh) are now serialized, the shared position is never overwritten by an older point (timestamp guard), and history appends retry on write conflicts instead of silently losing a point.
- **Stopping sharing now removes your dot.** When you stop sharing, your position file is deleted from the group folder instead of lingering with an aging timestamp.
- **"Last seen" age on the map.** Each position marker now shows how long ago it was published (e.g. "5 min ago"), so a stale point (offline, no GPS) is distinguishable from a live one.
- **One dot per person.** If you use several phones with the same account, the group map now shows a single dot (the most recent one) instead of one per device.

### New features

- **Motion type on tap.** Tapping a position (live or trace) now shows a motion icon (🚗 vehicle / 🚶 walking / 🧍 stopped) next to the datetime and accuracy.
- **Stopped-motion heartbeat (new setting).** When stopped, the shared position's datetime can be refreshed much more often than a GPS fix (separate preset in Settings) — the group sees a fresh "last seen" without the battery cost of a GPS read. No new trace point is recorded.
- **Guided tour.** A 5-step in-app tour (shown once, also under Help) explains how to sign in, create/join a group, invite members and read the map.

## 0.1.0-beta13 (vs 0.1.0-beta12)

### Fixes

- **Recording now follows your movement.** The app previously did not wake up and apply the per-condition time settings when you started moving, so too few points were taken in a car and while walking. Movement is now classified (stopped / walking / vehicle) from GPS speed + accelerometer by a shared state machine with asymmetric hysteresis: switching to a faster mode is quick (a traffic jam does not downgrade a car), switching to a slower mode requires a sustained slowdown.
- **Instant wake-up on movement start.** A hardware significant-motion trigger now wakes the recording immediately when you start moving (app open or closed), instead of waiting for the full current interval. The daemon's motion sampling was also fixed (it silently failed from a thread without a looper).
- **Trace view refreshes by itself.** In trace mode, new points now appear in the heatmap and timeline on the regular poll without having to switch to live mode and back — the trace redraw no longer depends on the network sync succeeding.

### Improvements

- **Events in the history.** Wake-ups (alarm / significant motion), manual refreshes and movement-state changes are now recorded as events in the raw trace and in the diagnostic event log included in backups.
- **Richer JSON export.** Every exported point now carries the sampling interval that produced it (`sampling_interval_ms`), and coarse provisional fixes are flagged (`provisional: true`), so refined vs. coarse points can be told apart.
- **New settings** (Settings → Location & map): GPS speed max age, movement upgrade confirm time, movement downgrade delay.

### New features

- **Movement state machine** (stopped / walking / vehicle) driving the adaptive sampling interval, shared between the foreground service and the background daemon, with persisted state and per-state interval presets as before.
- **Significant-motion early wake** (`TYPE_SIGNIFICANT_MOTION`, one-shot hardware trigger, re-armed automatically) in both the app and the background daemon.
