/*
 * meas_whole_test.c: what the B193 and B887 readers accept (diag_lte.h, diag_nr.h), on packets built from the
 * layouts of B193 subpacket v50 and B887 3.6:
 *   - B193: a cell's SNR, and its levels when the combined field is empty, come only from receivers with an RSRP code;
 *   - B193: a log whose subpackets run past its end yields nothing, not even a vote on the RSRP base;
 *   - B887: a record without blocks is skipped if the records then fill the log exactly; otherwise reading stops.
 * Runs on the computer (in android/modemd):
 *   cc -w -I test/host -o /tmp/meas_whole_test test/meas_whole_test.c -lm && /tmp/meas_whole_test
 */
#include <sys/socket.h>
/* Bionic-only names; <android/dlext.h> and <sys/prctl.h> come from test/host. */
#ifndef SOCK_CLOEXEC
#define SOCK_CLOEXEC 0
#endif
#ifndef SO_PEERCRED
#define SO_PEERCRED 0
struct ucred { int pid, uid, gid; };
#define accept4(a, b, c, d) accept(a, b, c)
#endif
#include <time.h>
/* The helper runs on the test's clock. */
static long long test_ms = 1000000;
static int test_clock(int id, struct timespec *t) { (void)id; t->tv_sec = test_ms / 1000; t->tv_nsec = test_ms % 1000 * 1000000; return 0; }
#define clock_gettime(id, t) test_clock(id, t)
#define main helper_main
#include "../efira-diagd.c"
#undef main
#undef clock_gettime

/* Writes [width] bits of [value] from bit [at], least significant first, as the modem packs its logs. */
static void set(uint8_t *p, int at, int width, uint32_t value) {
    for (int i = 0; i < width; i++, at++)
        if (value >> i & 1) p[at >> 3] |= (uint8_t)(1 << (at & 7));
}

/* ── B193, subpacket version 50 ── */

enum { CELL_BYTES = 164, NO_CODE = -1000 };
struct receiver { double rsrp, rsrq, snr; };      /* RSRP NO_CODE: the receiver's RSRP code is 0 */
struct lte_cell { int pci, serving; double rsrp, rsrq; struct receiver rx[4]; };   /* a level of NO_CODE: all ones */

static uint32_t rsrp_code(double dbm) { return (uint32_t)lround((dbm + 180) * 16); }
static uint32_t rsrq_code(double db) { return (uint32_t)lround((db + 30) * 16); }

static int b193_cell(uint8_t *r, const struct lte_cell *c) {
    static const int RSRP_RX[4] = { 202, 236, 268, 320 }, RSRQ_RX[4] = { 384, 404, 426, 436 }, SNR_RX[4] = { 864, 873, 896, 905 };
    memset(r, 0, CELL_BYTES);
    set(r, 0, 16, 0xF);                           /* all four receivers in use */
    set(r, 64, 9, (uint32_t)c->pci);
    set(r, 76, 1, (uint32_t)c->serving);          /* carrier index 0 */
    set(r, 332, 12, c->rsrp == NO_CODE ? 0xFFF : rsrp_code(c->rsrp));
    set(r, 448, 10, c->rsrq == NO_CODE ? 0x3FF : rsrq_code(c->rsrq));
    for (int i = 0; i < 4; i++) {
        if (c->rx[i].rsrp != NO_CODE) set(r, RSRP_RX[i], 12, rsrp_code(c->rx[i].rsrp));
        set(r, RSRQ_RX[i], 10, rsrq_code(c->rx[i].rsrq));
        set(r, SNR_RX[i], 9, (uint32_t)lround((c->rx[i].snr + 20) * 10));
    }
    return CELL_BYTES;
}

/* Feeds a B193 with one subpacket 0x19 of these cells on EARFCN 1300, claiming [said] subpackets. */
static void b193_log(const struct lte_cell *cells, int count, int said) {
    uint8_t p[4 + 4 + 8 + 4 * CELL_BYTES] = { 1, (uint8_t)said };
    int n = 4, body = 8 + count * CELL_BYTES;
    p[n] = 0x19;
    p[n + 1] = 50;
    p[n + 2] = (uint8_t)(body + 4);
    p[n + 3] = (uint8_t)((body + 4) >> 8);
    n += 4;
    set(p + n, 0, 32, 1300);
    set(p + n, 32, 3, (uint32_t)count);
    n += 8;
    for (int i = 0; i < count; i++) n += b193_cell(p + n, &cells[i]);
    sim_select(0);
    S->last_log = now_ms();
    b193(p, n);
}

/* ── B887 3.6 ── */

/* Feeds a B887 with [blocks] blocks per record (each: cell 517 on 431070, passed CRC, 1000 bytes) and [extra] bytes
 * past the records. */
