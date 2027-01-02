# The group on the desktop viewer: current positions only (shared contract, phone and viewer)

Status: SPEC v1, DRAFT, 2026-12-31, completed 2027-01-02 after the viewer side was written (hopmap-viewer PR #11). The
phone side is not developed: it comes after seal version 2 (`SEAL-V2.md`) is merged in the app. Same text for both projects: it lives here, the viewer refers to it.

## 0. Decision

Owner, 2026-12-31: the viewer shows the CURRENT position of the group's members, as on the phone's map. No history
of other people. Off by default. Owner, 2027-01-02: this setting also works in the data mode "minimum".

The viewer does not become a member of the group (hopmap-viewer `docs/ADR-0001-sealed-copy.md`): it holds no group
key and never reads the group's folder. The paired phone, which already reads these positions for its own map, writes
them in one more file sealed for its viewer.

## 1. The file

`HopMap/solo/<deviceId>/group.sealed`: one small file, overwritten, one writer (the phone).

- Sealed with seal version 2 only (`SEAL-V2.md`, name `group.sealed`). A phone whose pairing has not switched to
  version 2 does not write it: that needs a `watch.req` of the current pairing that declared `"seal": 2`
  (`SEAL-V2.md` section 4), so the file cannot exist before the viewer reads it. This gives the protection against an older copy served again.
- Plaintext padded to a multiple of 4,096 bytes with `_pad`, so that the size does not tell how many members there are.

```json
{
  "v": 1,
  "kind": "hopmap-group",
  "exportedAt": 1798700000000,
  "group": { "key": "5f0c2a9b7d3e4168", "name": "Family", "self": ["77aa01c4e2b95d30", "c3d2e1f00f1e2d3c"] },
  "members": [
    {
      "key": "0a1b2c3d4e5f6071",
      "name": "Sam",
      "style": 2,
      "t": 1798699900000, "lat": 0.0, "lon": 0.0, "accM": 8.0,
      "status": { "v": 1, "at": 1798699950000, "state": "still", "stillSince": 1798690000000,
                  "declaredMs": 300000, "nextNewsBy": 1798700475000, "reason": "still" }
    }
  ],
  "_pad": "  "
}
```

| Field | Rule |
|---|---|
| `exportedAt` | when the phone wrote the file, epoch ms, its clock |
| `group.key`, `members[].key` | 16 lower-case hexadecimal characters: the start of SHA-256 of the UTF-8 text `<group id>` for the group, `<group id>\|<who>` for a person. `<who>` is the account, as the group's own member list gives it, for another person; the member id (lower case) for another phone of the same account as the sender, and for a member without an account in that list. All phones of a group must compute the same value. Never the id or the account in clear. |
| `group.self` | 1 or 2 keys: those under which the SENDING phone can appear in the file of another phone (by its member id, and by its account when the list gives one). |
| `name` | the name the phone shows for that group or person. Absent when the phone only has a sign-in name that is an e-mail address: the viewer then says "Member". At most 40 characters, no control characters. |
| `style` | 0 to 7, the look the phone's map gives that person, clashes already settled (`STATUS-REPORT.md` section 10). The viewer draws this look, and marks the person as a member of the group. |
| `t`, `lat`, `lon`, `accM` | time (their clock), place and accuracy in metres (optional) of the last position they shared |
| `status` | optional. Only these fields of `hopmap_status`: `v` (absent = 1), `at`, `state`, `stillSince`, `lastFixAt`, `lastCheckTs`, `lastCheckSrc`, `declaredMs`, `nextNewsBy`, `reason`, `reasonSince`, `gasp`. A list of what is allowed, not of what is removed: a battery level sent by an old phone never passes. |

There is one position per person, as on the phone's map. The owner's own phone is NOT in the list (the viewer has its
trace). Another phone of the owner is, with its name. No username of the owner, no meeting point, no past position.

A reader MUST ignore unknown fields, a file with `v` above 1 or another `kind`, and a member without a valid `key`,
`t`, `lat` or `lon` (the others are still shown). Without a valid `group.key` the whole file is ignored. An ignored file
counts as "no group": what an earlier file said is no longer shown.

## 2. The phone

- Setting "Send the group to my desktop viewer", OFF by default, in the same place as the day summaries and the
  parking position. The text says: only the last position of each member, only for my own computer.
- Which group: the one shown on the phone's map. The phone reads the positions of that group only, so this adds no
  request to the group's folder. When the user picks another group on the map, the next file holds that one.
- When: after a round of the group (`GroupSync.round`), if something other than `exportedAt` changed, and at most once
  per `viewer_group_min_interval_ms` (Advanced, 5 minutes by default; 1 minute while a watch request of the viewer is
  active). A change held back by this limit is written at the next round after it. Nothing changed: no request,
  except that the file is written again at the first round that finds it older than 20 minutes: the viewer can then tell
  a quiet group from a silent phone.
- A member who left the group, or whose position file is gone (sharing switched off), is absent from the next file.
  This is not held back by the limit above: a withdrawal is written at the round that sees it.
- The file is DELETED when the setting is switched off, no group is left, the user signs out, unpairs, or uses "Delete
  all my trace". A delete that fails is tried again, as for `parking.sealed`.
- When this is developed, `group.sealed` is added to the lists of `UPLOAD-LAYOUT.md` section 5.1 (unpair, step 2;
  "Delete all my trace", step 1) and to the list of files at the top of `SEAL-V2.md`, in both repositories.
- Data mode "minimum" (`dataMode`): the two settings are independent (owner decision 2027-01-02). With this setting on,
  the file is written in that mode too, and a switch to "minimum" that deletes the older copies does not delete it. The
  text of the mode "minimum" in the app must then say that the last positions of the group are sent as well. When this
  is developed, `STATUS-REPORT.md` section 12 and `UPLOAD-LAYOUT.md` section 2, which list what that mode writes, get it.
- Recording off: the group is still read when the map is open, so the file is still written then.

## 3. The viewer

- Reads `group.sealed` in the refresh it already makes, only when the folder listing shows another date or size (or with
  a conditional GET). Also when the phone is in the data mode "minimum". Read only: its path policy on `HopMap/`
  does not change, and it never asks for anything under `HopMap/<group>/`.
- Draws one marker per member with its look and name, no line. The popup gives the name, the age of the position
  ("position from 12 min ago", always from `t`), and the status sentence with the rules of `STATUS-REPORT.md`
  section 5. A member without `status` gets the age only.
- Late, or a problem reported: same warning badge and dimmed marker as for the owner's phones.
- The age is that of the member's position, not of the file. When `exportedAt` itself is more than 45 minutes old, a
  line says when the phone last sent the group: the silence can be the phone's, not the member's.
- A "Group" section in the right panel: name of the group, its members, an eye for each, a click centres the map.
- File absent: no section, no message. File that does not open: the last good content stays, with the plain message
  of `SEAL-V2.md` section 3.
- Nothing about members is written to disk (no cache, no name kept for the next start), nor exported (GPX, GeoJSON).
  "Forget this phone", an unpair marker and "Forget saved account" drop it from memory.
- Two paired phones in the same group (`group.key`): the list of members is that of the file with the newest
  `exportedAt`, so someone who stopped sharing does not stay because of the older file. Each listed member is drawn once,
  with the newest `t` of the files. A member whose key is in the `self` of a paired phone's file for that group is not
  drawn: that phone is already on the map with its trace.
- A `t` ahead of the computer's clock is shown as a date, never as "in N min".
- "Request position now" keeps asking the owner's phone only. It does not ask the members.

## 4. Privacy

- What the computer gets: what the phone's map already shows, for the owner of that phone. The server sees one more
  sealed file, its size (padded) and when it changes, which is related to when members send positions, something it
  already sees in the group's folder.
- Members are not asked. They already share with this person; the file adds a second screen of the same person. The
  description of the groups in the README and in the app must say so.
- Nextcloud may keep older versions of the file. Someone who has both the server and the passphrase of the pairing
  could read past positions of members from them. Not solved by this contract; `THREAT-MODEL.md` of the viewer must
  say so. An unpair changes the passphrase, not the old versions.

## 5. Rollout

An old viewer ignores the unknown file (`UPLOAD-LAYOUT.md` section 7); an old phone never writes it. No order is
needed between the two releases, only seal version 2 first.

## 6. Tests both sides must have

1. The example above, sealed with the test passphrase of `SEAL-V2.md` section 5: the phone's bytes open in the viewer
   (the vector is added here by the phone side when it is developed).
2. A member's `hopmap_status` with `battery`, and a position with unknown properties: neither is in the file.
3. A member leaves, a member stops sharing, the user changes group, switches off, unpairs: the file follows.
4. Keys: two phones of one account and one of another give the same key to the same person, and `self` matches what the
   others write.
5. Viewer: two phones in one group (one person gone from the newer file, a paired phone listed as a member), unknown `v`, a member without coordinates, a hostile `name` (HTML), an old copy.
