# Days, Stats, Parking and arrow screens: UX spec (D3-1)

Status: PROPOSAL for the owner (nothing is coded). Every label below is a proposal; the owner may change any word.
Data contract: `DAYS.md`. Language: English, plain words, no jargon.

## Rules for every screen

1. One level of information per screen; the next level only on a tap.
2. At most about 4 things visible at once (a list shows rows, but each row is one line).
3. The map gets ONE new element: a "Parking" button, an icon only. No other icon, no banner, no notification.
4. Touch targets: at least 48 x 48 dp, rows at least 56 dp high, 8 dp between targets; works at the largest system font
   (text wraps, never truncates a number); no new permission.
5. Never shown unless asked: coordinates, addresses, the single maximum speed, raw points, accuracy values,
   confidence numbers, summaries of days without data, anything older than the recording period.
6. Honesty in words: "at least" for days with a gap, "guessed" for an activity the owner did not confirm.

## Entry points

(Superseded by the bottom bar and the Journal, see As built U1 at the end.) Menu (existing top-right menu) gets two lines: "Days" and "Stats". The map screen is unchanged except:

```
+------------------------------+
|                         [menu]|
|                              |
|        (map as today)        |
|                              |
|                  [ P ]       |   <- the only new element, bottom right
|                  [ rec ]     |      above the existing round button
+------------------------------+
```

Parking button: an ICON ONLY (a parking sign "P" on a white round button, content description "Parking", no text, no car glyph; small (40 dp, touch target 48 dp); bottom right, left of the share button (FB3, 2026-12-28: above it, it covered the trace timeline); hidden when there is no parking record). Owner decision 2026-12-12.
Tap: centres the map on the parking position and shows ONE line card: "Parked at 08:42 - 350 m from you" with two
choices to get there, "Straight line to the parking" and "Back along my steps" (both the arrow screen, see "The straight direction" below), and "Open in another
app" and "Forget". Long press on the map: a list, "Go to this point", "Mark parking here" and, in a group, "Meet here".

## Screen 1: Days (list)

```
+------------------------------+
| <  Days              last 30 d|
|------------------------------|
| Today                        |
| 12.3 km - 2 h 10 in transit  |   one row per day that has data,
| 8,412 steps                  |   newest first
|------------------------------|
| Yesterday                    |
| at least 4.1 km - 40 min     |
|------------------------------|
| Mon 9 Dec                    |
| 0.8 km - 12 min - 1,904 steps|
+------------------------------+
```

Visible per row (3 things): day name, distance and time in transit, steps (steps omitted when the counter is
unavailable, never "0 steps"). Day with a gap: "at least" before the numbers. Days without data are not listed.
Empty state: "No days yet. Days appear when the app has recorded a trip." Header line right: "last 30 d" = the
recording period (the setting), so the limit is visible.
Tap a row: the day timeline. Swipe is not needed on this screen. NEVER shown: places, maps, speeds.

## Screen 2: Day timeline

```
+------------------------------+
| <  Wed 11 Dec     [<] [>]    |   previous / next day (also swipe)
|------------------------------|
| Place 1      22:10 - 07:40   |   stay
| Car      25 min - 18 km      |   trip (guessed: shown with "?")
| Place 2      08:05 - 17:30   |
| Walk     12 min - 0.9 km     |   (11:00-13:00 had no recording: no row, nothing drawn)
+------------------------------+
```

Row kinds: stay ("Place N", from-to) and trip (activity, duration, distance). OD-3 (owner decision 2026-12-13): there is NO "Not recorded" row (it was a gap row, muted, grey); a silent period is simply not drawn, the day shows what was recorded. The gap flags stay in the stored day summary (docs/DAYS.md, contract unchanged), "at least" still marks a figure over a gap, and the reason of a silence stays available in the trace view, in the find-a-moment answer and in the status sentence. A day whose only content is a silence lists nothing ("Nothing recorded this day"). Old wording, no longer built: "Not recorded
11:00-13:00 - <reason>". Each row is one line; at most about 4 visible without scrolling is not required here (the
day is a list), but a row never has a second level of text. Activity label gets "?" while only guessed: "Car?".
Gap reasons in plain words (from the F5 codes; shown in the trace view, the find-a-moment answer and the status sentence, no longer in the Days timeline): `location_off` "location was switched off", `permission_missing`
"location permission was missing", `recording_off` "recording was off", `process_restarted` "the app was
restarted", `alarm_late`/`service_overdue`/`timer_late` "the phone was asleep", `no_fix` "no position found",
`unknown` "reason unknown".
Place names: "Place N" by default; the owner may rename a place on the phone ("Home"); the name never leaves the phone.
Tap a stay row: shows it on the map (the map screen opens centred, back returns here). Nothing else.
Tap a trip row: the trip card (screen 3).
NEVER shown: addresses, coordinates, per-point data, confidence, speeds (speeds are on the trip card, one level deeper).

