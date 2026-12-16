package com.efira.app.modem.qc

import org.json.JSONException
import org.json.JSONObject

/**
 * Parses a batch of NV item changes in the JSON format modem tweak collections use. Top-level keys are "sim0", "sim1"
 * or "dualsim" (both SIMs, first SIM first); each holds EFS directories, each directory file names, and each file
 * {"op":"w","data":"<hex>"} to write or {"op":"d"} to delete. The second SIM's item has "_Subscription01" appended.
 */
object EfsImport {
    /** One change: write [content] to the item file at [path], or delete it when null; [slot] is the SIM. */
    class Op(val path: String, val content: ByteArray?, val slot: Int)

    private const val SECOND_SIM = "_Subscription01"
    private val BLOCKS = mapOf("sim0" to listOf(0), "sim1" to listOf(1), "dualsim" to listOf(0, 1))

    /** The changes in [text], in order; throws [IllegalArgumentException] saying what is wrong. */
    fun parse(text: String): List<Op> {
        val root = try {
            JSONObject(text)
        } catch (error: JSONException) {
            throw IllegalArgumentException("not JSON: ${error.message}")
        }
        val out = ArrayList<Op>()
        for (block in root.keys()) {
            val slots = BLOCKS[block] ?: throw IllegalArgumentException("«$block»: only sim0, sim1 and dualsim are known")
            val folders = root.optJSONObject(block) ?: throw IllegalArgumentException("«$block» holds no directories")
            for (slot in slots) for (folder in folders.keys()) {
                val files = folders.optJSONObject(folder) ?: throw IllegalArgumentException("«$folder» holds no files")
                for (name in files.keys()) {
                    val change = files.optJSONObject(name) ?: throw IllegalArgumentException("«$name» is no change")
                    val path = folder.trimEnd('/') + "/" + if (slot == 1 && !name.endsWith(SECOND_SIM)) name + SECOND_SIM else name
                    if (!folder.startsWith("/") || name.isEmpty() || '/' in name || path.split('/').any { it == ".." || it == "." }) {
                        throw IllegalArgumentException("«$path» is no path of the modem's file system")
                    }
                    out += when (val op = change.optString("op")) {
                        "w" -> Op(path, bytes(change.optString("data")) ?: throw IllegalArgumentException("«$path»: its data is not hex bytes"), slot)
                        "d" -> Op(path, null, slot)
                        else -> throw IllegalArgumentException("«$path»: «$op» is neither w (write) nor d (remove)")
                    }
                }
            }
        }
        if (out.isEmpty()) throw IllegalArgumentException("no changes in it")
        return out
    }

    /** Parses hex text (whitespace allowed); null if empty or not hex. */
    fun bytes(hex: String): ByteArray? {
        val digits = hex.filterNot { it.isWhitespace() }
        if (digits.isEmpty() || digits.length % 2 != 0 || digits.any { Character.digit(it, 16) < 0 }) return null
        return ByteArray(digits.length / 2) { index -> ((Character.digit(digits[index * 2], 16) shl 4) or Character.digit(digits[index * 2 + 1], 16)).toByte() }
    }
}
