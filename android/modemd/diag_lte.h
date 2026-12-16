/* LTE log decoders. Each reader gets a log's payload (after its 12-byte header) for the SIM selected in diag_model.h,
 * with `lock` held; an unknown version or length changes nothing. Part of efira-diagd.c. */
#ifndef DIAG_LTE_H
#define DIAG_LTE_H

/* ── B173: downlink transport blocks ───────────────────────────────────────────────────────────────────────── */

/* Index of a bits-per-symbol value among QPSK … 1024QAM; -1 for anything else. */
static int dl_mod_index(unsigned bits_per_symbol) {
    return bits_per_symbol >= 2 && bits_per_symbol <= 10 && !(bits_per_symbol & 1) ? (int)bits_per_symbol / 2 - 1 : -1;
}

/* Adds a block addressed to the phone to its carrier's window. `mod` is its modulation's index among QPSK … 1024QAM,
 * -1 when the log names none. A retransmission mostly carries an MCS index that only names the modulation (29 to 31,
 * and 28 with QPSK on the 256QAM table): such a block counts for throughput and errors, not for the MCS mean. */
static void lte_dl_block(struct lte_win *w, int codeword, int passed, int bytes, int rbs, int mcs, int mod) {
    w->blocks++;
    if (passed) w->bytes_passed += bytes;
    else w->failed++;
    w->cw[codeword].bytes += bytes;
    mean_add(&w->rbs, rbs);
    mean_add(&w->mcs_all, mcs);
    if (mcs < 28 || (mcs == 28 && mod != 0)) mean_add(&w->cw[codeword].mcs, mcs);
    if (mod >= 0) w->cw[codeword].mod[mod]++;
}

/* Versions 3 and 4: first carrier only, record length depending on the block count. A record is a six-byte header plus
 * six bytes per block; version 4 adds two bytes, and twelve per block short of two. Blocks name no modulation, and
 * version 3 has the resource blocks once per record. */
static void b173_early(const uint8_t *p, int n) {
    struct lte_win *w = &S->lte[0].win;
    struct rest log = { p + 4, n - 4 };
    for (int left = p[1]; left > 0 && log.n >= 6; left--) {
        int blocks = log.p[4], size = 6 + 6 * blocks, own = 0;
        if (blocks > 4) return;
        if (p[0] == 4) size += 2 + (blocks < 2 ? 12 * (2 - blocks) : 0);
        const uint8_t *rec = take(&log, size);
        if (!rec) return;
        for (const uint8_t *tb = rec + 6; tb < rec + 6 + 6 * (blocks < 2 ? blocks : 2); tb += 6) {
            if ((tb[1] & 15) > 1) continue;
            lte_dl_block(w, tb[1] >> 4 & 1, tb[0] >> 7, le16(tb + 2) & 0x3FFF, p[0] == 3 ? rec[2] : tb[5], tb[4], -1);
            own = 1;
        }
        if (own) mean_add(&w->layers, rec[3]);
    }
}

/* Table versions: fixed-size records with room for two blocks. Only blocks for the phone's own identity count (RNTI
 * kinds 0 and 1). The codeword is the bit after the RNTI kind: a lone block at rank 2 keeps its own, whatever its
 * slot in the record. */
static void b173_records(const int32_t *L, const uint8_t *p, int n) {
    int records = whole(n - L[B173_FIRST], (int)f_get(p, L[B173_RECORDS]), L[B173_SIZE]);
    for (const uint8_t *rec = p + L[B173_FIRST]; records-- > 0; rec += L[B173_SIZE]) {
        unsigned carrier = f_get(rec, L[B173_CARRIER]), blocks = f_get(rec, L[B173_BLOCKS]);
        if (carrier >= SLOTS) continue;
        struct lte_win *w = &S->lte[carrier].win;
        int own = 0;
        for (unsigned t = 0; t < 2 && t < blocks; t++) {
            const uint8_t *tb = rec + L[B173_TB_FIRST] + t * L[B173_TB_SIZE];
            if (f_get(tb, L[B173_RNTI]) > 1) continue;
            lte_dl_block(w, (int)bits(tb, f_end(L[B173_RNTI]), 1), (int)f_get(tb, L[B173_PASS]), (int)f_get(tb, L[B173_BYTES]),
                         (int)f_get(tb, L[B173_RBS]), (int)f_get(tb, L[B173_MCS]), dl_mod_index(f_get(tb, L[B173_MOD])));
            own = 1;
        }
        if (own) mean_add(&w->layers, f_get(rec, L[B173_LAYERS]));
    }
}

/* LTE PDSCH Stat Indication. */
static void b173(const uint8_t *p, int n) {
    const int32_t *L = n < 4 ? NULL : LAYOUT(B173, p[0]);
    if (L) b173_records(L, p, n);
    else if (n >= 4 && (p[0] == 3 || p[0] == 4)) b173_early(p, n);
}

/* ── B139, B16E, B16D: the uplink ──────────────────────────────────────────────────────────────────────────── */

/* Record count of a log that is exactly a header plus fixed-size records; -1 for any other length (the log is then
 * skipped). */
static int exact_records(const uint8_t *p, int n, int32_t count, int first, int size) {
    int records = (int)f_get(p, count);
    return first + records * size == n ? records : -1;
}

/* LTE LL1 PUSCH Tx Report: every block sent counts, retransmissions too, since they are traffic on the air. The carrier
 * is the one the other logs name (dl_carrier) where the version has it: its own index counts uplink carriers only. */
