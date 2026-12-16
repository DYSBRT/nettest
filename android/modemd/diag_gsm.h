/* 2G logs: GPRS/EDGE and GSM, each with the object it adds to a "stats" answer. Part of efira-diagd.c. */
#ifndef DIAG_GSM_H
#define DIAG_GSM_H

/* ── GPRS (EDGE) ──────────────────────────────────────────────────
 * Layouts from a Snapdragon 750G (X52) on EDGE under load:
 *   0x5231 GPRS Air Interface Summary (50 bytes): u32 frame number, u8 band, u8 DL timeslots (a count: 4 after a
 *     DL TBF on 0x0F), u8 UL timeslots, s16 RX power (dBm), u8 TX power (dBm) of 4 UL timeslots, u8 timing advance,
 *     then u32 counters: RLC blocks received, sent, resent; LLC PDUs sent, resent, received, received in error; user
 *     data octets down and up (after SNDCP decompression, so they grow faster than EDGE carries).
 *   0x5234 GPRS Power Control (11): u8 burst type, u8 TX timeslot, s16 TX power control level, u8 coding scheme
 *     (1–4 CS-1–4, 5/6 access bursts, 7–15 MCS-1–9; MCS-6 here as the network's PUAN commanded), ...
 *   0x522A GPRS MAC DL TBF Establishment (8): u8 TFI, u8 RLC mode, u8 timeslots (bit 0 = TS 7 … bit 7 = TS 0: an
 *     uplink on 0x03 sends on TS 6 and 7 per 0x5234), u8 EGPRS, u16 EGPRS window size, ...; 0x5228 UL (12): u8 cause,
 *     u8 access type, u8 radio priority, u8 peak throughput, u8 TFI, u8 RLC mode, u8 timeslots, u8 EGPRS, u16 window,
 *     ...; 0x522B / 0x5229 DL / UL TBF release (u8 TFI first).
 *   0x524D–0x5253 GPRS Receive Message Metrics ("GPRS L1 Message Metrics", 25 bytes), one per received block, each
 *     log one timeslot of the TBF: u32 FN, u8 TN, u8 channel (4 = PDCH/D), u8 coding scheme (as 0x5234), u16 DSP RX
 *     quality, u8 status (bit 2 header CRC, 3 and 4 the data parts' CRC, 7 the block's TFI is ours), u16 length, ...
 *     Our blocks received whole give the DL RLC rate (their RLC data octets) and the DL coding scheme (MCS-5, MCS-6,
 *     MCS-9 on Telekom.de EDGE, lengths 57, 75, 150).
 * Rates come from two 0x5231 a second apart, timed by their frame numbers (60/13 ms, wrapping at 2715648): user data
 * kbit/s each way, RLC data blocks per second each way (two per radio block from MCS-7 up), the resent share of RLC
 * blocks and LLC PDUs, and the share of LLC PDUs received in error. */
struct gprs_tbf { int on, tfi, ts, egprs, window; };
struct gprs_state {
    long at_ms;                         /* the last 0x5231 */
    uint32_t fn, ctr[9];
    int have, dl_ts, ul_ts, rx, tx, ta;
    double dl_kbps, ul_kbps, dl_blocks, ul_blocks, rlc_retx, llc_retx, llc_bler;   /* < 0: not known */
    int cs_count[16];                   /* UL coding schemes in the stats window */
    int dl_cs_count[16];                /* DL coding schemes of our blocks in the window */
    double dl_bytes; int dl_seen;       /* DL RLC data octets of our whole blocks in the window */
    int dl_cs; long dl_cs_ms;
    int cs; long cs_ms;                 /* the commonest of the last window that had any */
    struct gprs_tbf tbf[2];             /* [0] down, [1] up */
};
static struct gprs_state gprs_s[SIMS];
#define gp (gprs_s[sim])
#define GPRS_HOLD_MS 5000
#define GSM_FRAMES 2715648u

/* RLC data octets per block of a coding scheme (0x5234 numbering), TS 44.060 Table 10.2.1. */
static int rlc_octets(int cs) {
    static const int octets[16] = { 0, 20, 30, 36, 50, 0, 0, 22, 28, 37, 44, 56, 74, 56, 68, 74 };
    return cs >= 0 && cs < 16 ? octets[cs] : 0;
}