## Screen 3: Trip card (bottom sheet on the day timeline or map)

```
+------------------------------+
| Car? 08:05 - 08:30           |   title: activity (with "?" if guessed), times
| 18 km - 25 min - 31 km/h avg |   the three numbers: distance, time, mean speed while moving
|------------------------------|
| [ Change activity ]          |
| [ Export GPX ]               |
| [ Go back this way ]         |   -> arrow screen
+------------------------------+
```

Visible: title, one line of numbers, three buttons (4 things). Speeds as percentiles appear only if the owner taps the
numbers line ("Typical 31 km/h - Fast 49 km/h - Slow 9 km/h"); never a maximum.
"Change activity": list of one tap each: "Walk", "Run", "Bike", "Vehicle", "Train", "Bus", "Tram",
"Other"; the original guess stays stored; the card then drops the "?".
"Export GPX": the Android share sheet (no network). A trip with a gap: a one-line note "Exported in N parts
(there is a gap in the recording)".

## Screen 4: Stats

```
+------------------------------+
| <  Stats                     |
| [ Week ] [ Month ] [ All ]   |   "All" = the whole recording period; text below says "last 30 days"
|------------------------------|
| Walk    4 h 10 - 18 km       |   one row per activity, only those present:
| Car     6 h 30 - 310 km      |   time and distance
| Bike    1 h 05 - 16 km       |
| Steps   mean 7,800 a day - best 14,200 |
+------------------------------+
```

Header note under the selector, one line: "Last 30 days. Days with gaps count as 'at least'."; shown only when it applies:
"3 days had gaps. 5 trips are guessed."
Tap an activity row: its second level: "Trips 12 - Mean speed 4.8 km/h - Typical 4.6 km/h - Fast 6.1 km/h" (slow figure
in a further tap: "Slow 3.2 km/h"), and a small distribution bar. NEVER the maximum speed. Nothing outside the
recording period: there is no "year" and no "all time".
Empty state: "Nothing to show yet."

## Screen 5: Arrow screen (D8, "Go back this way" and "Walk back")

```
+------------------------------+
| X  Back along the trace      |
|                              |
|            ^                 |   one big arrow (about half the screen)
|           /|\                |   turns with the compass
|            |                 |
|          120 m               |   distance to the next point
|     1.4 km left in total     |   distance left
|  [ Open in another app ]     |
+------------------------------+
```

Visible: the arrow and two numbers (distance to the next point, total left); plus the one button "Open in another app" in
a small menu entry, not a main button. The path is drawn faintly below (plain map layer). Off the path: the first
number line becomes "You are 40 m from the path". Arrival: "You are back at the start." and the screen closes after a
tap. The screen stays on only while open; leaving the screen ends fast positioning.
"Open in another app": opens the Android chooser; before it, one line: "This app will compute its own route over
roads and may not follow your steps." Also in the menu: "Share GPX".
NEVER shown: coordinates, accuracy, waypoint lists.

## Wording table (PROPOSAL)

Days, Stats, Parking, Walk back, Open in another app, Mark parking here, Parked at <time> - <distance> from you, Place <N>,
at least, last 30 days, Change activity, Export GPX, Go back this way, Walk, Run, Bike,
Vehicle, Train, Bus, Tram, Other, Week, Month, All, Typical, Fast, Slow, Mean speed, Steps, Trips,
"No days yet. Days appear when the app has recorded a trip.", "Nothing to show yet.", "You are <N> m from the path",
"You are back at the start."

