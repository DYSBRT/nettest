package com.efira.app.core

/** The operators the app knows by name, each with its colour. */
enum class Operator(val key: String, val kind: String, val title: String, val color: Long, val idDigit: Int) {
    KYIVSTAR("kyivstar", "kyivstar-lte", "Kyivstar", 0xFF1E7FB9, 1),
    VODAFONE("vodafone", "vodafone-lte", "Vodafone", 0xFFD32D1F, 2),
    LIFECELL("lifecell", "lifecell-lte", "lifecell", 0xFFD9B000, 3);

    val colorHex: String get() = "#%06X".format(color and 0xFFFFFF)

    companion object {
        fun ofKind(kind: String?): Operator? = entries.firstOrNull { it.kind == kind }
        fun ofKey(key: String?): Operator? = entries.firstOrNull { it.key == key }
    }
}

/** LTE and NR bands with their colours. */
object Bands {
    /** By band number: the order a station's bands are listed in. */
    val LTE = listOf("B1", "B3", "B7", "B8", "B28", "B38", "B40")
    val NR = listOf("N78", "N38")

    private val COLORS = mapOf(
        "B40" to 0xFF1C3F95, "B38" to 0xFF4C1699, "B7" to 0xFFF59623, "B3" to 0xFF1F9D55, "B1" to 0xFFF0578F, "B28" to 0xFF825931, "B8" to 0xFF606060,
        "N78" to 0xFF10BCAB, "N41" to 0xFF7C3AED, "N38" to 0xFFC026D3, "N1" to 0xFFDB2777,
    )
    private val FREQUENCY = mapOf(
        "B28" to "700", "B8" to "900", "B3" to "1800", "B1" to "2100", "B7" to "2600", "B38" to "2600 TDD", "B40" to "2300 TDD",
        "N78" to "3500", "N38" to "2600", "N41" to "2500", "N1" to "2100",
    )

    fun normalize(raw: String): String = raw.trim().replace("+", "").uppercase()
    fun color(band: String): Long = COLORS[normalize(band)] ?: 0xFF81878A
    fun frequency(band: String): String? = FREQUENCY[normalize(band)]

    /** By band number, LTE before NR: B1, B3, B7, B8, B40, then n78. */
    fun order(band: String): Int {
        val key = normalize(band)
        val number = key.drop(1).toIntOrNull() ?: return 10_000
        return if (key.startsWith("N")) 1_000 + number else number
    }
}
