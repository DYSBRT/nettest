package com.efira.app.modem.asn1

/**
 * Receives a NAS message's fields as they are read, with their offsets (octets from the message start), for code that
 * edits them in place. Discriminators, types, IEIs and lengths are not reported: they are structure.
 */
internal interface NasTrace {
    /** An element's value. */
    fun element(name: String, at: Int, size: Int)

    /** A half-octet value: the [upper] nibble or the lower. */
    fun half(name: String, at: Int, upper: Boolean)

    /** The message was parsed up to [at]; the rest is unknown. */
    fun end(at: Int)

    /** Parsing finished normally; without this call it stopped at something that didn't fit the message. */
    fun done()

    /** The same for a message nested [by] octets into another. */
    fun shifted(by: Int): NasTrace = object : NasTrace {
        override fun element(name: String, at: Int, size: Int) = this@NasTrace.element(name, at + by, size)
        override fun half(name: String, at: Int, upper: Boolean) = this@NasTrace.half(name, at + by, upper)
        override fun end(at: Int) = this@NasTrace.end(at + by)
        override fun done() = this@NasTrace.done()
    }
}

/**
 * NAS message decoding: LTE (TS 24.301) fully by NasLte; 5G (TS 24.501) by NasNr, with informative messages decoded and
 * the rest as header plus bytes.
 */
object Nas {
    /** Decodes an LTE NAS message (NasLte); [uplink] where the log gives the direction. */
    fun lte(message: ByteArray, uplink: Boolean? = null): AsnNode? = NasLte.decode(message, uplink)

    /** Decodes a 5G NAS message (NasNr), or just its header and bytes where the content is not decoded. */
    fun nr(message: ByteArray): AsnNode? = NasNr.decode(message)
}
