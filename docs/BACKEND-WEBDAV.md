# WebDAV backend — Murena Workspace (Nextcloud)

Everything goes over HTTPS; contents are encrypted on the phone (zero-knowledge). The Murena account and the
groups are handled by the library [`pond-kit`](https://github.com/vipemee/pond-kit), shared with FrogTick:
this page gives what HopMap stores and how the groups work, the code of `Groups.kt` in the library is the
reference. The private trace (`HopMap/solo/`) is HopMap's own.

## 1. Endpoints

| Role | Endpoint | Auth |
|---|---|---|
| Files of the account, and folders others shared with it | `{server}/remote.php/dav/files/{login}/` (HopMap's own trace client also tries `/remote.php/webdav/`) | Basic Auth `login` + **app password** (Login Flow v2) |
| Shares and account lookup | `{server}/ocs/v2.php/apps/files_sharing/api/v1/shares`, `.../sharees` (header `OCS-APIRequest: true`) | same |

- Every member needs a Murena account. There is no public link and no invitation link.
- WebDAV: `PROPFIND` (Depth:0/1), `MKCOL`, `PUT`, `GET`, `DELETE`, with OkHttp. TLS = system authorities.
- An app password opens the whole account, so the app limits itself, before any network call: only `HopMap/`,
  and the exact folders of the groups it joined (`Confinement` in the library, `WebDavClient.isAllowedDavPath`
  for the trace).

## 2. Group folder

Created by the group's creator in their own files, `HopMap/<groupId>/`; each member's account sees it as a
received folder.

```
HopMap/<groupId>/
├── config.bin               name of the group and its members (encrypted for the group)
├── keypackages/             requests to join (MLS KeyPackage), checked against the secret of the invitation
├── mls/<time>-<rand>-c.bin  MLS commits, applied in the order of their names; -w.bin: the welcomes
├── pos/<memberId>.bin       last position of a member (one MLS message, rewritten at each send)
└── watch/<memberId>.bin     request for fast updates (WATCH-REQUEST.md)
```

- `HopMap/invites/<groupId>.txt` invites the creator's own other phones, which need no share.
- `<groupId>` and `<memberId>`: random (128 bits, hex): names reveal nothing.
- Any member can write any file of the folder. A position or a request counts only when the MLS sender is the
  member the file is named after. Positions are padded (size buckets, a setting).
- Never the trace: only the latest position is shared (ADR 15).

## 2bis. Private solo folder and sealed trace (ADR 16)

```
HopMap/solo/
├── config.bin          encrypted config (single-member MLS group)
├── pos.bin             current position (MLS-encrypted, rewritten on each publish)
├── keystore.sealed     plaintext trace (GeoJSON) sealed with AES-256-GCM, key derived from the
│                       Murena password (PBKDF2-HMAC-SHA256, 600,000 iterations) — for the local webapp
└── hist/YYYY-MM-DD.bin daily history (JSON container of base64 MLS blobs)
```

`keystore.sealed`: `"FNDMKEY1" || salt(16) || iv(12) || AES-256-GCM(JSON {v,kind:"hopmap-trace",exportedAt,features})`.
Re-sealed at each location update if local remember-me is enabled. **Risk**: offline brute-force
of the Murena password against this blob if the server is compromised (see ARCHITECTURE.md §7).
- One file per member, overwritten at each upload: no write conflicts, no unbounded growth
  for the current location.

## 3. Flows

### Sign in
Login Flow v2 in the app's window, or in the browser: the password of the account is never seen by HopMap, which
receives an app password (encrypted on the phone, revoked on the server at sign-out).

### Create a group and invite
1. The creator names the group: folder, MLS group and `config.bin` are created.
2. They type the account or the e-mail address of someone on the same server. Only an exact match is accepted.
   The folder is shared with that account (OCS user share); the note of the share carries the invitation.
3. The other person opens HopMap > Account and groups: the invitation is there, with the account it comes
   from (given by the server). Accepting it writes a signed request to join.
4. The creator's phone checks the request and admits them by itself, at its next round.

### Send a position
Off until the user agrees: asked once for each group, then a switch on the group's card. While recording is on,
the position of the slot (or of the opened map) is encrypted for the group and written to `pos/<memberId>.bin`.
Someone who has just been admitted, or who has just agreed to share, does not wait for the next slot. Stopping
the recording, switching sharing off, leaving the group or signing out deletes the file; if the network prevents
it, it is tried again at the next rounds; after a sign-out, once the same account has signed in again.

### Sign out
Recording stops, this phone's files are deleted from the groups, the app password is revoked. The groups are
paused, not left: their keys, the group shown on the map and the answer about sharing stay on the phone and
return when the same account signs in again (recognised by the server and its user id, not only by the name
typed). Recording does not start again by itself. To give a group up: leave it, or delete it, before signing out.

### Read
A round of the groups (invitations accepted, members, keys, then the positions of the group shown on the map)
goes with each upload slot and with each refresh of the open map. It has no timer of its own: while recording is
off, it happens only when HopMap is open. The tag of each file (ETag) says what is new. An MLS message can be
decrypted once: the position read is kept, encrypted, on the phone.

### Exclude or leave
The creator excludes a member: MLS removal (new keys), share revoked, their files deleted. A member who leaves
deletes their own files. When the creator deletes the group, its folder is deleted.

## 4. Groups of 0.1.0-beta42 and earlier

They used another format (invitation links, other names and messages) and are neither read nor converted. At the first
start after the update, HopMap forgets them, says so once, and deletes on the server only this phone's own
`pos/<memberId>.bin` in each of them (with retry). The folders stay in `HopMap/` of their creator's files until the
creator deletes them. A folder shared with an old invitation has another note: it is not offered.

## 5. Points of attention

- Instance quotas/throughput (Murena free tier): monitor the folder size.
- A member can delete or overwrite files of the group folder: encryption protects reading and authorship, not
  availability.
- CORS: Nextcloud does not allow cross-origin WebDAV calls from a browser.
- Not checked yet against every Nextcloud set-up: the group client uses the login name in
  `remote.php/dav/files/<login>`; a server where it differs from the user id would refuse the groups.