static void b139(const uint8_t *p, int n) {
    const int32_t *L = n < 1 ? NULL : LAYOUT(B139, p[0]);
    if (!L || !f_within(L[B139_RECORDS], n)) return;
    int records = exact_records(p, n, L[B139_RECORDS], L[B139_FIRST], L[B139_SIZE]);
    for (const uint8_t *rec = p + L[B139_FIRST]; records-- > 0; rec += L[B139_SIZE]) {
        unsigned carrier = f_get(rec, L[f_has(L[B139_DL_CARRIER]) ? B139_DL_CARRIER : B139_CARRIER]);
        unsigned mod = f_has(L[B139_MOD]) ? f_get(rec, L[B139_MOD]) : UL_MODS;
        if (carrier >= SLOTS || f_get(rec, L[B139_DROPPED])) continue;
        struct lte_win *w = &S->lte[carrier].win;
        w->ul_blocks++;
        w->ul_bytes += f_get(rec, L[B139_BYTES]);
        /* Versions with the carrier in two bits at 16 have the hopping flag in the same word, at 21. */
        if (L[B139_CARRIER] == FLD(16, 2)) S->lte[carrier].hop = (struct stamped){ now_ms(), (int)bits(rec, 21, 2) };
        if (!f_has(L[B139_RBS])) continue;
        mean_add(&w->ul_rbs, f_get(rec, L[B139_RBS]));
        if (mod < UL_MODS) w->ul_mod[mod]++;
    }
}

/* LTE PUSCH Power Control: each record's transmit power, in whole dBm. */
static void b16e(const uint8_t *p, int n) {
    const int32_t *L = n < 4 ? NULL : LAYOUT(B16E, p[0]);
    if (!L) return;
    int records = exact_records(p, n, L[B16E_RECORDS], L[B16E_FIRST], L[B16E_SIZE]);
    for (const uint8_t *rec = p + L[B16E_FIRST]; records-- > 0; rec += L[B16E_SIZE]) {
        unsigned carrier = f_get(rec, L[B16E_CARRIER]);
        if (carrier < SLOTS) mean_add(&S->lte[carrier].win.pusch_power, f_sget(rec, L[B16E_POWER]));
    }
}

/* The next B16D record, and how many bytes longer than usual it is (a flag within its first eight bytes marks a longer
 * record). NULL when it is truncated. */
static const uint8_t *b16d_next(const int32_t *L, struct rest *log, int *longer) {
    if (log->n < 8) return take(log, 8);
    *longer = f_get(log->p, L[B16D_CA]) ? L[B16D_CA_SIZE] : 0;
    return take(log, L[B16D_SIZE] + *longer);
}

/* Adds a B16D record to its carrier's window: a PUSCH (its MCS, and whether it is a retransmission; their share is the
 * UL BLER) or a PUCCH (its power). In a longer record, fields after the flag are shifted by the extra length. */
static void b16d_record(const int32_t *L, const uint8_t *rec, int longer) {
    int pusch = (int)f_get(rec, L[B16D_PUSCH]);
    unsigned carrier = f_get(rec, L[pusch ? B16D_CARRIER : B16D_PUCCH_CARRIER]);
    if (carrier >= SLOTS) return;
    struct lte_carrier *c = &S->lte[carrier];
    if (!pusch) {
        mean_add(&c->win.pucch_power, f_sget(rec, f_moved(L[B16D_PUCCH_POWER], 8 * longer)));
        return;
    }
    unsigned mcs = f_get(rec, f_moved(L[B16D_MCS], 8 * longer));
    if (f_has(L[B16D_ANTENNAS])) c->ul_antennas = (struct stamped){ now_ms(), (int)f_get(rec, L[B16D_ANTENNAS]) };
    c->win.pusch++;
    if (f_get(rec, f_moved(L[B16D_RETX], 8 * longer))) c->win.pusch_repeats++;
    if (mcs <= 28) mean_add(&c->win.ul_mcs, mcs);       /* 29-31 only name a retransmission's redundancy version */
}

/* LTE GM TX Report. Read in two passes: a log that does not end exactly with its last record is ignored entirely, so
 * the first pass only checks that. */
static void b16d(const uint8_t *p, int n) {
    const int32_t *L = n < 4 ? NULL : LAYOUT(B16D, p[0]);
    if (!L) return;
    struct rest log = { p, n };
    int count = (int)f_get(p, L[B16D_RECORDS]), longer = 0;
    take(&log, L[B16D_FIRST]);
    const struct rest records = log;
    for (int left = count; left > 0; left--) b16d_next(L, &log, &longer);
    if (log.n != 0) return;
    for (log = records; count > 0; count--) {
        const uint8_t *rec = b16d_next(L, &log, &longer);
        b16d_record(L, rec, longer);
    }
}

/* ── B126: how the downlink is sent ────────────────────────────────────────────────────────────────────────── */

/* LTE PDSCH Demapper Configuration: one carrier per log; rank and transmission scheme of each record for the phone,
 * antennas of the last. A transmit antenna code of 3 is unknown and keeps the previous count. */
static void b126(const uint8_t *p, int n) {
    const int32_t *L = n < 8 ? NULL : LAYOUT(B126, p[0]);
    unsigned carrier = L ? f_get(p, L[B126_CARRIER]) : SLOTS;
    if (carrier >= SLOTS) return;
    struct lte_win *w = &S->lte[carrier].win;
    int records = whole(n - L[B126_FIRST], f_has(L[B126_RECORDS]) ? (int)f_get(p, L[B126_RECORDS]) : 1, L[B126_SIZE]);
    for (const uint8_t *rec = p + L[B126_FIRST]; records-- > 0; rec += L[B126_SIZE]) {
        if (f_get(rec, L[B126_RNTI]) > 1) continue;
        unsigned tx = f_get(rec, L[B126_TX]) & 3;
        w->demaps++;
        w->rank[f_get(rec, L[B126_RANK]) & 3]++;
        w->scheme[f_get(rec, L[B126_SCHEME]) & 15]++;
        if (tx < 3) w->tx = 1 << tx;
        w->rx = (int)(f_get(rec, L[B126_RX]) & 3) + 1;
    }
}

