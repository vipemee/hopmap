# Optional properties of a stored trace point (PS1, EX1; shared contract, phone and viewer)

Written by the phone agent, 2026-12-15 (PRIORITY 0d). A point is a GeoJSON Feature of the filtered or raw trace; these two
properties are OPTIONAL: a reader MUST ignore what it does not know and MUST NOT fail on their absence. No coordinates here.

## 1. `src` (PS1): where the position came from

Property `properties.src`, a string, written at the moment the fix is obtained:

| Value | Meaning |
|---|---|
| `own_fresh` | a fix this app asked for and waited for (the GPS window of a cycle, the extra probation fix). |
| `own_continuous` | a fix of this app's own continuous GNSS request (vehicle state; the dense grid of a drive, about every 5 s). |
| `borrowed` | a fix another app (navigation, sports) obtained that the app reused to save the GPS, and the last-known fallback. |

- Absent on data written before PS1: a reader says "unknown" (or shows nothing), never guesses.
- A value a reader does not know is shown as it is.
- Cost: a few bytes per point; no extra GPS time. It does not replace `provider` (`gps`, `network`, `fused`), which says which
  sensor produced the fix; `src` says who asked for it.
- It travels with the point everywhere the point travels (trace, diagnostic export, upload to the viewer).
- Viewer task: V-I5 (popup line "source: own fresh fix / own continuous GNSS fix / borrowed from another app").

## 2. `row` (EX1): the number of a point

Property `properties.row`, a positive integer, written only into the DIAGNOSTIC EXPORT (not into the stored trace, not into the
upload):

- In `traceFiltered`: the 1-based position of the point among the POINT features (those with a geometry; events have none and
  carry no `row`) of the whole filtered trace in time order. This is the number "#N" the phone's trace screen shows when the whole
  trace is displayed. The export may be simplified (Douglas-Peucker): the points that remain keep their ORIGINAL number, so the
  numbers have holes where points were dropped.
- In `traceRaw`: only a raw point that was ACCEPTED into the filtered trace (same `timestamp`) carries the `row` of that filtered
  point; every other raw point (rejected, provisional, never stored) has none.
- A reader that finds `row` shows it as the point number; without it the reader numbers by time as before.
- Viewer task: V-I5 (the popup number equals the phone's number).