/* [part] as % of [part] + [rest]; < 0 when both are 0. */
static double gprs_share(uint32_t part, uint32_t rest) { return part + rest ? 100.0 * part / (part + rest) : -1; }

static void gprs_log(uint16_t code, const uint8_t *p, int n) {
    if (code == 0x5231 && n >= 50) {
        uint32_t fn = le32(p), c[9];
        for (int i = 0; i < 9; i++) c[i] = le32(p + 14 + 4 * i);
        gp.dl_ts = p[5];
        gp.ul_ts = p[6];
        gp.rx = (int16_t)le16(p + 7);
        gp.tx = 0;
        for (int i = 0; i < 4; i++) if (p[9 + i] > gp.tx) gp.tx = p[9 + i];
        gp.ta = p[13];
        gp.dl_kbps = gp.ul_kbps = gp.dl_blocks = gp.ul_blocks = gp.rlc_retx = gp.llc_retx = gp.llc_bler = -1;
        if (gp.have) {
            double ms = ((fn + GSM_FRAMES - gp.fn) % GSM_FRAMES) * 60.0 / 13.0;
            int back = 0;
            for (int i = 0; i < 9; i++) if (c[i] < gp.ctr[i]) back = 1;
            if (!back && ms >= 200 && ms <= 10000) {
                uint32_t d[9];
                for (int i = 0; i < 9; i++) d[i] = c[i] - gp.ctr[i];
                gp.dl_kbps = d[7] * 8.0 / ms;
                gp.ul_kbps = d[8] * 8.0 / ms;
                gp.dl_blocks = d[0] * 1000.0 / ms;
                gp.ul_blocks = d[1] * 1000.0 / ms;
                gp.rlc_retx = gprs_share(d[2], d[1]);
                gp.llc_retx = gprs_share(d[4], d[3]);
                gp.llc_bler = d[5] ? 100.0 * d[6] / d[5] : -1;
            }
        }
        memcpy(gp.ctr, c, sizeof c);
        gp.fn = fn;
        gp.have = 1;
        gp.at_ms = now_ms();
    } else if (code >= 0x524D && code <= 0x5253 && n == 25) {
        int cs = p[6], st = p[9];
        if (p[5] == 4 && (st & 0x80) && rlc_octets(cs)) {
            /* MCS-7…9 carry two RLC blocks, each with its own CRC; MCS-1…6 one (data CRC); CS-1…4 one (CRC). */
            int whole = cs >= 13 ? ((st >> 3) & 1) + ((st >> 4) & 1) : cs >= 7 ? (st >> 3) & 1 : (st >> 2) & 1;
            gp.dl_cs_count[cs]++;
            gp.dl_bytes += whole * rlc_octets(cs);
            gp.dl_seen = 1;
        }
    } else if (code == 0x5234 && n >= 11) {
        if (p[4] >= 1 && p[4] <= 15) gp.cs_count[p[4]]++;
    } else if (code == 0x522A && n >= 8) {
        gp.tbf[0] = (struct gprs_tbf){ 1, p[0], p[2], p[3], le16(p + 4) };
    } else if (code == 0x5228 && n >= 12) {
        gp.tbf[1] = (struct gprs_tbf){ 1, p[4], p[6], p[7], le16(p + 8) };
    } else if ((code == 0x522B || code == 0x5229) && n >= 1) {
        struct gprs_tbf *t = &gp.tbf[code == 0x5229];
        if (t->tfi == p[0]) t->on = 0;
    }
}