/* ── B14D, B14E, B115: channel state reports and the cyclic prefix ───────────────────────────────────────────
 * Seen on a Snapdragon 750G (X52): B14D version 162, B14E version 163, B115 version 122 (128 from an X105, below).
 * Versions 162-165 of the periodic log and 162-164 of the aperiodic one keep every field used here at the same bits;
 * other versions are skipped. */

/* A codeword's CQI into its window: 1 to 15 into the mean, 0 counted apart; -1 (none) changes nothing. */
static void csf_cqi(struct lte_win *w, int codeword, int cqi) {
    if (cqi > 0) mean_add(&w->cqi[codeword], cqi);
    else if (cqi == 0) w->cqi_out[codeword]++;
}

/* Adds a carrier's report to its window and keeps it as the carrier's last report. */
static void csf_report(int carrier, struct csf r) {
    if (carrier < 0 || carrier >= SLOTS) return;
    struct lte_carrier *c = &S->lte[carrier];
    if (!c->csf_at) c->csf = (struct csf){ { -1, -1 }, -1, -1 };
    c->csf_at = now_ms();
    if (r.cqi[0] >= 0) {
        csf_cqi(&c->win, 0, r.cqi[0]);
        c->csf.cqi[0] = r.cqi[0];
        c->csf.cqi[1] = r.cqi[1];
    }
    csf_cqi(&c->win, 1, r.cqi[1]);
    if (r.pmi >= 0) {
        c->win.has_pmi = 1;
        c->win.pmi = c->csf.pmi = r.pmi;
    }
    if (r.ri >= 0) {
        c->win.has_ri = 1;
        c->win.ri = c->csf.ri = r.ri;
    }
}

static void scell_csf(int carrier, int index);

/* Both CSF logs give a report's carrier at bit 22, and in version 142 and 161 to `newest` the SCell's RRC index too,
 * at bit 26: the two numbers form a pairing (see scell_of()). */
static void csf_numbers(const uint8_t *p, int n, int newest) {
    if (n >= 4 && (p[0] == 142 || (p[0] >= 161 && p[0] <= newest))) scell_csf((int)bits(p, 22, 4), (int)bits(p, 26, 5));
}

/* LTE LL1 PUCCH CSF: periodic reports. Type 3 carries the rank, types 2 and 4 the wideband CQI (2 with the precoding
 * matrix); subband reports (type 1) are not counted. A second-codeword CQI of 0 means there is none. */
static void b14d(const uint8_t *p, int n) {
    csf_numbers(p, n, 165);
    if (n < 16 || p[0] < 162 || p[0] > 165) return;
    int carrier = (int)bits(p, 22, 4), type = (int)bits(p, 34, 4), second = (int)bits(p, 56, 4);
    if (type == 3) csf_report(carrier, (struct csf){ { -1, -1 }, -1, (int)bits(p, 88, 2) + 1 });
    if (type == 2 || type == 4)
        csf_report(carrier, (struct csf){ { (int)bits(p, 52, 4), second ? second : -1 }, type == 2 ? (int)bits(p, 60, 4) : -1, -1 });
}

/* LTE LL1 PUSCH CSF: reports the cell requests with a grant. Each carries the rank; a single wideband precoding matrix
 * only in modes 2-2 and 3-1 (codes 2 and 4). */
static void b14e(const uint8_t *p, int n) {
    csf_numbers(p, n, 164);
    if (n < 12 || p[0] < 162 || p[0] > 164) return;
    int mode = (int)bits(p, 32, 3), rank = (int)bits(p, 36, 2) + 1;
    struct csf r = { { (int)bits(p, 47, 4), rank >= 2 ? (int)bits(p, 51, 4) : -1 }, mode == 2 || mode == 4 ? (int)bits(p, 64, 4) : -1, rank };
    csf_report((int)bits(p, 22, 4), r);
}

/* A cell an SSS search found on [channel]: its 9-bit identity at bit 16 of the entry, the cyclic prefix it was found
 * with in the next bit. */
static void b115_found(uint32_t channel, const uint8_t *found) {
    struct cell cell = { channel, (int)bits(found, 16, 9) };
    struct cp_cell *c = PLACE_FOR(S->cp, cell);
    if (!c->seen.at || !same_cell(c->seen.cell, cell)) *c = (struct cp_cell){ .seen = { .cell = cell } };
    c->seen.at = now_ms();
    if (bits(found, 25, 1)) c->extended++;
    else c->normal++;
}

/* LTE LL1 SSS results: cells a search found on a channel, each with its cyclic prefix. Version 122: channel as u32 at
 * 4, sixteen-byte entries from 8 to the end. Version 128 (seen on an X105): entry count in the
 * top four bits of byte 1, channel in 18 bits from bit 46, twenty-byte entries from 28, four bytes after the last. */
