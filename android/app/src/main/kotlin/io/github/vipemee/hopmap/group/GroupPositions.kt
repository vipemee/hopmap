package io.github.vipemee.hopmap.group

import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.Padding
import io.github.vipemee.pond.Cloud
import io.github.vipemee.pond.GroupMessages
import org.json.JSONObject

/**
 * The positions of a group: one MLS message per phone, `pos/<memberId>.bin`, rewritten at each send. No
 * Android here: tested with two phones and a server in memory.
 */
object GroupPositions {
    const val FOLDER = "pos"
    /** Added to a position read: who sent it, as MLS says, whatever the message claims. */
    const val SENDER = "_sender"
    private const val TAG = "GroupPositions"

    fun file(folder: String, memberId: String) = "$folder/$FOLDER/$memberId.bin"

    /** Padded to a multiple of [bucket] bytes: the size says nothing about the content. */
    fun seal(messages: GroupMessages, position: String, bucket: Int): ByteArray =
        messages.encryptApplicationMessage(Padding.padJson(position, bucket).toByteArray())

    /** Any member can write any file of the folder: it counts only when [member] signed it. [take] throws when it is not what it should be. */
    private fun open(messages: GroupMessages, member: String, data: ByteArray, take: (String, JSONObject) -> Unit): String {
        val message = messages.decryptWithSender(data)
        if (!member.equals(message.senderId, ignoreCase = true)) throw SecurityException("written by another member")
        val content = JSONObject(String(message.content))
        take(member, content)
        content.remove(Padding.FIELD)
        return content.toString()
    }

    /**
     * What was read of each member, by id. A message is decrypted once, its key is then deleted: [position]
     * is all that is left of it. [seen] tells the file it comes from, so that it is downloaded once.
     */
    class Read(val seen: String, val position: String?)

    /** Brings [known] up to date with the files of the other phones. What was read stays in it when the network fails. */
    fun read(cloud: Cloud, messages: GroupMessages, folder: String, ownId: String, known: MutableMap<String, Read>) {
        readFolder(cloud, messages, "$folder/$FOLDER", ownId, known) { member, position ->
            position.getJSONObject("geometry").getJSONArray("coordinates").run { getDouble(0); getDouble(1) }
            position.getJSONObject("properties").put(SENDER, member)
        }
    }

    /** The same for any folder with one file per member. Returns the member ids of all files, this phone's included. */
    fun readFolder(
        cloud: Cloud, messages: GroupMessages, path: String, ownId: String, known: MutableMap<String, Read>, take: (String, JSONObject) -> Unit,
    ): Set<String> {
        val files = cloud.list(path).filter { !it.isFolder && it.name.endsWith(".bin") }.associateBy { it.name.removeSuffix(".bin") }
        known.keys.retainAll(files.keys)
        for ((member, file) in files - ownId) {
            // Unreadable now, it may become readable with the next key, not before.
            val unreadable = "${file.tag} ${messages.epoch}"
            if (file.tag.isNotEmpty() && known[member]?.seen in listOf(file.tag, unreadable)) continue
            val data = try {
                cloud.get("$path/$member.bin")
            } catch (e: Cloud.NotFound) {
                continue // taken away meanwhile
            }
            known[member] = try {
                Read(file.tag, open(messages, member, data, take))
            } catch (e: Exception) {
                LogFile.log(TAG, "${path.substringAfterLast('/')} file of ${member.take(8)} refused: ${LogFile.brief(e)}")
                Read(unreadable, known[member]?.position)
            }
        }
        return files.keys
    }

    fun toJson(known: Map<String, Read>) = JSONObject().also { o ->
        known.forEach { (id, r) -> o.put(id, JSONObject().put("seen", r.seen).put("position", r.position)) }
    }

    fun fromJson(o: JSONObject?): MutableMap<String, Read> = LinkedHashMap<String, Read>().also { known ->
        o?.keys()?.forEach { id -> o.getJSONObject(id).let { known[id] = Read(it.getString("seen"), it.optString("position").ifEmpty { null }) } }
    }
}
