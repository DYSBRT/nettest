package com.efira.app.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Imported cell files (docs/cell-file.md): stored unchanged in the app's files, parsed at start, and used to
 * name the modem's cells. They never leave the phone.
 */
class CellFiles(private val context: Context, private val scope: CoroutineScope) {
    /** A stored file: its original name, the network for rows that give none, and whether it is enabled. */
    class Entry(
        val id: String,
        val name: String,
        val bytes: Long,
        val addedAt: Long,
        val enabled: Boolean,
        val network: Operator?,
        /** Null while parsing, or if parsing failed. */
        val data: CellFileData?,
    )

    /** A parsed file not stored yet. */
    class Pending(val name: String, val bytes: ByteArray, val data: CellFileData, val network: Operator?)

    private val dir = File(context.filesDir, "cell_files")
    private val prefs = context.getSharedPreferences("cell_files", Context.MODE_PRIVATE)

    private val list = MutableStateFlow<List<Entry>>(emptyList())
    val files: StateFlow<List<Entry>> = list

    /** Index of the enabled files for naming modem cells; rebuilt whenever a file is parsed, added or toggled. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val index: StateFlow<com.efira.app.modem.FileCellIndex> = list
        .mapLatest { com.efira.app.modem.FileCellIndex.build(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, com.efira.app.modem.FileCellIndex.EMPTY)

    private val techMask = MutableStateFlow(prefs.getInt("techs", CellTech.ALL))

    /** Technology filter, as a mask of [CellTech.bit]: a site passes if it has any of them. */
    val techs: StateFlow<Int> = techMask

    init {
        scope.launch(Dispatchers.IO) { load() }
    }

    private fun load() {
        val index = runCatching { JSONArray(prefs.getString("index", "[]")) }.getOrDefault(JSONArray())
        val kept = (0 until index.length()).mapNotNull { at ->
            val item = index.optJSONObject(at) ?: return@mapNotNull null
            val id = item.optString("id").ifEmpty { null } ?: return@mapNotNull null
            val file = File(dir, id)
            if (!file.isFile) return@mapNotNull null
            Entry(id, item.optString("name"), file.length(), item.optLong("added"), item.optBoolean("enabled", true), Operator.ofKey(item.optString("network")), null)
        }
        list.value = kept
        // Parse one at a time so small files are ready before a big CLF.
        for (entry in kept) {
            val data = runCatching { CellFileParser.parse(File(dir, entry.id).readBytes(), entry.network?.let(::networkOf)) }.getOrNull()
            list.update { entries -> entries.map { if (it.id == entry.id) Entry(it.id, it.name, it.bytes, it.addedAt, it.enabled, it.network, data) else it } }
        }
    }

    private fun save() {
        val index = JSONArray()
        for (entry in list.value) {
            index.put(
                JSONObject().put("id", entry.id).put("name", entry.name).put("added", entry.addedAt).put("enabled", entry.enabled)
                    .put("network", entry.network?.key ?: ""),
            )
        }
        prefs.edit().putString("index", index.toString()).apply()
    }

    /** Reads and parses the file at [uri] (from the system picker) without storing it. */
    suspend fun read(uri: Uri): Pending = withContext(Dispatchers.IO) {
        val name = displayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "cells.csv"
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_BYTES) throw IOException("too big")
            }
            out.toByteArray()
        } ?: throw IOException("unreadable")
        val data = withContext(Dispatchers.Default) { CellFileParser.parse(bytes) }
        Pending(name, bytes, data, null)
    }

    /** Re-parses the pending file with [network] for rows that give none. */
    suspend fun withNetwork(pending: Pending, network: Operator?): Pending = withContext(Dispatchers.Default) {
        Pending(pending.name, pending.bytes, CellFileParser.parse(pending.bytes, network?.let(::networkOf)), network)
    }

    /** Stores the pending file, enabled. */
    suspend fun add(pending: Pending): Entry = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val id = "f" + System.currentTimeMillis()
        File(dir, id).writeBytes(pending.bytes)
        val entry = Entry(id, pending.name, pending.bytes.size.toLong(), System.currentTimeMillis(), true, pending.network, pending.data)
        list.update { it + entry }
        save()
        entry
    }

    fun remove(id: String) {
        list.update { entries -> entries.filterNot { it.id == id } }
        save()
        scope.launch(Dispatchers.IO) { File(dir, id).delete() }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        list.update { entries -> entries.map { if (it.id == id) Entry(it.id, it.name, it.bytes, it.addedAt, enabled, it.network, it.data) else it } }
        save()
    }

    fun setTechs(mask: Int) {
        techMask.value = mask
        prefs.edit().putInt("techs", mask).apply()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    companion object {
        /** Larger files are rejected; a country-wide plan is about 15 MB. */
        const val MAX_BYTES = 64 * 1024 * 1024

        /** Colour for sites of a network the app does not know. */
        const val OTHER_COLOR = 0xFF7A8794

        /** The networks the app knows by name (Ukraine's); null for any other. */
        fun operatorOf(mcc: Int, mnc: Int): Operator? = if (mcc != 255) null else when (mnc) {
            1 -> Operator.VODAFONE
            2, 3 -> Operator.KYIVSTAR
            6 -> Operator.LIFECELL
            else -> null
        }

        fun mncOf(operator: Operator): Int = when (operator) {
            Operator.KYIVSTAR -> 3
            Operator.VODAFONE -> 1
            Operator.LIFECELL -> 6
        }

        fun networkOf(operator: Operator) = CellFileParser.Network(255, mncOf(operator))

        /** Maps an operator column's value to a network: "Kyivstar", "Київстар", "MTS", … */
        fun operatorNamed(text: String): Operator? {
            val name = text.trim().lowercase().filter { it.isLetterOrDigit() }
            return when {
                name.startsWith("kyiv") || name.startsWith("київ") || name.startsWith("киев") || name == "ks" -> Operator.KYIVSTAR
                name.startsWith("voda") || name.startsWith("вода") || name == "mts" || name == "мтс" || name == "vf" -> Operator.VODAFONE
                name.startsWith("life") || name.startsWith("лайф") || name.startsWith("astelit") || name == "lc" -> Operator.LIFECELL
                else -> null
            }
        }

        /** A template cell file with one row per technology (docs/cell-file.md). */
        const val TEMPLATE = "# Efira cell file: one row a cell\n" +
            "tech;mcc;mnc;site;lat;lon;area;node;cell;code;channel;azimuth;name\n" +
            "GSM;001;01;SITE_0001;51.47790;-0.00150;1203;;12345;35;62;120;SITE_0001_G1\n" +
            "UMTS;001;01;SITE_0001;51.47790;-0.00150;1203;342;12345;210;10663;120;SITE_0001_U1\n" +
            "LTE;001;01;SITE_0001;51.47790;-0.00150;26768;113931;32;51;1500;120;SITE_0001_L18\n" +
            "NR;001;01;SITE_0001;51.47790;-0.00150;26768;113931;801;51;643296;120;SITE_0001_N35\n"
    }
}
