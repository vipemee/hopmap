# HopMap Architecture — MVP (Murena Workspace backend)

Group location sharing, end-to-end encrypted, **without a dedicated server**: storage and relay go
through **Murena Workspace (Nextcloud)** via WebDAV + folders shared between accounts, as in the previous ShareMyLoc
project. No personal hosting is needed for the MVP.

- Principles: see [README.md](../README.md)
- Decisions taken (including ADR 14 = Murena backend for the MVP): [DECISIONS.md](DECISIONS.md)
- WebDAV storage and flows in detail: [BACKEND-WEBDAV.md](BACKEND-WEBDAV.md)
- Self-hosted dedicated server (Node/TS + PostgreSQL + WebSocket + ntfy): **future V2 option**,
  the bootstrap code is kept in `server/` and `docker/` (see §9).

## 1. Overview

```
┌────────────────┐   HTTPS (WebDAV + OCS)   ┌─────────────────────────────┐
│  App Android   │ ◄──────────────────────► │  Murena Workspace           │
│  (Kotlin,      │   MLS-encrypted blobs    │  (Nextcloud, murena.io      │
│   io.github.vipemee.hopmap│  + metadata only        │   or self-hosted instance)  │
└────────────────┘                          │  folder shared with the     │
                                            │  accounts of the members    │
                                            └─────────────────────────────┘
```

**Golden rule: zero-knowledge.** Murena only stores and sees **MLS-encrypted blobs** and
metadata (random file names, sizes, dates, IPs). No plaintext location ever transits through or
is stored on the server.

## 2. End-to-end encryption: MLS (RFC 9420)

Each HopMap group = one **MLS group**, as decided (ADR 6).

- The group creator creates the MLS group locally (mls-kmp on Android, pure Kotlin — ADR 15).
- MLS messages (KeyPackage, Welcome, Commit, Proposal) are relayed **as encrypted/opaque files**
  in the shared WebDAV folder (see BACKEND-WEBDAV.md §3) — Murena cannot read them.