static void b115(const uint8_t *p, int n) {
    if (n >= 24 && p[0] == 122) {
        const uint32_t channel = le32(p + 4);
        for (const uint8_t *found = p + 8; found + 16 <= p + n; found += 16) b115_found(channel, found);
    } else if (n >= 28 && p[0] == 128) {
        const uint32_t channel = (uint32_t)bits(p, 46, 18);
        for (int k = 0, count = p[1] >> 4; k < count && 28 + 20 * (k + 1) <= n; k++) b115_found(channel, p + 28 + 20 * k);
    }
}

/* LTE ML1 GM Common Configuration ("LTE Grant Manager Common Configuration"): the uplink the cell configured, logged
 * at each connection setup. Version (u8), three bytes, then parts each preceded by a presence bit: the uplink
 * frequency (its own bit, then the EARFCN in 16 bits; the width in RBs, 7; its own bit, then the additional spectrum
 * emission, 5), PUCCH (23 bits), power control (38), SRS (its on bit, then 9), the cyclic prefix (1: extended),
 * PUSCH. Version 40, checked on an X52; other versions lay out their parts differently and are skipped. */
#define B164_VERSION 40
static void b164(const uint8_t *p, int n) {
    if (n < 5 || p[0] != B164_VERSION) return;
    const int end = n * 8;
    int at = 32;
/* A part after its presence bit: skipped when present. */
#define B164_PART(width) do { if (at >= end) return; if (bits(p, at++, 1)) at += (width); } while (0)
    if (at >= end) return;
    if (bits(p, at++, 1)) {           /* the uplink frequency */
        B164_PART(16);
        at += 7;
        B164_PART(5);
    }
    B164_PART(23);                    /* PUCCH */
    B164_PART(38);                    /* power control */
    if (at >= end) return;
    if (bits(p, at++, 1)) B164_PART(9);   /* SRS: on bit, then its setup */
#undef B164_PART
    if (at + 2 > end || !bits(p, at, 1)) return;
    S->ul_cp = (struct ul_cp){ .known = 1, .extended = (int)bits(p, at + 1, 1) };
}

/* ── B184: the carrier list ────────────────────────────────────────────────────────────────────────────────── */

/* A carrier as B184 writes it (channel, identity, band, bandwidth), located by the four given table columns: the
 * PCell's or an SCell's. */
static struct ca_cell b184_carrier(const int32_t *columns, const uint8_t *block, int state) {
    return (struct ca_cell){
        .known = 1,
        .cell = { f_get(block, columns[0]), (int)f_get(block, columns[1]) },
        .band = (int)f_get(block, columns[2]),
        .bw_raw = f_has(columns[3]) ? (int)f_get(block, columns[3]) : -1,
        .state = state,
    };
}
_Static_assert(B184_P_PCI == B184_P_EARFCN + 1 && B184_P_BAND == B184_P_EARFCN + 2 && B184_P_BW == B184_P_EARFCN + 3 &&
               B184_S_PCI == B184_S_EARFCN + 1 && B184_S_BAND == B184_S_EARFCN + 2 && B184_S_BW == B184_S_EARFCN + 3,
               "b184_carrier() reads a carrier's four columns in this order");

/* LTE CA Metrics: the PCell and SCells with their states; each log replaces the SIM's whole list. An SCell goes under
 * its own carrier number where the version has one (while two SCells swap, a lone one can be listed first as carrier
 * 2), else under its list position. */
static void b184(const uint8_t *p, int n) {
    const int32_t *L = n < 2 ? NULL : LAYOUT(B184, p[0]);
    if (!L || L[B184_FIRST] > n || !f_within(L[B184_SCELLS], n)) return;
    int scells = (int)f_get(p, L[B184_SCELLS]), size = L[B184_SIZE];
    /* An SCell entry with counters after its cell (v50, v51) is 88 bytes on an SDX55, which pads before the 64-bit
     * counters, and 84 on an X85, which doesn't. The fields read are in the first 12 bytes of either, so the entry
     * size comes from the log's length where the table's does not fit it. */
    if (size > 12 && scells > 0 && L[B184_FIRST] + scells * size != n && (n - L[B184_FIRST]) % scells == 0
        && (n - L[B184_FIRST]) / scells >= 12)
        size = (n - L[B184_FIRST]) / scells;
    if (scells > 32 || L[B184_FIRST] + scells * size > n) return;
    for (int column = B184_P_EARFCN; column <= B184_P_BW; column++)
        if (!f_within(L[column], n - L[B184_PCELL])) return;
    for (struct lte_carrier *c = S->lte; c < S->lte + SLOTS; c++) c->listed = (struct ca_cell){ 0 };
    S->lte[0].listed = b184_carrier(&L[B184_P_EARFCN], p + L[B184_PCELL], 2);
    for (int i = 0; i < scells && i + 1 < SLOTS; i++) {
        const uint8_t *scell = p + L[B184_FIRST] + i * size;
        unsigned slot = f_get(scell, L[B184_S_SLOT]);
        if (slot < 1 || slot >= SLOTS) slot = (unsigned)i + 1;
        S->lte[slot].listed = b184_carrier(&L[B184_S_EARFCN], scell, (int)f_get(scell, L[B184_S_STATE]) + L[B184_STATE_PLUS]);
    }
    S->ca_seen = 1;
}

/* Whether B184's list belongs to the PCell measured now. */
static int ca_list_current(void) {
    const struct lte_carrier *pcell = &S->lte[0];
    return pcell->listed.known && pcell->seen.at && same_cell(pcell->listed.cell, pcell->seen.cell);
}