/* The "gprs" part of the stats, while 0x5231 logs arrive. */
static size_t gprs_put(char *out, size_t cap, long now, long ms) {
    size_t o = 0;
#define GPUT(...) do { int k = snprintf(out + o, o < cap ? cap - o : 0, __VA_ARGS__); if (k > 0) o += (size_t)k; } while (0)
    /* The UL coding scheme: the window's commonest, access bursts excluded. */
    int best = 0;
    for (int i = 1; i < 16; i++) if (i != 5 && i != 6 && gp.cs_count[i] > gp.cs_count[best]) best = i;
    if (best && gp.cs_count[best]) { gp.cs = best; gp.cs_ms = now; }
    memset(gp.cs_count, 0, sizeof gp.cs_count);
    int dl_best = 0;
    for (int i = 1; i < 16; i++) if (gp.dl_cs_count[i] > gp.dl_cs_count[dl_best]) dl_best = i;
    if (dl_best && gp.dl_cs_count[dl_best]) { gp.dl_cs = dl_best; gp.dl_cs_ms = now; }
    memset(gp.dl_cs_count, 0, sizeof gp.dl_cs_count);
    double dl_rlc = gp.dl_seen ? gp.dl_bytes * 8.0 / (ms > 0 ? ms : 1) : -1;
    gp.dl_bytes = 0;
    gp.dl_seen = 0;
    if (!gp.at_ms || now - gp.at_ms > GPRS_HOLD_MS) return 0;
    GPUT(",\"gprs\":{\"dl_ts\":%d,\"ul_ts\":%d,\"rx\":%d,\"tx\":%d,\"ta\":%d", gp.dl_ts, gp.ul_ts, gp.rx, gp.tx, gp.ta);
    const char *names[7] = { "dl_kbps", "ul_kbps", "dl_blocks", "ul_blocks", "rlc_retx", "llc_retx", "llc_bler" };
    double values[7] = { gp.dl_kbps, gp.ul_kbps, gp.dl_blocks, gp.ul_blocks, gp.rlc_retx, gp.llc_retx, gp.llc_bler };
    for (int i = 0; i < 7; i++) {
        if (values[i] >= 0) GPUT(",\"%s\":%.2f", names[i], values[i]);
        else GPUT(",\"%s\":null", names[i]);
    }
    if (gp.cs && now - gp.cs_ms <= GPRS_HOLD_MS) GPUT(",\"ul_cs\":%d", gp.cs);
    if (gp.dl_cs && now - gp.dl_cs_ms <= GPRS_HOLD_MS) GPUT(",\"dl_cs\":%d", gp.dl_cs);
    if (dl_rlc >= 0) GPUT(",\"dl_rlc_kbps\":%.2f", dl_rlc);
    for (int i = 0; i < 2; i++) {
        struct gprs_tbf *t = &gp.tbf[i];
        if (t->on) GPUT(",\"%s\":[%d,%d,%d,%d]", i ? "ul_tbf" : "dl_tbf", t->tfi, t->ts, t->egprs, t->window);
    }
    GPUT("}");
#undef GPUT
    return o;
}