## Questions for the owner

1. Is "Place 1, Place 2" acceptable by default, with renaming on the phone ("Home")?
2. Trip card: are three buttons enough, or should "Export GPX" live only in the menu?
3. Stats: are Week / Month / All the right selectors (no custom dates)?
4. Day row: show steps on the same line, or only inside the day?
5. (closed 2026-12-12) The map button is an icon only (parking sign), content description "Parking".

## As built (D6, D7; the wording is still a proposal)

- Change activity (D6-2): there is NO "Change activity" button. The activity label itself is the control: on the trip card
  it is underlined, in a timeline row the label is its own touch target. A tap opens the list (Walk, Run, Bike, Car,
  Train, Bus, Tram, Other vehicle, Other, and "Use the app's guess" once a choice was made). The card and the rows then
  say "Car" instead of "Vehicle?".
- Gestures of the day screen (FB4 to FB6, 2026-12-28, replace the line above): every line, place or trip, works alike. A tap anywhere
  on it opens its menu (trip card; for a place: Show on map, Rename, Remove). Touch and hold changes it: the activity of a trip, or
  Rename / Remove for a place, with Undo after a removal. No pencil and no cross. On a trip line the activity is a picture in its
  family colour, with a tick when the owner chose it. One line at the top says it; TalkBack reads the activity, who chose it, and
  offers each change as an action. "Vehicle" replaces Vehicle, Car and Other vehicle.
- Stats (D7-1): Week / Month / All as three buttons; under them one bold line "Last 12 days" (the real number of days,
  or "Today"), then, only if it applies, one muted line ("2 days had gaps, so totals are "at least". 5 trips are
  guessed: tap a trip in Days to correct it."). One row per activity: label and "4 h 10 - 18 km" on one line, a thin
  plain bar under it (share of the moving time, no axis, no number). A tap opens the detail in place: "Trips 12 - Mean
  speed 4.8 km/h" and "Typical 5 km/h - Fast 6 km/h - Slow 3 km/h" (whole km/h, one level, no further tap for the slow
  figure). A "Steps" row appears only when a day has steps. No chart besides the bar; no maximum.

## As built (D8, the arrow screen; the wording is still a proposal)

- Entries: the trip card has "Go back this way" (not for a trip that is only a gap); the Parking card has "Back along my steps".
  The way back is portrait only.
- Layout, top to bottom: the big arrow (turns with the compass; a pale disc and "Walk a few steps so I can find the
  direction." when there is no heading; a ring with a tick on arrival), two numbers side by side ("next point 120 m",
  "1.4 km left"), ONE message line (off the path, no heading, straight arrow to the parking, or arrival), then the plain map with the
  path in blue, the next point in orange and the position in green. Nothing else is visible: no coordinates, no accuracy.
- The menu (three dots) holds "Share the way back (GPX)" and "Open in another navigation app". The second shows the warning and
  two buttons: the geo: link (filled, the default) and the web directions link with up to 9 waypoints (outlined, with a note
  that it is a web link). Cancel closes it.
- Settings (Advanced, "Way back: ..."): advance radius, simplification tolerance, seconds between positions, off-path
  distance, waypoints in a directions link, points the target may jump over.
- Not built: a day range (only one trip at a time); the screen does not close by itself after arrival (the back arrow does).

## The straight direction (GT, 2026-12-31; not seen on a phone)

- The same screen with one target and no recorded point: the arrow, ONE distance (straight line), what there is to say, the map
  with this phone, the target and a line between them. No "next point / left", no "away from the path", no GPX in the menu;
  "Open in another navigation app" gives the destination only.
