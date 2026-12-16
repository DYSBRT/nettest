/*
 * tick_test.c: the Shannon helper passes on the modem's timestamp of a signalling packet (v34): the u32 after the
 * command in the SDM header, as "k" of each message in the "l3" answer; a fragmented RRC message gets its last
 * fragment's. Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/tick_test android/modemd/test/tick_test.c && /tmp/tick_test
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

/* Feeds a frame as the modem port gives it: 7F, lengths, stamp, A1, radio and group, command, time, payload, 7E. */
static void frame(int radio, int group, int command, uint32_t tick, const uint8_t *payload, int n) {
    uint8_t f[256];
    int total = 16 + n, len1 = total - 2, len2 = len1 - 3;
    f[0] = 0x7f; f[1] = len1 & 0xff; f[2] = len1 >> 8; f[3] = 0; f[4] = len2 & 0xff; f[5] = len2 >> 8;
    f[6] = 0x34; f[7] = 0x12;
    f[8] = 0xa1; f[9] = (uint8_t)(radio << 5 | group); f[10] = (uint8_t)command;
    f[11] = tick & 0xff; f[12] = (tick >> 8) & 0xff; f[13] = (tick >> 16) & 0xff; f[14] = tick >> 24;
    memcpy(f + 15, payload, n);
    f[15 + n] = 0x7e;
    packet(f, total);
}

static char reply[65536];

static void ask_l3(void) {
    int fds[2];
    if (pipe(fds) != 0) { failures++; return; }
    answer(fds[1], "{\"cmd\":\"l3\",\"since\":0}");
    close(fds[1]);
    int got = 0, n;
    while ((n = read(fds[0], reply + got, sizeof reply - 1 - got)) > 0) got += n;
    reply[got] = 0;
    close(fds[0]);
}

int main(void) {
    /* LTE RRC (LTE 0x52): channel, direction, length 2, the PDU. */
    const uint8_t rrc[] = {0x04, 0x00, 0x02, 0x00, 0x28, 0x02};
    frame(1, 0x02, 0x52, 0x12345678u, rrc, sizeof rrc);
    /* NR RRC in two fragments (common 0x08): total, number, message id, channel, direction, length, bytes. */
    const uint8_t first[] = {2, 1, 9, 3, 0, 2, 0, 0xaa, 0xbb};
    const uint8_t second[] = {2, 2, 9, 3, 0, 1, 0, 0xcc};
    frame(2, 0x01, 0x08, 1000u, first, sizeof first);
    frame(2, 0x01, 0x08, 1033u, second, sizeof second);
    /* Near the top of the clock: a u32, not negative. */
    frame(1, 0x02, 0x52, 0xfffffffeu, rrc, sizeof rrc);

    ask_l3();
    CHECK(strstr(reply, "\"n\":1,") && strstr(reply, "\"k\":305419896,\"r\":1,\"g\":2,\"c\":82,\"hex\":\"040002002802\""), "LTE RRC's tick: %s", reply);
    CHECK(strstr(reply, "\"k\":1033,\"r\":2,\"g\":1,\"c\":8,\"hex\":\"01010903000300aabbcc\""), "joined NR RRC: the last fragment's tick: %s", reply);
    CHECK(!strstr(reply, "\"k\":1000,"), "the first fragment's tick is not the message's: %s", reply);
    CHECK(strstr(reply, "\"k\":4294967294,"), "a tick at the top of the clock: %s", reply);

    printf("%s\n", failures ? "FAILED" : "ok");
    return failures != 0;
}
