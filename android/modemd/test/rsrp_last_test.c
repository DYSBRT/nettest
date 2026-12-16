/*
 * rsrp_last_test.c: the serving cell's latest RSRP next to the window mean, and its serving beam's RSRP from B975
 * (b97f(), b975() in diag_nr.h). B97F 3.0 and B975 2.1 and 2.3 are built here from their layouts. Runs on the
 * computer (in android/modemd):
 *   cc -w -I test/host -o /tmp/rsrp_last_test test/rsrp_last_test.c -lm && /tmp/rsrp_last_test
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

static void put_word(uint8_t *p, int at, uint32_t v) { for (int i = 0; i < 4; i++) p[at + i] = (uint8_t)(v >> 8 * i); }
static uint32_t level_q7(double db) { return (uint32_t)(int32_t)lround(db * 128); }

static void b97f_log(int pci, uint32_t arfcn, double rsrp) {
    uint8_t p[20 + 40 + 16] = { 0, 0, 3, 0 };                 /* version 3.0 */
    p[8] = 1;                                                 /* layers */
    uint8_t *layer = p + 20, *c = layer + 40;
    put_word(layer, 0, arfcn);
    layer[5] = 1;                                             /* cells */
    layer[6] = (uint8_t)pci; layer[7] = (uint8_t)(pci >> 8);
    layer[9] = 255;                                           /* no serving beam named */
    c[0] = (uint8_t)pci; c[1] = (uint8_t)(pci >> 8);
    put_word(c, 8, level_q7(rsrp));
    put_word(c, 12, level_q7(-10.5));
    sim_select(0);
    S->last_log = now_ms();
    b97f(p, sizeof p);
}

/* Feeds a B975 2.[minor] (1 or 3: the cell identity sits differently), [cut] bytes short. */
static void b975_log(int minor, int pci, int carrier, double rsrp, int cut) {
    uint8_t p[36] = { (uint8_t)minor, 0, 2, 0 };
    if (minor == 1) put_word(p, 4, (uint32_t)(pci | carrier << 10));
    else put_word(p, 4, (uint32_t)(40 | 3 << 8 | pci << 14 | carrier << 24));
    put_word(p, 8, 0xDEADBEEF);
    put_word(p, 12, level_q7(rsrp));
    put_word(p, minor == 1 ? 16 : 20, level_q7(-10.5));
    put_word(p, minor == 1 ? 20 : 16, 30000);
    sim_select(0);
    b975(p, (int)sizeof p - cut);
}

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
    b97f_log(517, 431070, -84.0);
    b97f_log(517, 431070, -86.0);
    b97f_log(517, 431070, -88.5);
    stats();
    check("three in a window", "rsrp", "-86.17");
    check("three in a window", "rsrp_last", "-88.50");
    test_ms += 2000;
    stats();
    check("between two measurements", "rsrp_last", "-88.50");
    b97f_log(711, 154570, -63.5);
    stats();
    check("another cell", "rsrp_last", "-63.50");
    /* All zeros: a sleeping SCell, not a level. */
    b97f_log(711, 154570, 0);
    stats();
    check("asleep", "rsrp_last", "-63.50");
    test_ms += HOLD_MS;
    stats();
    check("too old", "rsrp_last", "none");
    check("too old", "beam_rsrp", "none");
    /* B975: the carrier's own cell, both versions; ignored: another cell, truncated, out of range, version 2.2. */
    b97f_log(517, 431070, -84.0);
    b975_log(1, 517, 0, -85.25, 0);
    stats();
    check("B975 2.1", "beam_rsrp", "-85.25");
    check("B975 2.1", "rsrp_last", "-84.00");
    b975_log(3, 517, 0, -86.5, 0);
    b975_log(3, 711, 0, -60, 0);
    b975_log(3, 517, 1, -60, 0);
    b975_log(3, 517, 0, -60, 16);
    b975_log(3, 517, 0, -10, 0);
    b975_log(2, 517, 0, -60, 0);
    stats();
    check("B975 2.3", "beam_rsrp", "-86.50");
    b97f_log(711, 154570, -63.5);
    stats();
    check("another cell", "beam_rsrp", "none");
    return failed;
}