- Entries: "Straight line to the parking" (Parking card), "Go to this point" (long press on the map), "Direction" (bubble of a
  member or of the owner's other phone; also reached from the phones list, for TalkBack).
- A member moves: their position is read at the pace of the open map and asked for with the same watch request (its limits and
  refusals apply; nothing is asked when this phone does not share). The words of the bubble give its age; what became of the
  request is below it. When they stop sharing or leave, the arrow and the distance go, and come back if they share again.
- Meeting point (GT5): the target of a notification or of "Go there" on its flag. Below the distance: who proposed it, when, until
  when, which group. Cancelled, replaced, hidden or past its time while the screen is open: the arrow goes and the screen says so.
- Arrival is not the end: beyond `direction_leave_m` (30 m, never less than the accuracy) the arrow is back.
- Landscape: arrow and words on the left, map on the right. The words scroll with a large font.
- TalkBack: the arrow says "Ahead to the right, 350 m" in eight directions and round distances, only when that changes and at
  most every `direction_speak_s` (10 s); arrival and a lost target are said at once.

## As built (D6-5, trips merged after a correction)

- When two trips that follow each other have the same activity (after the owner's correction), the Days timeline shows ONE
  row and the Stats count ONE trip. Example: walk, drive, walk; the owner changes the drive to "Walk": one walk row.
- Nothing is lost: the recorded trips stay as they were; "Use the app's guess" on the merged trip splits them again.
- No new button. The trip card of a merged trip shows one muted line, "3 trips of the same activity shown as one". Tapping the
  activity label changes the activity of the whole merged trip.
- Not merged: a stay between them, a flagged gap between them, or a change of day.

## As built (U1, two screens: Map and Journal; supersedes "Entry points" above)

Two screens, one bottom bar with two entries (Map, Journal). The Map is the launch screen.

```
Map                               Journal
+------------------------------+  +------------------------------+
| HopMap        [me][group][:] |  | <- Journal                   |
|  (live position, group,      |  | +--------------------------+ |
|   status sentence, P button) |  | | Trace                    | |
|                              |  | | Your positions on the... | |
| [focus] [phones]       [rec] |  | | Today and yesterday: 5 km| |
|------------------------------|  | +--------------------------+ |
|   (o) Map        [ ] Journal |  | | Days  (Today: 3.2 km...) | |
+------------------------------+  | | Stats (Last 7 days: ...) | |
                                  |------------------------------|
                                  |   [ ] Map       (o) Journal  |
                                  +------------------------------+
```

- The three cards are large touch targets (at least 96 dp). Each has a title, one fixed hint line and ONE live line computed from the day summaries only (no trace read): Trace "Today and yesterday: 12.3 km", Days "Today: 3.2 km, 4,210 steps", Stats "Last 7 days: 18 h in transit". TalkBack reads the three lines of a card as one sentence.
- Trace card: returns to the existing Map with the trace layer on (the "My trace" button left the map's button row). Days and Stats open above the Journal; Back returns to it.
- Back: Journal to Map, Map exits. A tap on the other bar entry switches screen. The 3-dot menu keeps Account, Group, Settings, Help, About; Days and Stats left it.
- The card last opened takes the focus when the Journal is shown again (a plain preference on the phone, nothing sensitive).
- The day timeline still opens the Map on a time range ("Show on the map"), as before.

## As built (U2, calendar view in Days)

- Days has a List / Calendar switch (Calendar first, the last choice is remembered). The list stays: it is the linear reading for a screen reader and for a long history.
- Calendar: month title with previous and next arrows (limited to the recorded period), weekday names in the locale's order, 6 rows at most, the day number and, under it, a 3 x 2 block of dots. Each activity family has a FIXED slot: Walk, Run, Bike on the first row; Car, Public transport, Other on the second. Colours come from ActivityStyle.
- One dot per family per day (all trips of the family grouped), four sizes by time: under 15 min (6 dp), up to 1 h (9 dp), up to 3 h (12 dp), over 3 h (15 dp); under 1 minute: no dot. Same thresholds as the viewer.
- A recorded day without trip: a faint hollow ring. A day without summary: nothing (never drawn as data). Days outside the recorded period and days of the neighbouring months: grey. Today: ringed.
- Tap a recorded day: its card appears under the grid (distance, time in transit, steps, the dots with their names and times). A tap on the card or a second tap on the day opens the day timeline. The legend (six families, the sizes, the ring) sits under the card and folds itself after the first day is opened.
- Each cell has one spoken label: "Yesterday, 12 December: Walk 1 h 14, Car 25 min, 8,412 steps"; days without data read "not recorded" or "outside the recorded period" and cannot be selected.