/* ── GSM ──────────────────────────────────────────────────────────
 * Layouts from a Snapdragon 750G (X52) on Telekom.de GSM in a call (AMR-WB on TCH/F):
 *   0x506C GSM L1 Burst Metrics: u8 channel, 4 records of 23 bytes: u32 FN, u16 ARFCN|band, u32 RSSI, s16 RX power
 *     (1/16 dBm), s16 DC I, DC Q, frequency and timing offsets, u16 SNR estimate (linear, 1/256; saturates at
 *     32767 = 21.1 dB), s8 gain state; a record with RX power 0 is empty. C/I is the mean of the bursts'
 *     10 log10(SNR / 256), bursts with SNR 0 excluded: in a call the dedicated channel's bursts, otherwise the
 *     serving cell's CCCH, listed as timeslot 0.
 *   0x5135 GSM RR Channel Configuration: u8 dedicated channels, u8 DTX, u8 power level, u8 + u16 starting time, u8
 *     ciphering on, u8 algorithm (0 = A5/1), u8 channel mode after and before (TS 44.018 §10.5.2.6: 0x82 = speech
 *     version 5, FR AMR-WB), then the channel after: u8 type (0 TCH/F, 1 TCH/H, 2 SDCCH/4, 3 SDCCH/8), u8
 *     subchannel (0xFF none), u8 TN, u8 TSC, u8 hopping, u8 MAIO, u8 HSN, u8 frequencies, u16 each (ARFCN, low 12).
 *   0x5076 GSM L1 TxLev/Timing Advance, 4 bytes: u16 ARFCN|band, u8 TX power control level, u8 TA (a longer version
 *     has s16 RX power after the ARFCN).
 *   0x5139 GSM RR Radio Link Timeout: u8 current counter.
 *   0x513A GSM RR SACCH Measurement Report: u16 ARFCN|band, u8 RxLev full, sub (0–63), u8 RxQual full, sub (0–7), ...
 *   0x51FC GSM RR Cell Reselection Measurements ("GPRS GRR", 26 bytes plus 25 per neighbour): u16 BCCH ARFCN|band,
 *     u16 PBCCH, u8 priority, u8 RxLev average, s32 C1, C2, C31, C32, u8 timer, reselection, recent, u8 neighbours;
 *     a neighbour: u16 ARFCN|band, u16 PBCCH, u8 HCS priority, u8 RxLev, s32 C1, C2, C31, C32, 3 × u8.
 *     C1 = RxLev − RXLEV_ACCESS_MIN on Telekom.de, as in TS 45.008.
 *   0x5245–0x5249 GPRS burst metrics per timeslot (37 bytes): u8 version 4, u32 FN, u8 TN, u16 ARFCN|band, u32 RSSI,
 *     s16 RX power (1/16 dBm), DC I/Q, frequency and timing offsets, u8, u16 SNR (as 0x506C): rows for the TBF's own
 *     timeslots, beside the row C/I comes from. A PDCH off the BCCH carrier is silent while nobody is sent to: those
 *     bursts read about -105 dBm and SNR 0 dB and are excluded (only bursts within TS_QUIET_DB of the timeslot's
 *     strongest in the window count).
 *   0x5079 GSM L1 Enhanced Message Metrics (20 bytes): u32 FN, u8 channel (7 TCH FS, 10 HS, 11 AFS,
 *     12 AHS, 15–18 and 22–23 SID, 26 onset, 27 TCH WFS), u16 RX quality, u8 status (bit 0 BFI, 2 CRC, 3–4 SID, 5
 *     UFI), u16 length, u16 soft quality, u8 codec mode (0–7 AMR 4.75–12.2; 8 + i AMR-WB mode i: 10 = 12.65 here with
 *     CMI DL = 2 of set 0x07), u16 AMR status (bits 0–1 CMC DL, 2–3 CMR UL, 4–5 CMI DL, 6–7 CMI UL), u8 normalised
 *     C/I, u8 DL and UL active codec sets. Speech frames are sorted by quality: good, degraded (UFI), onset, bad
 *     (BFI), SID first, SID update, SID bad.
 * The dedicated channel is reported while SACCH reports or TxLev arrive (a call or an SDCCH), and DED_HOLD_MS after
 * the last. */
#define TS_BURSTS 256
#define TS_QUIET_DB 12
struct gsm_state {
    double snr_sum; int snr_n;          /* the stats window's bursts */
    double ci; long ci_ms;
    int ch_known, ch_type, ch_sub, ch_tn, ch_tsc, ch_hop, ch_maio, ch_hsn, ch_arfcn, ch_freqs;
    int cipher_on, cipher_alg, mode, power, dtx;
    int txlev, ta; long txlev_ms;
    int rlt; long rlt_ms;
    int rxlev_full, rxlev_sub, rxqual_full, rxqual_sub; long meas_ms;
    double rx_sum;                      /* 0x506C RX power of the window's bursts (dBm) */
    /* 0x51FC: [0] the serving cell, then up to 6 neighbours: ARFCN, RxLev average, C1, C2 */
    int resel_n, resel[7][4]; long resel_ms;
    int burst_arfcn; double row_rx;     /* 0x506C: the bursts' channel, and the level of the last window that had any */
    /* GPRS per timeslot (0x5245–0x5249), bursts in the window: ARFCN, RX power (1/16 dBm) and SNR of each */
    int ts_arfcn[8], ts_n[8]; int16_t ts_rx[8][TS_BURSTS]; uint16_t ts_snr[8][TS_BURSTS];
    /* 0x5079 speech frames in the window: DL codec modes, UL codec mode indications, quality */
    int sp_mode[32], sp_cmi_ul[4], sp_quality[8], sp_channel, sp_acs_dl, sp_acs_ul, sp_n;
    int sp_dl, sp_ul, sp_q, sp_ch; long sp_ms;
};
static struct gsm_state gsm_s[SIMS];
#define gs (gsm_s[sim])
#define DED_HOLD_MS 3000