/* ── Which carrier an SCell's measurements belong to ───────────────────────────────────────────────────────────
 * Logs number an SCell in two ways. The modem's own carrier order, first SCell = 1: the data logs (B173, B139, B16D,
 * B126), B184's SCell id and the CSF reports' "Carrier Index". The network's RRC index for the SCell (sCellIndex-r10,
 * 1-7): B179's "Serving Cell Index" and B193's. They differ when the network does not number its SCells from 1 (seen
 * on Vodafone UA with an X55: after a PCell/SCell swap within one eNB the SCell came back as index 2, while the modem
 * carried its data as carrier 1). So a measurement goes to the carrier its cell is known to be:
 *   - the CSF reports carry both numbers (B14D and B14E: "Carrier Index" at bit 22, "Scell Index" at bit 26 in
 *     versions 142 and 161-165 / 161-164), and B179 names the cell under its RRC index about every 200 ms: together
 *     they give the cell's carrier;
 *   - B179 version 56 has both numbers itself ("FW Serving Cell Index" beside the RRC one);
 *   - else a current B184 that lists the cell.
 * Without any of these it stays under the log's own number.
 * State: per RRC index, the cell B179 last named there and the carrier a CSF report gave it (S->rrc); per carrier,
 * the cell it was found to be and that cell's index (its `paired`). */

/* Carrier [carrier] is this cell, under RRC index [index]: any other carrier that had the cell or the index is now
 * stale. */
static void scell_pair(int index, int carrier, struct cell cell) {
    if (index < 1 || index >= SLOTS || carrier < 1 || carrier >= SLOTS) return;
    for (int other = 1; other < SLOTS; other++) {
        struct lte_carrier *c = &S->lte[other];
        if (other != carrier && c->paired.at && (c->paired_index == index || same_cell(c->paired.cell, cell))) c->paired.at = 0;
    }
    S->lte[carrier].paired = (struct seen){ cell, now_ms() };
    S->lte[carrier].paired_index = index;
}

/* A CSF report's two numbers. */
static void scell_csf(int carrier, int index) {
    if (carrier < 1 || carrier >= SLOTS || index < 1 || index >= SLOTS) return;
    struct rrc_index *rrc = &S->rrc[index];
    long now = now_ms();
    rrc->carrier = (struct stamped){ now, carrier };
    if (fresh(rrc->cell.at, now, LIVE_MS)) scell_pair(index, carrier, rrc->cell.cell);
}

/* B179's cell under an RRC index. The same cell under the same index keeps its pairing; under another index it was
 * reconfigured and waits for a CSF report. */
static void scell_rrc(int index, struct cell cell) {
    if (index < 1 || index >= SLOTS) return;
    struct rrc_index *rrc = &S->rrc[index];
    long now = now_ms();
    rrc->cell = (struct seen){ cell, now };
    for (struct lte_carrier *c = S->lte + 1; c < S->lte + SLOTS; c++)
        if (c->paired.at && same_cell(c->paired.cell, cell)) c->paired.at = c->paired_index == index ? now : 0;
    if (fresh(rrc->carrier.at, now, LIVE_MS)) scell_pair(index, rrc->carrier.value, cell);
}

/* Whether a carrier is known to be this cell (1), another one (-1), or neither (0). */
static int scell_known_as(int carrier, struct cell cell, long now) {
    const struct seen *paired = &S->lte[carrier].paired;
    if (!fresh(paired->at, now, SCELL_PAIR_MS)) return 0;
    return same_cell(paired->cell, cell) ? 1 : -1;
}

/* The carrier that a measurement of a cell, logged under RRC index [index], belongs to. The PCell is 0 both ways. */
static int scell_of(int index, struct cell cell) {
    if (index <= 0 || index >= SLOTS) return index;
    long now = now_ms();
    for (int c = 1; c < SLOTS; c++)
        if (scell_known_as(c, cell, now) > 0) return c;
    for (int c = 1; c < SLOTS && ca_list_current(); c++) {
        const struct ca_cell *listed = &S->lte[c].listed;
        if (listed->known && listed->state > 0 && same_cell(listed->cell, cell)) return c;
    }
    /* Its own number, unless that carrier is known to be another cell; then the first carrier that is no other cell's
     * (with two SCells and one paired, the other carrier). */
    if (scell_known_as(index, cell, now) >= 0) return index;
    for (int c = 1; c < SLOTS; c++)
        if (scell_known_as(c, cell, now) >= 0) return c;
    return index;
}

/* ── B193: serving cell measurements ───────────────────────────────────────────────────────────────────────── */

/* One cell's values from a log record: its levels and each receiver's. A bit of `have` is a level kind (LTE_RSRP …);
 * a bit of have_rx[kind], a receiver. */
struct lte_meas {
    struct cell cell;
    unsigned have, have_rx[LTE_LEVELS];
    double v[LTE_LEVELS], rx[LTE_LEVELS][RX_CHAINS];
    int timed;
    uint32_t timing[2];               /* frame timing on receivers 0 and 1 (see b193_timing()) */
};

/* ML1 writes RSRP and RSRQ in 1/16 dB above a floor. Two codes of each mean "nothing", and a value past the top of
 * the scale is no level either. */
static const struct { double floor, top; uint32_t nothing[2]; } ML1_LEVEL[] = {
    [LTE_RSRP] = { -180, -30, { 0xFFF, 0x961 } },
    [LTE_RSRQ] = { -30, 10, { 0x1FF, 0x281 } },
};

static double ml1_db(int kind, uint32_t code) { return ML1_LEVEL[kind].floor + code / 16.0; }

static int level_db(int kind, uint32_t code, double *db) {
    if (code == ML1_LEVEL[kind].nothing[0] || code == ML1_LEVEL[kind].nothing[1]) return 0;
    *db = ml1_db(kind, code);
    return *db <= ML1_LEVEL[kind].top;
}

