/*
 * older_slot_test.c: the Shannon helper's reading of NR slot records from the older interface (v33; older_widen(),
 * sched_record() in efira-sdmd.c). Records from an Exynos 2200 (ICD 7.00) in SA on vodafone.de, n3 plus an
 * n78 SCell: records 5, 6 and 3 are four bytes shorter than the newer interface's, the word at 4 is the carrier mark
 * (0 PCell, 5 SCell), and 1 has no head. Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/older_slot_test android/modemd/test/older_slot_test.c && /tmp/older_slot_test
 * Given a file of stream frames ([u64 ms][u32 length][frame] each), it replays the file
 * through the helper's packet() and prints each carrier's assignments, RBs and Mbit/s per second; a second file name
 * receives the helper's items after each second, for the app's decoder.
 */
#include <sys/socket.h>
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

static void feed(const char *hex) {
    uint8_t b[64];
    int n = unhex(hex, b);
    uint32_t id = rd32(b);
    if (id == 1) nr_power_record(0, b, n); else sched_record(0, id, b, n);
}

static const Item *item(int number) {
    for (int i = 0; i < item_count; i++) if (items[i].key == ((0 << 16) | (0x83 << 8) | number)) return &items[i];
    return NULL;
}

static uint32_t word(const Item *it, int at) {
    uint8_t w[4] = {0};
    for (int i = 0; it && i < 4; i++) if (at + i < it->len) w[i] = it->data[at + i];
    return rd32(w);
}

/* Writes the helper's items as a "state" answer would: "T ms", then "I radio group command age hex" per item. Ages
 * count in stream time, a second at a time (the helper itself stamps items by the clock). */
static void dump_items(FILE *out, int64_t ms, int64_t window_began) {
    static int64_t changed[MAX_ITEMS];
    fprintf(out, "T %lld\n", (long long)ms);
    for (int i = 0; i < item_count; i++) {
        const Item *it = &items[i];
        if (it->at >= window_began || !changed[i]) changed[i] = ms;
        fprintf(out, "I %d %d %d %lld ", it->key >> 16, (it->key >> 8) & 0xff, it->key & 0xff, (long long)(ms - changed[i]));
        for (int k = 0; k < it->len; k++) fprintf(out, "%02x", it->data[k]);
        fprintf(out, "\n");
    }
}

/* Replays the stream through packet(), a line per second; with [items_path], dumps the items after each second. */
static int replay(const char *path, const char *items_path) {
    FILE *f = fopen(path, "rb");
    if (!f) { perror(path); return 1; }
    FILE *held = items_path ? fopen(items_path, "w") : NULL;
    int64_t window_began = mono_ms();
    static uint8_t frame[70000];
    int64_t first = 0, turned = 0;
    uint64_t grants[NR_CCS] = {0};
    for (;;) {
        uint8_t head[12];
        if (fread(head, 1, 12, f) != 12) break;
        int64_t ms = 0;
        for (int i = 7; i >= 0; i--) ms = (ms << 8) | head[i];
        uint32_t n = rd32(head + 8);
        if (n > sizeof frame || fread(frame, 1, n, f) != n) break;
        if (!first) { first = turned = ms; sched_turn(ms); }
        if (ms - turned >= 1000) {
            sched_turn(ms);
            turned = ms;
            const Item *cc = item(8);
            printf("%4d s", (int)((ms - first) / 1000));
            for (int k = 0; cc && k < NR_CCS; k++) {
                int at = 4 + 4 * 13 * k;
                uint32_t n5 = word(cc, at), rbs = word(cc, at + 4), blocks = word(cc, at + 32), bad = word(cc, at + 40), kbit = word(cc, at + 44);
                grants[k] += n5;
                if (n5 || blocks) printf("  cc%d: %4u grants %5.1f RB %4u blocks %3u bad %6.1f Mbit/s", k, n5, n5 ? (double)rbs / n5 : 0.0, blocks, bad, kbit / 1000.0);
            }
            const Item *up = item(2);
            if (up && word(up, 4)) printf("  up: %u grants", word(up, 4));
            printf("\n");
            if (held) { dump_items(held, ms - first, window_began); window_began = mono_ms(); }
        }
        packet(frame, (int)n);
    }
    fclose(f);
    if (held) fclose(held);
    printf("assignments by carrier:");
    for (int k = 0; k < NR_CCS; k++) printf(" %llu", (unsigned long long)grants[k]);
    printf("\n");
    return 0;
}