- A location = an MLS-encrypted message (current epoch) whose plaintext is **GeoJSON RFC 7946**
  (`Point [lon, lat, alt?]`, properties `timestamp` ISO-8601 UTC, `accuracy_m`, `altitude_m`,
  `speed_mps`, `bearing_deg`, `provider`), stored in `pos/<membre>.bin` (current location,
  overwritten) and `hist/YYYY-MM-DD/<membre>.bin` (day's history).
- Revocation: removal Commit MLS → new epoch → the excluded member can no longer decrypt anything.
  The admin's phone also revokes the share and deletes the excluded member's files.
- MLS authenticates each message: a member cannot forge another member's location.

## 3. Authentication and roles

Everyone who shares with a group has a Murena account; its password is never entered in the app. Sign-in uses
**Login Flow v2** → **revocable app password**, used as Basic Auth. The creator shares the group folder with the
accounts of the members, whose invitation appears in their app. The code is the library `pond-kit`, shared
with FrogTick (BACKEND-WEBDAV.md §3).

Signing out deletes the app password and pauses the groups. **Their keys stay on the phone**, encrypted (Android
Keystore), bound to the server and the account: the same account gets its groups back when it signs in again,
another account neither sees nor uses them. Leaving or deleting a group deletes its keys.

The app password is stored encrypted on the Android side (`EncryptedSharedPreferences` +
Android Keystore MasterKey, reused from ShareMyLoc). It can be revoked at any time in the Murena
account settings.

**The stored values are in four files** (CR-I1, `auth/SplitPrefs.kt`; the lists are in `StoreFiles`), because Android writes a whole
preference file again for every change. A value that is in no list stays in the first file.

| File | Encrypted | What |
|---|---|---|
| `hopmap_secure_prefs` | yes | account, pairing, id of this phone, choices about the groups, all the settings: not written by a check of the recording |
| `hopmap_mls` | yes | the state of the encryption of the private trace: written once per batch of messages, BEFORE the batch leaves (`mls/MlsBatch.kt`) |
| `hopmap_state` | yes | what tells a place, a member or a pairing and changes often: last position, windows of the acceptance rule, last status, watch request |
| `hopmap_runtime` | **no** | times, counters and the name of the movement state ("walking"): when the next check is due, how many failures. No position, place, member, id or key. Only this app can read it; the diagnostic log beside it already holds the same kind of facts |

At the first start after the update the values are copied with a mark in one write, the new file is read back from the disk, and only then the
old ones are removed: an app that is stopped in between loses nothing. "Sign out" and "Delete all my trace" reach all four; none is in a backup
(`allowBackup="false"`, `data_extraction_rules.xml`).

**Scope limitation (server-side):** a Nextcloud/Murena app password is *account-wide* — there is
no per-folder app password, so the grant technically covers the whole workspace. HopMap therefore
enforces the boundary **client-side**: `WebDavClient` refuses (SecurityException, before any
network call) any WebDAV/OCS path outside `/HopMap/` in the owner's tree, outside a mounted group
share (`…/files/<login>/<groupId>`, resolved from `/HopMap/<groupId>`), or outside the bare
endpoint roots used for connectivity probing. All HopMap data lives under `HopMap/` only.

> Local accounts (email + password): impossible without a dedicated server (ADR 8) → postponed to
> the "dedicated server" mode in V2. In the MVP, authentication goes exclusively through Murena
> accounts.

## 4. Android client (Kotlin, `io.github.vipemee.hopmap`)

- **Google-free location**: `LocationManager` (standard API), never `passive`, never the Play
  Services Fused Location. "Now" location: logic reused from ShareMyLoc (last location reused if
  < 2 min, otherwise `requestSingleUpdate` network + GPS, 15 s max).
- **Waiting for the GPS (GW1, GW2, 0.1.0-beta51)**: a non-GPS fix that the acceptance rule would refuse does not end the wait
  (`GpsFirst`); the usual limits of the wait apply. Precise non-GPS fixes that follow each other like a drive (`NonGpsRide`) only open the
  continuous GPS and keep the checks close together: they are never a position and never evidence for the movement state.
- **Moving the stored values (CR-I1)**: the old file is the truth until the new one was verified and then marked `used`, in a second write. A copy that is
  only marked `copied` is made again at the next start. If the write of `used` fails, a note in the old file (`not_moved_...`) says not to believe that mark.
  Then the old values are removed. Tested for every failure and stop, three starts in a row, with newer values stored in between (`CrI1MoveFailuresTest`).
- **When the next check comes (OC7, 0.1.0-beta54)**: `CyclePlanner` is the only place that decides it, without Android: the pace of the movement, sooner after a
  displacement, a check without a precise position or the end of a trip, the no-GPS pace or a drive without GPS, someone watching, and the quick checks
  after a motion trigger. `RecordingCycle.planFacts` reads what it needs; the service, the alarm and the scheduler ask it.
- **A drive without GPS when the alarm records alone (GW4, 0.1.0-beta54)**: no open GPS there, only closer checks with a longer, bounded wait
  (`NonGpsRide.closer`, `RecordingCycle.closeChecks`). `GpsFacts` writes why a check got no GPS position, without any coordinates.
- **One recording cycle (OC, 0.1.0-beta51)**: `RecordingCycle` measures, judges the movement (`CycleRules`, `MovementStateMachine`), judges
  the position (`PositionGate`), stores and plans. The service loop and the sync alarm both run it; what differs between them is an
  explicit input (`CycleCaller`: accelerometer source, continuous GPS allowed, number of extra positions). The alarm opens the continuous GPS
  only while the service runs: without a foreground service Android gives a background app few positions. The map refresh shares the last
  part only (`store`) and never changes the movement state. `CycleLock` lets one cycle run at a time, with bounded waits and never during an
  upload; the map joins a running cycle. Uploads are in `CycleUpload`.
- **Recording restart (R1, 0.1.0-beta50)**: the service is started again after a boot, after an update of the app and from the sync
  alarm, when recording is on and "location all the time" is granted (`ServiceRestart`). If Android refuses, the alarm records alone.
- **Continuous sharing**: foreground service `foregroundServiceType="location"` + persistent
  notification (mandatory), permissions `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`,
  `FOREGROUND_SERVICE_LOCATION`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, and, only if the owner allows it
  from the Steps line (Days screen) or the Steps row (Settings), `ACTIVITY_RECOGNITION` ("Physical activity"): used for
  nothing but the hardware step counter (daily step total stored encrypted on the phone; it leaves the phone only inside the day summaries and only when the owner switched "Send day summaries to the desktop viewer" on, sealed with the desktop passphrase; never to a third party) and the walking hint. Android shows this permission as "Physical activity"; HopMap explains it in plain words before the system dialog, and never asks at first launch.
- **Battery (ADR 10)**: **automatic adaptive interval** (stationary 5–15 min, walking 1–2 min,
  vehicle 15–30 s), distance filter, geofencing for zone alerts, motion detection via
  accelerometer, batched uploads via AlarmManager alarm, only the last location of each window is
  written. No wakelock.
- **Reception without push (adapted ADR 11)**: no FCM, no ntfy without a dedicated server →
  **WebDAV polling** (PROPFIND Depth:1 + GET of new files via ETags) every 30–60 s in the
  foreground, and in the background via AlarmManager alarm setAndAllowWhileIdle (frequency limited
  by Doze, ~15 min minimum) + local geofencing. Live "find my phone" therefore depends on another
  member having the app open, or on V2.
- **Map**: MapLibre Native + `assets/osm-style.json` (OSM mirrors, configurable URL, local cache),
  markers + accuracy circle (≤ 1 km), age of locations displayed, stale locations greyed out.
- **Network security**: `usesCleartextTraffic="false"` + `network_security_config` (system CAs
  only) — reused from ShareMyLoc.

## 5. History and retention (adapted ADR 9)

No server-side purge possible (no server) → **cooperative retention on the clients**:

- History is stored in per-day files `hist/YYYY-MM-DD/<membre>.bin` (MLS-encrypted).
- The group retention (default 30 days, choices 7/30/90/365/unlimited) is stored encrypted in
  `config.bin` at group creation.
- At each sync, each client deletes (WebDAV DELETE, permission 15) the `hist/` files older than
  the retention. GPX export on the client at any time.

## 6. "Find my phone" web app (V2)

Nextcloud does not send CORS headers on its WebDAV/OCS endpoints: a browser therefore cannot call
them directly. The V2 web app therefore requires the **dedicated server mode** (§9,
which adds CORS and real push), or a CORS proxy configured by the user themselves (at their own
risk: the proxy sees the metadata). In the MVP without a dedicated server, the fallback for
finding a phone is another group member's Android app.

## 7. Threats and privacy

- **GPS of another app** (`FreeGps`): while you walk or ride, HopMap also receives the positions the GPS gives to another app (navigation, sport). Android does not say which app it is; HopMap cannot know it and stores nothing about it. These positions are kept under the same rules and with the same encryption as HopMap's own, and marked `borrowed`. The diagnostic counters hold numbers only.
- **Metadata visible to Murena**: existence of the folder, number of files, sizes, dates, client
  IPs. Contents encrypted. Random file names (nothing leaks through the name).
- **Abuse**: any link holder can write/delete files → MLS encryption protects reading and
  authenticity; optional link password recommended; MLS revocation + admin DELETE in case of a
  problem.
- **Excluded member (revocation limits)**: MLS removal + OCS share revocation stop all FUTURE
  access (new epoch, server refuses requests), but positions already downloaded by the excluded
  member remain readable by them — inherent to end-to-end encryption. Group management is
  single-admin (ADR 13/19), so concurrent `config.bin` rewrites are not a concern.
- **GDPR**: explicit consent when creating/joining a group, "pause" button, leaving the group =
  deletion of one's own files + departure Commit MLS. EU hosting (murena.io).
- **Transport**: HTTPS mandatory (WebView and OkHttp: system authorities only, cleartext blocked
  on the Android side).
- **Known limits of the Murena backend**: instance throughput/quotas (Murena free tier), possible
  sharing between accounts disabled by the instance admin, no push.
- **Sealed blob risk (ADR 16)**: `HopMap/solo/keystore.sealed` (trace encrypted with a key derived
  from the Murena password) is hosted on the Murena server. An attacker compromising this server
  can attempt an **offline brute-force of the Murena password** against this blob — the same risk
  accepted by Nextcloud's E2E encryption, which relies on the same principle. Countermeasure: a
  strong Murena password. The WebDAV app password CANNOT be used as a sealing secret (it transits
  to the server in a Basic header). On the phone, the "remember" option stores the password
  encrypted at rest (EncryptedSharedPreferences / Keystore): local risk only. Apart from that,
  HopMap does not weaken account protection: separate, revocable WebDAV app password, MLS keys in
  the Keystore (non-exportable).

## 8. Roadmap

- **MVP**: Murena auth (Login Flow v2) for every member, MLS groups
  (folder shared with their accounts), live Android sharing (adaptive foreground service), encrypted 30-day
  history with cooperative purge, MapLibre map, exclusion = MLS Commit + DELETE.
- **V2**: "find my phone" web app (requires the dedicated server), self-hosted dedicated server
  (Node/TS + PostgreSQL + WebSocket + ntfy push — bootstrap code in `server/`, `docker/`),
  selective visibility, GPX export, passkeys, local accounts.
- **V3**: advanced multi-device, wearables, offline, integrations.

## 9. "Dedicated server" mode (future, bootstrap code kept)

`server/` (Node.js + TypeScript + Fastify + Prisma, zero-knowledge relay) and `docker/`
(Docker Compose: PostgreSQL + ntfy + server) remain in the repository for V2: they bring
real-time (WebSocket), push (UnifiedPush/ntfy), server-side retention purge, local accounts and
CORS for the web app. The Android client will have to support both backends (Murena WebDAV /
HopMap API) behind an abstract storage interface.