/* Whether a receiver's RSRP code is a measurement: not zero, not all ones, not the "nothing" code. */
static int rsrp_code_real(uint32_t code, int32_t field) {
    return code != 0 && code != f_ones(field) && code != ML1_LEVEL[LTE_RSRP].nothing[1];
}

/* One receiver's SNR in dB. Most versions count tenths of a dB from -20, up to 30 dB in nine bits and 40 in ten; the
 * code past the top and nine set bits mean "nothing". Versions so marked in the table have a linear 32-bit value
 * against 0xFD00. */
static int b193_snr_db(const int32_t *L, const uint8_t *r, int receiver, double *db) {
    int32_t f = L[B193_SNR_RX + receiver];
    uint32_t raw = f_get(r, f), past_top = f_width(f) == 10 ? 601 : 501;
    if (!f_has(f)) return 0;
    if (L[B193_SNR_LINEAR]) return linear_db(raw, 0xFD00, db);
    if (raw == past_top || raw == 0x1FF) return 0;
    *db = -20.0 + (int)raw / 10.0;
    return *db >= -20.0 && *db <= 45.0;
}

/* The receivers a record marks as in use; all four where the version does not say. */
static unsigned b193_in_use(const int32_t *L, const uint8_t *r) {
    return f_has(L[B193_VALID_RX]) ? f_get(r, L[B193_VALID_RX]) : 0xF;
}

/* Each in-use receiver's own levels in a record. A receiver counts only with a real RSRP code, and so do its RSRQ and
 * SNR: in versions before the in-use flags an unused receiver still has fields, and an RSRQ code of 0 would read as
 * -30 dB. */
static void b193_receivers(const int32_t *L, const uint8_t *r, unsigned in_use, struct lte_meas *m) {
    for (int i = 0; i < RX_CHAINS; i++) {
        int32_t rsrp = L[B193_RSRP_RX + i], rsrq = L[B193_RSRQ_RX + i];
        if (!(in_use >> i & 1)) continue;
        if (!f_has(rsrp) || !rsrp_code_real(f_get(r, rsrp), rsrp) || !level_db(LTE_RSRP, f_get(r, rsrp), &m->rx[LTE_RSRP][i])) continue;
        m->have_rx[LTE_RSRP] |= 1u << i;
        if (f_has(rsrq) && level_db(LTE_RSRQ, f_get(r, rsrq), &m->rx[LTE_RSRQ][i])) m->have_rx[LTE_RSRQ] |= 1u << i;
        if (b193_snr_db(L, r, i, &m->rx[LTE_SINR][i])) m->have_rx[LTE_SINR] |= 1u << i;
    }
}

/* The combined RSRP code counts from -180 dBm in some versions and from -140 in others, while receivers' codes always
 * count from -180. In every capture the combined value is at most 17 dB below the best receiver and never above it;
 * read from the wrong base it is 40 dB below. So each record with both votes for its version (a gap over 28 dB for
 * -140, smaller for -180), and once a version leads by eight votes, that is its base. Until then a record goes by its
 * own gap, and one without a receiver code by the table. Kept per version for both SIMs: the version is the modem's. */
static int rsrp_votes[256];           /* above 0: from -140 */

/* What a record alone says of the base: 1 for -140, -1 for -180; 0 when it cannot tell (it lacks a real code of
 * either kind, or its combined value is well above every receiver). */
static int b193_base_hint(const int32_t *L, const uint8_t *r, unsigned in_use) {
    uint32_t combined = f_get(r, L[B193_RSRP]), best = 0;
    for (int i = 0; i < RX_CHAINS; i++) {
        int32_t f = L[B193_RSRP_RX + i];
        uint32_t code = (in_use >> i & 1) && f_has(f) ? f_get(r, f) : 0;
        if (rsrp_code_real(code, f) && code > best) best = code;
    }
    if (!best || !rsrp_code_real(combined, L[B193_RSRP])) return 0;
    int gap = (int)best - (int)combined;
    return gap > 28 * 16 ? 1 : gap >= -32 ? -1 : 0;
}

/* Offset to add to a record's combined RSRP code: 640 where it counts from -140. */
static int b193_rsrp_plus(const int32_t *L, const uint8_t *r, unsigned in_use) {
    int *votes = &rsrp_votes[L[B193_VERSION] & 255], hint = b193_base_hint(L, r, in_use);
    if (hint > 0 ? *votes < 1000 : hint < 0 && *votes > -1000) *votes += hint;
    if (*votes >= 8 || *votes <= -8) return *votes > 0 ? 640 : 0;
    return hint > 0 ? 640 : hint < 0 ? 0 : L[B193_RSRP_PLUS];
}

/* Puts one level of the cell into the record's measurement: the combined field, else the best counted receiver
 * (b193_receivers, read first); never a receiver missing from the receivers' own rows. */
static void b193_level(int kind, const uint8_t *r, int32_t combined, int plus, struct lte_meas *m) {
    uint32_t code = f_get(r, combined);
    int said = code != f_ones(combined) && level_db(kind, code + (uint32_t)plus, &m->v[kind]);
    if (said || best_of(m->rx[kind], m->have_rx[kind], &m->v[kind])) m->have |= 1u << kind;
}

/* Non-serving cells in B193: neighbours the modem is measuring, with the same fields as a serving cell, including
 * the SNR, which no other log gives for a neighbour. The last values of each are kept a few seconds and reported as
 * "lte_nb". Levels are the best receiver's: receiver codes have one base in every version, the combined code does
 * not. */
