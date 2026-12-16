package com.efira.app.modem.asn1

/**
 * System information reassembled from segments spread over several messages (BroadcastJoiner). Attached to the
 * message with the last segment; MessageDecoder decodes it in place there.
 */
class JoinedBlock(
    /** 3G: the block's SIB-Type ("systemInformationBlockType5"); 2G: the broadcast channel ("BCCH", "PBCCH"). */
    val type: String,
    /** 3G: the block's bits, last octet zero-padded; 2G: the message, with the RR discriminator restored on BCCH. */
    val bytes: ByteArray,
    /** Number of messages it was split over. */
    val pieces: Int,
)