/* A burst's SNR estimate in dB: the field is linear, in 1/256. */
static double burst_snr_db(unsigned raw) { return 10.0 * log10(raw / 256.0); }

static void gsm_log(uint16_t code, const uint8_t *p, int n) {
    long now = now_ms();
    if (code == 0x506C && n >= 1 + 23) {
        for (int i = 0; i < 4 && 1 + 23 * (i + 1) <= n; i++) {
            const uint8_t *r = p + 1 + 23 * i;
            unsigned snr = le16(r + 20);
            if ((int16_t)le16(r + 10) == 0 || snr == 0) continue;
            gs.snr_sum += burst_snr_db(snr);
            gs.rx_sum += (int16_t)le16(r + 10) / 16.0;
            gs.snr_n++;
            gs.burst_arfcn = le16(r + 4) & 0x0FFF;
        }
    } else if (code == 0x5135 && n >= 18) {
        gs.dtx = p[1];
        gs.power = p[2];
        gs.cipher_on = p[6];
        gs.cipher_alg = p[7];
        gs.mode = p[8];
        gs.ch_type = p[10];
        gs.ch_sub = p[11];
        gs.ch_tn = p[12];
        gs.ch_tsc = p[13];
        gs.ch_hop = p[14];
        gs.ch_maio = p[15];
        gs.ch_hsn = p[16];
        gs.ch_freqs = p[17];
        gs.ch_arfcn = n >= 20 && p[17] ? (le16(p + 18) & 0x0FFF) : -1;
        gs.ch_known = 1;
    } else if (code == 0x5076 && n >= 4) {
        gs.txlev = p[n >= 7 ? 4 : 2];
        gs.ta = p[n >= 7 ? 5 : 3];
        gs.txlev_ms = now;
    } else if (code == 0x5139 && n >= 1) {
        gs.rlt = p[0];
        gs.rlt_ms = now;
    } else if (code == 0x51FC && n >= 26 && (n - 26) % 25 == 0) {
        int count = p[25], room = (n - 26) / 25;
        if (count > room) count = room;
        if (count > 6) count = 6;
        gs.resel[0][0] = le16(p) & 0x0FFF;
        gs.resel[0][1] = p[5];
        gs.resel[0][2] = (int32_t)le32(p + 6);
        gs.resel[0][3] = (int32_t)le32(p + 10);
        for (int i = 0; i < count; i++) {
            const uint8_t *r = p + 26 + 25 * i;
            gs.resel[i + 1][0] = le16(r) & 0x0FFF;
            gs.resel[i + 1][1] = r[5];
            gs.resel[i + 1][2] = (int32_t)le32(r + 6);
            gs.resel[i + 1][3] = (int32_t)le32(r + 10);
        }
        gs.resel_n = count + 1;
        gs.resel_ms = now;
    } else if (code >= 0x5245 && code <= 0x5249 && n == 37 && p[0] == 4) {
        int tn = p[5] & 7;
        gs.ts_arfcn[tn] = le16(p + 6) & 0x0FFF;
        if (gs.ts_n[tn] < TS_BURSTS) {
            gs.ts_rx[tn][gs.ts_n[tn]] = (int16_t)le16(p + 12);
            gs.ts_snr[tn][gs.ts_n[tn]] = (uint16_t)le16(p + 23);
            gs.ts_n[tn]++;
        }
    } else if (code == 0x5079 && n >= 18) {
        int ch = p[4], st = p[7], mode = p[12], amr = le16(p + 13);
        int speech = ch == 7 || ch == 10 || ch == 11 || ch == 12 || ch == 27;
        int sid_first = ch == 15 || ch == 17 || ch == 22, sid_update = ch == 16 || ch == 18 || ch == 23;
        if (!speech && !sid_first && !sid_update && ch != 26) return;
        int q = ch == 26 ? 2 : sid_first ? ((st & 1) ? 6 : 4) : sid_update ? ((st & 1) ? 6 : 5)
              : (st & 1) ? 3 : (st & 0x20) ? 1 : 0;
        gs.sp_quality[q]++;
        if (speech) {
            gs.sp_channel = ch;
            if (mode < 32) gs.sp_mode[mode]++;
            if (amr != 0xFFFF) gs.sp_cmi_ul[(amr >> 6) & 3]++;
            if (p[16] != 0xFF) gs.sp_acs_dl = p[16];
            if (p[17] != 0xFF) gs.sp_acs_ul = p[17];
        }
        gs.sp_n++;
    } else if (code == 0x513A && n >= 6) {
        gs.rxlev_full = p[2];
        gs.rxlev_sub = p[3];
        gs.rxqual_full = p[4];
        gs.rxqual_sub = p[5];
        gs.meas_ms = now;
    }
}