int main(int argc, char **argv) {
    if (argc > 1) return replay(argv[1], argc > 2 ? argv[2] : NULL);

    int64_t second = 1000;
    sched_turn(second);   /* the first call only starts the window */
    /* PCell (n3, 20 MHz): 106, 82 and 106 RB at MCS 17, 16 and 16, 64QAM; its blocks decoded, on two layers. */
    feed("05000000000000004181961991ff1f003100041080000000ab011800");
    feed("05000000000000004181961991fc0f0010000610800000004b011800");
    feed("05000000000000004181961991ff1f001000071080000000ab011800");
    feed("060000000000000083c0000048800100ff0f0000000000000000000000000000000000001000000002000000eb000000");
    feed("0600000000000000c4c0000058c00100ff3f0000000000000000000000000000000000001100000002000000eb000000");
    /* SCell (n78, 80 MHz), mark 5: 217, 169 and 217 RB at MCS 19, 19 and 18, 64QAM; two blocks decoded. */
    feed("05000000050000004181961991ff1f0033000a1fc801000067031800");
    feed("05000000050000004181961991ff030233000c10c0010000a7021800");
    feed("05000000050000004181961991ff1f0032000e10d001000067031800");
    feed("060000000500000048c1400088900300ffffff0f0000000000000000000000000000000012000000020000005e000000");
    feed("060000000500000089c1200068d00200ffff3f000000000000000000000000000000000013000000020000005e000000");
    /* Three uplink grants: MCS 25, 17 and 12. */
    feed("030000000000000041819619a07200041900010000000004");
    feed("030000000000000041819619a0ef000c1131010080010004");
    feed("030000000000000041819619a06d07040c02010000000004");
    /* Debug statistics: one with PUSCH 20 dBm and PUCCH 1 dBm, one with no power (0xFF). */
    feed("0100000004fb0501010000000c000000ff00ff001400ff000100ff00ff00ff00170000000f0000001200000002000000");
    feed("0100000003ff0001010000000b000000ff00ff00ff00ff00ff00ff00ff00ff00ff000000110000000000000002000000");
    second += 1000;
    sched_turn(second);

    const Item *down = item(1), *cc = item(8), *up = item(2), *power = item(6);
    CHECK(down && cc && up && power, "items missing");
    if (!down || !cc || !up || !power) return 1;
    /* Totals: six assignments, 899 RB, no failed block, three of the assignments on the PCell. */
    CHECK(word(down, 4) == 6, "assignments %u", word(down, 4));
    CHECK(word(down, 8) == 106 + 82 + 106 + 217 + 169 + 217, "RB sum %u", word(down, 8));
    CHECK(word(down, 12) == 17 + 16 + 16 + 19 + 19 + 18, "MCS sum %u", word(down, 12));
    CHECK(word(down, 24) == 6 && word(down, 28) == 0, "64QAM %u 256QAM %u", word(down, 24), word(down, 28));
    CHECK(word(down, 36) == 4 && word(down, 44) == 0, "blocks %u failed %u", word(down, 36), word(down, 44));
    CHECK(word(down, 40) == 8, "layers summed %u", word(down, 40));
    CHECK(word(down, 52) == 3, "the primary cell's assignments %u", word(down, 52));
    /* By carrier: PCell in place 0, mark 5 in place 1 (the first other mark seen). */
    const int P = 4, S = 4 + 4 * 13;
    CHECK(word(cc, P) == 3 && word(cc, P + 4) == 106 + 82 + 106, "primary %u assignments, %u RB", word(cc, P), word(cc, P + 4));
    CHECK(word(cc, S) == 3 && word(cc, S + 4) == 217 + 169 + 217, "SCell %u assignments, %u RB", word(cc, S), word(cc, S + 4));
    CHECK(word(cc, P + 32) == 2 && word(cc, S + 32) == 2, "blocks %u and %u", word(cc, P + 32), word(cc, S + 32));
    /* 98376 + 114776 and 233608 + 184424 bits, in whole kbit per block. */
    CHECK(word(cc, P + 44) == 98 + 114, "primary kbit %u", word(cc, P + 44));
    CHECK(word(cc, S + 44) == 233 + 184, "SCell kbit %u", word(cc, S + 44));
    CHECK(word(cc, S + 4 * 13) == 0, "a third carrier's assignments %u", word(cc, S + 4 * 13));
    CHECK(word(up, 4) == 3 && word(up, 8) == 3 && word(up, 12) == 25 + 17 + 12, "grants %u, of them new %u, MCS sum %u", word(up, 4), word(up, 8), word(up, 12));
    /* Power: PUSCH 20 once, PUCCH 1 once, no SRS. */
    CHECK(word(power, 4) == 1 && word(power, 8) == 20 && word(power, 12) == 20, "PUSCH %u / %u / %u", word(power, 4), word(power, 8), word(power, 12));
    CHECK(word(power, 16) == 1 && word(power, 20) == 1, "PUCCH %u / %u", word(power, 16), word(power, 20));
    CHECK(word(power, 28) == 0, "SRS %u", word(power, 28));

    /* The newer interface's 32-byte assignment still reads right: the carrier in place 1 (byte 4 = 2). */
    feed("050000000200000000000000598195161100100000000610c000000023000800");
    second += 1000;
    sched_turn(second);
    cc = item(8);
    CHECK(word(cc, S) == 1 && word(cc, S + 4) == 8 && word(cc, P) == 0, "a Pixel's assignment: SCell %u, %u RB; primary %u", word(cc, S), word(cc, S + 4), word(cc, P));

    printf(failures ? "%d FAILED\n" : "older_slot_test: ok\n", failures);
    return failures ? 1 : 0;
}
