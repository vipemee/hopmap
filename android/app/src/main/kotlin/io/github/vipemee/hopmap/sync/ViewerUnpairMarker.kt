package io.github.vipemee.hopmap.sync

import org.json.JSONObject

/**
 * 3A / CR-B16: the explicit unpair marker of the viewer copy (docs/UPLOAD-LAYOUT.md section 5.1). Written at unpair, sealed
 * with the passphrase being forgotten, so only that pairing's viewer can open it and the server cannot forge it. Deleted at the
 * next pairing. Pure.
 */
object ViewerUnpairMarker {
    const val FILE = "viewer-unpaired.sealed"
    const val KIND = "hopmap-viewer-unpaired"

    fun envelope(unpairedAtIso: String): JSONObject =
        JSONObject().put("v", 1).put("kind", KIND).put("unpairedAt", unpairedAtIso)
}