static void b887_log(const int *blocks, int records, int extra) {
    uint8_t p[1024] = { 6, 0, 3, 0, 0, 0, 0, (uint8_t)records };
    int n = 8;
    for (int r = 0; r < records; r++) {
        p[n + 4] = (uint8_t)blocks[r];
        n += 8;
        for (int b = 0; b < blocks[r] && n + 24 <= (int)sizeof p - 8; b++, n += 24) {
            set(p + n, 32, 10, 517);
            set(p + n, 42, 22, 431070);
            set(p + n, 69, 18, 1000);
            set(p + n, 128, 1, 1);
        }
    }
    sim_select(0);
    S->last_log = now_ms();
    b887(p, n + extra);
}

static char out[65536];
static int failed;

static void said(const char *what, const char *text, int wanted) {
    int there = strstr(out, text) != NULL;
    printf("%s %s: %s%s\n", there == wanted ? "ok  " : "FAIL", what, wanted ? "" : "no ", text);
    failed |= there != wanted;
}

static void stats(void) { test_ms += 500; write_stats(out, sizeof out, 1); }
/* Moves past the hold time of a cell's last values. */
static void later(void) { test_ms += 6000; stats(); }

int main(void) {
    S = &sims[0];
    sim_select(0);
    S->nr[0].seen = (struct seen){ { 431070, 517 }, now_ms() };
    b887_log((int[]){ 1, 1 }, 2, 0);
    stats();
    said("two records", "\"tb\":2,", 1);
    S->nr[0].seen.at = now_ms();
    b887_log((int[]){ 1, 0, 1 }, 3, 0);
    stats();
    said("an empty record between two, the log exact", "\"tb\":2,", 1);
    S->nr[0].seen.at = now_ms();
    b887_log((int[]){ 1, 0, 1 }, 3, 1);
    stats();
    said("the same with a byte too many", "\"tb\":1,", 1);
    S->nr[0].seen.at = now_ms();
    b887_log((int[]){ 1, 0, 17 }, 3, 0);
    stats();
    said("an empty record before one that cannot be", "\"tb\":1,", 1);
    later();

    /* B193: receivers 2 and 3 have no RSRP code (absent), though their SNR fields hold numbers. */
    struct lte_cell cell = { 101, 1, -94, -10.5, { { -95, -11, 10 }, { -97, -12, 12 }, { NO_CODE, -3, 30 }, { NO_CODE, -3, 25 } } };
    b193_log(&cell, 1, 1);
    stats();
    said("the cell's SNR is a counted receiver's", "\"sinr\":12.00", 1);
    said("the receivers' rows", "\"sinr_rx\":[10.00,12.00,null,null]", 1);
    later();

    /* No combined level: the best receiver with an RSRP code, not one whose code is 0. */
    cell = (struct lte_cell){ 102, 1, NO_CODE, NO_CODE, { { -100, -14, 5 }, { NO_CODE, -6, 5 }, { NO_CODE, -6, 5 }, { NO_CODE, -6, 5 } } };
    b193_log(&cell, 1, 1);
    stats();
    said("RSRP of the receiver that counts", "\"rsrp\":-100.00", 1);
    said("RSRQ of the receiver that counts", "\"rsrq\":-14.00", 1);
    later();
    cell = (struct lte_cell){ 103, 1, NO_CODE, NO_CODE, { { NO_CODE, -6, 5 }, { NO_CODE, -6, 5 }, { NO_CODE, -6, 5 }, { NO_CODE, -6, 5 } } };
    b193_log(&cell, 1, 1);
    stats();
    said("no receiver counts: no level", "\"pci\":103", 0);
    later();

    /* A serving cell and a neighbour in a log claiming one subpacket more than it has. */
    struct lte_cell two[2] = { { 104, 1, -90, -9, { { -91, -9, 8 }, { -92, -10, 9 }, { NO_CODE, 0, 0 }, { NO_CODE, 0, 0 } } },
                               { 77, 0, -105, -15, { { -105, -15, 2 }, { -106, -16, 1 }, { NO_CODE, 0, 0 }, { NO_CODE, 0, 0 } } } };
    int votes = rsrp_votes[50];
    b193_log(two, 2, 2);
    stats();
    said("a log that is not whole: no neighbour", "[1300,77,", 0);
    said("a log that is not whole: no measurement", "\"pci\":104", 0);
    printf("%s a log that is not whole: no vote on the base\n", rsrp_votes[50] == votes ? "ok  " : "FAIL");
    failed |= rsrp_votes[50] != votes;
    b193_log(two, 2, 1);
    stats();
    said("the same log whole: the neighbour", "[1300,77,", 1);
    said("the same log whole: the measurement", "\"pci\":104", 1);

    printf(failed ? "FAILED\n" : "all passed\n");
    return failed;
}
