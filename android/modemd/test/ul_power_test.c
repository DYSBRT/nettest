/*
 * ul_power_test.c: NR uplink powers: B884's SRS next to its PUSCH and PUCCH, and the last PUCCH and SRS held for a
 * few seconds on the same cell (b884() in diag_nr.h, put_nr_carrier() in diag_stats.h). Packets are built from B884's
 * layout. Runs on the computer (in android/modemd):
 *   cc -w -I test/host -o /tmp/ul_power_test test/ul_power_test.c -lm && /tmp/ul_power_test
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

enum { PRACH = 1, SRS = 3, PUSCH = 4, PUCCH = 5 };
struct block { int channel; double power, most; };

/* Feeds a B884 3.5: one record, one carrier (0), these [blocks], and [extra] bytes past its stated end. */
static void b884_log(const struct block *blocks, int count, int extra) {
    uint8_t p[512] = { 5, 0, 3, 0, 0, 0, 0, 1 };              /* version 3.5, one record */
    int n = 8;
    p[n + 4] = 1;                                             /* carriers */
    n += 12;
    p[n] = (uint8_t)count;                                    /* blocks */
    n += 4;
    for (int i = 0; i < count; i++, n += 16) {
        uint64_t power = (uint64_t)(int64_t)lround(blocks[i].power * 10) & 0xFFF, most = (uint64_t)lround(blocks[i].most * 10) & 0xFFF;
        uint64_t word = (uint64_t)blocks[i].channel << 4 | power << 8 | most << 44;
        for (int b = 0; b < 8; b++) p[n + b] = (uint8_t)(word >> 8 * b);
    }
    sim_select(0);
    S->last_log = now_ms();
    b884(p, n + extra);
}

/* Feeds a B8D2 given in hex. */
static void b8d2_hex(const char *hex) {
    uint8_t p[256];
    int n = 0;
    for (unsigned byte; n < (int)sizeof p && sscanf(hex + 2 * n, "%2x", &byte) == 1; n++) p[n] = (uint8_t)byte;
    sim_select(0);
    S->last_log = now_ms();
    b8d2(p, n);
}

/* B8D2 from a Snapdragon 888 (X60) on n28 with no uplink data: version 1.0 and a 64-bit timer in front (its upper word
 * 1 here), each log a PUCCH (3.75, 3.75, 4.00 dBm) and an SRS (6.00 dBm) on carrier 0, pathloss 118-119 dB, MTPL 23 dBm.
 * The last, half an hour later (upper word 10), under upload: PUCCH 3.50, SRS 6.50 twice, PUSCH 4.50 dBm. */
static const char *const B8D2_X60[] = {
    "000001000640be5d01000000fc1800005a1010000492386a100f6007ffd77e53fe044000fc1800005a1010000493386a18186007f9570ca6fe044000",
    "000001007bff1b5e01000000fc1800005a10100004943a6a100f6007ffd77e53fe044000fc1800005a10100004953a6a18186007f9570ca6fe044000",
    "00000100d2bf795e01000000fc1800005a10100004963c6a10107007ffd77e53fe044000fc1800005a10100004973c6a18187007f9570ca6fe044000",
    "00000100807c049f0a000000fc1800005a10100004070460100ea007fad77e53fe044000fc1800005a10100004080460181aa007f8570ca6fe044000fc1800005a101000040904680812a007f81560aafe044000fc1800005a101000041a0460181aa007f8570ca6fe044000",
};

/* Makes carrier 0 this cell. */
static void cell(int pci, uint32_t arfcn) { S->nr[0].seen = (struct seen){ { arfcn, pci }, now_ms() }; S->last_log = now_ms(); }

static char out[65536];
static int failed;

static void check(const char *what, const char *key, const char *wanted) {
    char find[32], said[32] = "none";
    snprintf(find, sizeof find, "\"%s\":", key);
    const char *at = strstr(out, find);
    if (at) sscanf(at + strlen(find), "%31[-0-9.]", said);
    int ok = !strcmp(said, wanted);
    printf("%s %s: %s %s%s%s\n", ok ? "ok  " : "FAIL", what, key, said, ok ? "" : ", wanted ", ok ? "" : wanted);
    failed |= !ok;
}

static void stats(void) { test_ms += 500; write_stats(out, sizeof out, 1); }

int main(void) {
    /* Each channel separately; transmit power is capped at the phone's maximum. */
    cell(517, 431070);
    b884_log((struct block[]){ { PUSCH, 20.4, 23 }, { SRS, 17.0, 23 }, { SRS, 18.0, 23 }, { PUCCH, -0.1, 23 }, { PRACH, 5, 23 }, { PUSCH, 30, 23 } }, 6, 0);
    stats();
    check("a window with all of them", "ul_pwr", "21.70");
    check("a window with all of them", "ul_pucch", "-0.10");
    check("a window with all of them", "ul_srs", "17.50");
    /* Only PUSCH: the others are held; PUSCH power does not outlive its window. */
    test_ms += 2500;
    cell(517, 431070);
    b884_log((struct block[]){ { PUSCH, 21.0, 23 } }, 1, 0);
    stats();
    check("a busy uplink", "ul_pwr", "21.00");
    check("a busy uplink", "ul_pucch", "-0.10");
    check("a busy uplink", "ul_srs", "17.50");
    stats();
    check("nothing sent", "ul_pwr", "none");
    check("nothing sent", "ul_srs", "17.50");
    /* Not for another cell, and not forever. */
    cell(711, 154570);
    stats();
    check("another cell", "ul_pucch", "none");
    check("another cell", "ul_srs", "none");
    b884_log((struct block[]){ { SRS, -12.3, 23 } }, 1, 0);
    stats();
    check("its own", "ul_srs", "-12.30");
    test_ms += HOLD_MS;
    cell(711, 154570);
    stats();
    check("too old", "ul_srs", "none");
    /* A log that does not end with its last block yields nothing. */
    b884_log((struct block[]){ { SRS, 10, 23 }, { PUSCH, 10, 23 } }, 2, 4);
    stats();
    check("a broken log", "ul_srs", "none");
    check("a broken log", "ul_pwr", "none");
    /* B8D2 with the X60's header, when no B884 comes. */
    test_ms += HOLD_MS;
    cell(253, 154570);
    for (int i = 0; i < 3; i++) b8d2_hex(B8D2_X60[i]);
    stats();
    check("X60 B8D2", "ul_pucch", "3.83");
    check("X60 B8D2", "ul_srs", "6.00");
    check("X60 B8D2", "ul_pwr", "none");
    /* The timer's upper word is no version: 10 reads as 1 does. */
    test_ms += HOLD_MS;
    cell(253, 154570);
    b8d2_hex(B8D2_X60[3]);
    stats();
    check("X60 B8D2 later", "ul_pwr", "4.50");
    check("X60 B8D2 later", "ul_pucch", "3.50");
    check("X60 B8D2 later", "ul_srs", "6.50");
    /* The same log cut short, or with another version in front, gives nothing. */
    test_ms += HOLD_MS;
    cell(253, 154570);
    {
        char cut[256], other[256];
        snprintf(cut, sizeof cut, "%.*s", (int)strlen(B8D2_X60[0]) - 8, B8D2_X60[0]);
        snprintf(other, sizeof other, "000002%s", B8D2_X60[0] + 6);
        b8d2_hex(cut);
        b8d2_hex(other);
    }
    stats();
    check("X60 B8D2 cut short or version 2.0", "ul_pucch", "none");
    check("X60 B8D2 cut short or version 2.0", "ul_srs", "none");
    return failed;
}