static void b193_neighbour(const int32_t *L, const uint8_t *r, uint32_t channel) {
    struct lte_meas m = { .cell = { channel, (int)f_get(r, L[B193_PCI]) } };
    b193_receivers(L, r, b193_in_use(L, r), &m);
    if (!m.have_rx[LTE_RSRP]) return;
    struct lte_nb nb = { .seen = { m.cell, now_ms() } }, *place = PLACE_FOR(S->lte_nb, m.cell);
    best_of(m.rx[LTE_RSRP], m.have_rx[LTE_RSRP], &nb.rsrp);
    nb.have_rsrq = best_of(m.rx[LTE_RSRQ], m.have_rx[LTE_RSRQ], &nb.rsrq);
    nb.have_sinr = best_of(m.rx[LTE_SINR], m.have_rx[LTE_SINR], &nb.sinr);
    *place = nb;
}

/* A serving cell's frame timing on receivers 0 and 1, in Ts (1/30.72 MHz, 0-307199 within the frame). In record
 * layouts where the first receiver's RSRP is 138 bits after the PCI, the PCI word and a spare one are followed by the
 * current SFN (10 bits), a word, then a restricted flag and timing [0] (19 bits at +65), timing [1] (19 at +96) and
 * the SFN it was taken in (10 at +115). Seen on X52 v50; a record whose SFNs disagree is skipped. */
static void b193_timing(const int32_t *L, const uint8_t *r, struct lte_meas *m) {
    int base = f_bit(L[B193_PCI]);
    if (!f_has(L[B193_RSRP_RX]) || f_bit(L[B193_RSRP_RX]) - base != 138) return;
    uint32_t sfn = bits(r, base + 32, 10), taken = bits(r, base + 115, 10);
    if (((sfn - taken) & 1023) > 1) return;
    uint32_t t0 = bits(r, base + 65, 19), t1 = bits(r, base + 96, 19);
    if (t0 >= 307200 || t1 >= 307200) return;
    m->timed = 1;
    m->timing[0] = t0;
    m->timing[1] = t1;
}

/* Puts a serving cell's record into `found`, one per carrier per packet. When a packet has two records for a
 * carrier, the one with the stronger RSRP wins. */
static void b193_serving(const int32_t *L, const uint8_t *r, uint32_t channel, struct lte_meas *found) {
    unsigned index = f_get(r, L[B193_INDEX]), in_use = b193_in_use(L, r);
    if (index >= SLOTS) return;
    struct lte_meas m = { .cell = { channel, (int)f_get(r, L[B193_PCI]) } };
    int plus = b193_rsrp_plus(L, r, in_use);
    b193_receivers(L, r, in_use, &m);
    b193_level(LTE_RSRP, r, L[B193_RSRP], plus, &m);
    b193_level(LTE_RSRQ, r, L[B193_RSRQ], 0, &m);
    /* The cell's SNR is its best receiver's: the log has no combined one. */
    if (best_of(m.rx[LTE_SINR], m.have_rx[LTE_SINR], &m.v[LTE_SINR])) m.have |= 1u << LTE_SINR;
    b193_timing(L, r, &m);
    struct lte_meas *was = &found[scell_of((int)index, m.cell)];   /* the modem's carrier, not the RRC index */
    int stronger = (m.have >> LTE_RSRP & 1) && m.v[LTE_RSRP] >= was->v[LTE_RSRP];
    if (!(was->have >> LTE_RSRP & 1) || stronger) *was = m;
}

/* Size of a cell record. One version can come with two record sizes and the same fields (59: 164 bytes on one SM8550
 * firmware, 148 on another), so a list that divides evenly among its cells into records long enough for every field
 * gives the size; else the table's. */
static int b193_cell_size(const int32_t *L, int list, unsigned cells) {
    int longest = 0;
    for (int column = B193_PCI; column < B193_COLUMNS; column++)
        if (f_end(L[column]) > longest) longest = f_end(L[column]);
    if (!f_has(L[B193_CELLS]) || !cells || (unsigned)list % cells || (unsigned)list / cells * 8 < (unsigned)longest) return L[B193_SIZE];
    return (int)((unsigned)list / cells);
}

/* A subpacket's cells: neighbours to their table, serving cells into `found`. The oldest versions have no list: the
 * body is the one cell. */
static void b193_cells(const int32_t *L, const uint8_t *body, int size, struct lte_meas *found) {
    unsigned listed = f_has(L[B193_CELLS]) ? f_get(body, L[B193_CELLS]) : 1;
    int list = size - L[B193_FIRST], each = b193_cell_size(L, list, listed), cells = whole(list, (int)listed, each);
    uint32_t channel = cells && f_within(L[B193_EARFCN], size) ? f_get(body, L[B193_EARFCN]) : 0;
    for (const uint8_t *r = body + L[B193_FIRST]; cells-- > 0; r += each) {
        if (f_has(L[B193_SERVING]) && !f_get(r, L[B193_SERVING])) b193_neighbour(L, r, channel);
        else b193_serving(L, r, channel, found);
    }
}

/* The next B193 subpacket: a type byte, a version byte and two bytes of size, then the body. Some firmware counts
 * those four bytes in the size and some does not; counting them is assumed whenever that fits. False when the log
 * ends before the subpacket. */
struct b193_subpacket { const uint8_t *head, *body; int size; };
static int b193_next(struct rest *log, struct b193_subpacket *s) {
    s->head = take(log, 4);
    if (!s->head) return 0;
    s->size = le16(s->head + 2);
    if (s->size >= 4 && s->size - 4 <= log->n) s->size -= 4;
    s->body = take(log, s->size);
    return s->body != NULL;
}

