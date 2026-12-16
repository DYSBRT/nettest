/*
 * ul_layers_test.c: the Shannon helper's uplink item (0x83 2) ends with the most layers any PCell PUSCH used in the
 * second (0xF1 11, bits 25–27 of the word at 12), the uplink rank (sched_record() in efira-sdmd.c). Records from a
 * Exynos 5400 in SA on Telekom.de n28, all at rank 1. Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/ul_layers_test android/modemd/test/ul_layers_test.c && /tmp/ul_layers_test
 */
#include <sys/socket.h>
/* Bionic-only names (for the unused socket server); <sys/system_properties.h> comes from test/host. */
#ifndef SOCK_CLOEXEC
#define SOCK_CLOEXEC 0
#endif
#ifndef SO_PEERCRED
#define SO_PEERCRED 0
struct ucred { int pid, uid, gid; };
#define accept4(a, b, c, d) accept(a, b, c)
#endif
#define main helper_main
#include "../efira-sdmd.c"
#undef main

static int failures = 0;
#define CHECK(cond, ...) do { if (!(cond)) { failures++; printf("FAIL %s:%d: ", __FILE__, __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)

static int unhex(const char *s, uint8_t *out) {
    int n = 0;
    for (; s[0] && s[1]; s += 2) { unsigned v; sscanf(s, "%2x", &v); out[n++] = (uint8_t)v; }
    return n;
}

/* Feeds the records as one second; returns the uplink item's word at 112 (-1: the item ends before it). */
static int64_t second = 1000;
static long window(const char **records, int count) {
    sched_turn(second);
    for (int i = 0; i < count; i++) {
        uint8_t b[64];
        int n = unhex(records[i], b);
        sched_record(0, rd32(b), b, n);
    }
    second += 1000;
    sched_turn(second);
    for (int i = 0; i < item_count; i++) {
        if (items[i].key != ((0 << 16) | (0x83 << 8) | 2)) continue;
        if (items[i].len <= 112) return -1;   /* trailing zeros dropped, including this word's */
        uint8_t word[4] = {0};
        memcpy(word, items[i].data + 112, items[i].len - 112 < 4 ? items[i].len - 112 : 4);
        return rd32(word);
    }
    return -2;
}

int main(void) {
    sched_turn(second);   /* the first call only starts the window */
    /* Transmissions as logged: 4 RB, 1416 bits, 22.3 dBm; all on one layer (0x02 in the top byte of the word at 12). */
    const char *pixel[] = {
        "0b000000b0fa0100c2880402e002080200000000000000000000000488050000df000000",
        "0b000000c0fa0100c2c80402e002080200000000000000000000000488050000df000000",
        "0b000000003e0000c2c80402d002080200000000000000000000000408050000df000000",
    };
    CHECK(window(pixel, 3) == 1, "Pixel 9: one layer up («Rank 1»)");

    /* Two layers on the PCell (0x04 in the top byte) make the maximum 2; two on an SCell (byte 4 = 2) do not count. */
    const char *two[] = {
        "0b000000b0fa0100c2880402e002080200000000000000000000000488050000df000000",
        "0b000000c0fa0100c2c80402e002080400000000000000000000000488050000df000000",
    };
    CHECK(window(two, 2) == 2, "two layers on the primary cell");
    const char *scell[] = {
        "0b000000b0fa0100c2880402e002080200000000000000000000000488050000df000000",
        "0b000000c2fa0100c2c80402e002080400000000000000000000000488050000df000000",
    };
    CHECK(window(scell, 2) == 1, "an SCell's two layers left out");

    /* A second with nothing sent: the word is 0, dropped as a trailing zero (no rank in the app). */
    CHECK(window(NULL, 0) == -1, "nothing sent, no layers");

    if (failures == 0) printf("ul_layers_test: ok\n");
    return failures != 0;
}