/* The "gsm" part of the stats: C/I over the window's bursts (held briefly), reselection values, the timeslots
 * received on and, while there is one, the dedicated channel. */
static size_t gsm_put(char *out, size_t cap, long now) {
    size_t o = 0;
#define SPUT(...) do { int k = snprintf(out + o, o < cap ? cap - o : 0, __VA_ARGS__); if (k > 0) o += (size_t)k; } while (0)
    long last = gs.meas_ms > gs.txlev_ms ? gs.meas_ms : gs.txlev_ms;
    int ded = last && now - last <= DED_HOLD_MS;
    double rx = gs.snr_n ? gs.rx_sum / gs.snr_n : 0;
    int bursts = gs.snr_n;
    if (gs.snr_n) { gs.ci = gs.snr_sum / gs.snr_n; gs.row_rx = rx; gs.ci_ms = now; }
    gs.snr_sum = gs.rx_sum = 0;
    gs.snr_n = 0;
    /* In a call the channel's bursts, otherwise the serving cell's CCCH (in idle a paging block every 0.5–2 s, so it
     * is held over windows without one). */
    int ci = gs.ci_ms && now - gs.ci_ms <= DED_HOLD_MS;
    /* The window's commonest speech-frame DL mode, UL mode indication and quality, held briefly. */
    if (gs.sp_n) {
        int m = -1, u = -1, q = -1;
        for (int i = 0; i < 32; i++) if (gs.sp_mode[i] && (m < 0 || gs.sp_mode[i] > gs.sp_mode[m])) m = i;
        for (int i = 0; i < 4; i++) if (gs.sp_cmi_ul[i] && (u < 0 || gs.sp_cmi_ul[i] > gs.sp_cmi_ul[u])) u = i;
        for (int i = 0; i < 8; i++) if (gs.sp_quality[i] && (q < 0 || gs.sp_quality[i] > gs.sp_quality[q])) q = i;
        gs.sp_dl = m; gs.sp_ul = u; gs.sp_q = q; gs.sp_ch = gs.sp_channel; gs.sp_ms = now;
    }
    memset(gs.sp_mode, 0, sizeof gs.sp_mode);
    memset(gs.sp_cmi_ul, 0, sizeof gs.sp_cmi_ul);
    memset(gs.sp_quality, 0, sizeof gs.sp_quality);
    gs.sp_n = 0;
    int speech = gs.sp_ms && now - gs.sp_ms <= DED_HOLD_MS;
    int resel = gs.resel_n && now - gs.resel_ms <= 10000;
    int tss = 0;
    for (int i = 0; i < 8; i++) if (gs.ts_n[i]) tss++;
    int call_row = ded && bursts && gs.ch_known && gs.ch_type <= 1;
    /* Outside a call: the channel C/I comes from, at timeslot 0 (the CCCH's), or at the dedicated channel's timeslot
     * on an SDCCH. */
    int ci_row = !call_row && ci && gs.burst_arfcn;
    if (!ci && !ded && !speech && !resel && !tss && !call_row) return 0;
    SPUT(",\"gsm\":{\"v\":1");
    if (ci) SPUT(",\"ci\":%.1f", gs.ci);
    if (resel) {
        SPUT(",\"resel\":[");
        for (int i = 0; i < gs.resel_n; i++) SPUT("%s[%d,%d,%d,%d]", i ? "," : "", gs.resel[i][0], gs.resel[i][1], gs.resel[i][2], gs.resel[i][3]);
        SPUT("]");
    }
    /* One row per timeslot: [ARFCN, TN, RX power dBm, C/I dB]. */
    if (tss || call_row || ci_row) {
        SPUT(",\"chans\":[");
        int first = 1;
        if (call_row) { SPUT("[%d,%d,%.1f,%.1f]", gs.ch_arfcn, gs.ch_tn, rx, gs.ci); first = 0; }
        else {
            if (ci_row) { SPUT("[%d,%d,%.1f,%.1f]", gs.burst_arfcn, ded && gs.ch_known ? gs.ch_tn : 0, gs.row_rx, gs.ci); first = 0; }
            for (int i = 0; i < 8; i++) {
                if (!gs.ts_n[i]) continue;
                /* Bursts the cell actually sent on this timeslot: within TS_QUIET_DB of its strongest. */
                int top = -32768, used = 0, heard = 0;
                double level = 0, quality = 0;
                for (int k = 0; k < gs.ts_n[i]; k++) if (gs.ts_rx[i][k] > top) top = gs.ts_rx[i][k];
                for (int k = 0; k < gs.ts_n[i]; k++) {
                    if (gs.ts_rx[i][k] < top - TS_QUIET_DB * 16) continue;
                    level += gs.ts_rx[i][k] / 16.0;
                    used++;
                    if (gs.ts_snr[i][k]) { quality += burst_snr_db(gs.ts_snr[i][k]); heard++; }
                }
                SPUT("%s[%d,%d,%.1f,", first ? "" : ",", gs.ts_arfcn[i], i, level / used);
                if (heard) SPUT("%.1f]", quality / heard); else SPUT("null]");
                first = 0;
            }
        }
        SPUT("]");
    }
    memset(gs.ts_n, 0, sizeof gs.ts_n);
    if (speech) SPUT(",\"speech\":{\"ch\":%d,\"dl\":%d,\"ul\":%d,\"acs\":[%d,%d],\"q\":%d}", gs.sp_ch, gs.sp_dl, gs.sp_ul, gs.sp_acs_dl, gs.sp_acs_ul, gs.sp_q);
    if (ded) {
        SPUT(",\"ded\":{");
        if (gs.ch_known)
            SPUT("\"type\":%d,\"sub\":%d,\"tn\":%d,\"tsc\":%d,\"hop\":%d,\"maio\":%d,\"hsn\":%d,\"arfcn\":%d,\"freqs\":%d,"
                 "\"cipher\":%d,\"mode\":%d,\"dtx\":%d,",
                 gs.ch_type, gs.ch_sub == 0xFF ? -1 : gs.ch_sub, gs.ch_tn, gs.ch_tsc, gs.ch_hop, gs.ch_maio, gs.ch_hsn,
                 gs.ch_arfcn, gs.ch_freqs, gs.cipher_on ? gs.cipher_alg : -1, gs.mode, gs.dtx);
        if (gs.txlev_ms && now - gs.txlev_ms <= DED_HOLD_MS) SPUT("\"txlev\":%d,\"ta\":%d,", gs.txlev, gs.ta);
        if (gs.rlt_ms && now - gs.rlt_ms <= DED_HOLD_MS) SPUT("\"rlt\":%d,", gs.rlt);
        if (gs.meas_ms && now - gs.meas_ms <= DED_HOLD_MS)
            SPUT("\"rxlev\":[%d,%d],\"rxqual\":[%d,%d],", gs.rxlev_full, gs.rxlev_sub, gs.rxqual_full, gs.rxqual_sub);
        if (out[o - 1] == ',') o--;
        SPUT("}");
    }
    SPUT("}");
#undef SPUT
    return o;
}

#endif