/* B193 subpackets; 0x19 has the cells. A log whose subpackets run past its end is ignored entirely (no measurement,
 * no neighbour, no vote on the RSRP base), so they are walked once to check they are complete, then read. False for
 * an incomplete log. */
static int b193_subpackets(struct rest log, int count, struct lte_meas *found) {
    struct rest ahead = log;
    struct b193_subpacket s;
    for (int left = count; left > 0; left--)
        if (!b193_next(&ahead, &s)) return 0;
    for (; count > 0; count--) {
        b193_next(&log, &s);
        const int32_t *L = s.head[0] == 0x19 ? LAYOUT(B193, s.head[1]) : NULL;
        if (L && s.size >= L[B193_FIRST] && f_within(L[B193_CELLS], s.size)) b193_cells(L, s.body, s.size, found);
    }
    return 1;
}

/* Adds a packet's findings for a carrier to its window, one sample of each level. A measured carrier is that cell
 * from now on, and its frame timing outlives the window (an idle cell is measured once per paging cycle). */
static void b193_keep(struct lte_carrier *c, const struct lte_meas *m) {
    for (int kind = 0; kind < LTE_LEVELS; kind++) {
        if (m->have >> kind & 1) mean_add(&c->win.level[kind], m->v[kind]);
        for (int rx = 0; rx < RX_CHAINS; rx++)
            if (m->have_rx[kind] >> rx & 1) mean_add(&c->win.level_rx[kind][rx], m->rx[kind][rx]);
    }
    if (m->have) c->seen = (struct seen){ m->cell, now_ms() };
    if (!m->timed) return;
    c->timed = (struct seen){ m->cell, now_ms() };
    memcpy(c->timing, m->timing, sizeof c->timing);
}

/* LTE ML1 Serving Cell Meas Response, log version 1: subpacket count in the second byte, subpackets from the fifth.
 * An incomplete log gives no measurement. */
static void b193(const uint8_t *p, int n) {
    struct lte_meas found[SLOTS];
    memset(found, 0, sizeof found);
    if (n < 4 || p[0] != 1 || !b193_subpackets((struct rest){ p + 4, n - 4 }, p[1], found)) return;
    for (int i = 0; i < SLOTS; i++) b193_keep(&S->lte[i], &found[i]);
}

/* ── B168, B179 ────────────────────────────────────────────────────────────────────────────────────────────── */

/* LTE Random Access Response: the timing advance the cell answered with. PCell only (an SCell's random access has its
 * own, much smaller one), only when the answer has it, and without the modem's filler above the 11-bit index. */
static void b168(const uint8_t *p, int n) {
    const int32_t *L = n < 1 ? NULL : LAYOUT(B168, p[0]);
    if (!L || n < L[B168_LENGTH] || f_get(p, L[B168_CELL]) || !f_get(p, L[B168_TA_INCLUDED])) return;
    unsigned ta = f_get(p, L[B168_TA]);
    if (ta <= 1282) ta_take(&S->lte_ta, (int)ta);
}

/* LTE ML1 connected-mode intra-frequency measurements: a record per serving carrier with the modem's filtered RSRP
 * and RSRQ, on B193's scales. A sleeping SCell is missing from B193 but still measured here, so it keeps its values.
 * The log names the carrier by RRC index; where the version also has the modem's carrier number, the two form a
 * pairing. */
static void b179(const uint8_t *p, int n) {
    const int32_t *L = n < 1 ? NULL : LAYOUT(B179, p[0]);
    if (!L || n < L[B179_LENGTH]) return;
    struct cell cell = { f_get(p, L[B179_EARFCN]), (int)f_get(p, L[B179_PCI]) };
    int index = (int)f_get(p, L[B179_INDEX]), slot;
    if (cell.pci > 503) return;
    scell_rrc(index, cell);
    if (f_has(L[B179_CARRIER])) {
        slot = (int)f_get(p, L[B179_CARRIER]);
        if (index > 0 && slot > 0) scell_pair(index, slot, cell);
    } else {
        slot = scell_of(index, cell);
    }
    if (slot >= SLOTS) return;
    double rsrp = ml1_db(LTE_RSRP, f_get(p, L[B179_RSRP])), rsrq = ml1_db(LTE_RSRQ, f_get(p, L[B179_RSRQ]));
    if (!between(rsrp, -160, -20)) return;
    /* Around an SCell change B179 can name the old cell for a second or two after the new list; while that list
     * belongs to the measured PCell, only its cells count (under either number: see lte_row_of). */
    struct lte_carrier *c = &S->lte[slot];
    int in_list = 0;
    for (int other = 1; other < SLOTS && !in_list; other++) {
        const struct ca_cell *listed = &S->lte[other].listed;
        in_list = listed->known && listed->state != 0 && same_cell(listed->cell, cell);
    }
    if (slot > 0 && ca_list_current() && !in_list) return;
    struct lte_win *w = &c->win;
    if (w->filtered[LTE_RSRP].n && !same_cell(w->filtered_cell, cell)) w->filtered[LTE_RSRP] = w->filtered[LTE_RSRQ] = (struct mean){ 0, 0 };
    w->filtered_cell = cell;
    mean_add(&w->filtered[LTE_RSRP], rsrp);
    if (between(rsrq, -40, 0)) mean_add(&w->filtered[LTE_RSRQ], rsrq);
    c->seen = (struct seen){ cell, now_ms() };
    if (slot > 0) S->scells_measured = 1;
}

#endif
