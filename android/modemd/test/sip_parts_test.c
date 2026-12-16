/*
 * sip_parts_test.c: the Shannon helper joins a signalling item sent in parts (common 0x06, v36) into one common 0x03
 * item, as a SIP INVITE with its SDP comes from an Exynos 5123: total, number, message id, then each part as common
 * 0x03 has it (kind 0x40, request 0x40, direction, length of its own bytes, bytes; the method code only in the first).
 * Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/sip_parts_test android/modemd/test/sip_parts_test.c && /tmp/sip_parts_test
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
static void frame(int radio, int group, int command, const uint8_t *payload, int n) {
    uint8_t f[512];
    int total = 16 + n, len1 = total - 2, len2 = len1 - 3;
    f[0] = 0x7f; f[1] = len1 & 0xff; f[2] = len1 >> 8; f[3] = 0; f[4] = len2 & 0xff; f[5] = len2 >> 8;
    f[6] = 0x34; f[7] = 0x12;
    f[8] = 0xa1; f[9] = (uint8_t)(radio << 5 | group); f[10] = (uint8_t)command;
    f[11] = 1; f[12] = 0; f[13] = 0; f[14] = 0;
    memcpy(f + 15, payload, n);
    f[15 + n] = 0x7e;
    packet(f, total);
}

/* One part: total, number, id, then kind 0x40, request 0x40, uplink, the length of [bytes], [bytes]. */
static int part(uint8_t *out, int total, int index, int id, const char *bytes, int n) {
    out[0] = (uint8_t)total; out[1] = (uint8_t)index; out[2] = (uint8_t)id;
    out[3] = 0x40; out[4] = 0x40; out[5] = 0x01; out[6] = n & 0xff; out[7] = (n >> 8) & 0xff;
    memcpy(out + 8, bytes, n);
    return 8 + n;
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

/* The item's bytes in hex, as the "l3" answer has them. */
static void hex(char *out, const uint8_t *p, int n) {
    for (int i = 0; i < n; i++) sprintf(out + 2 * i, "%02x", p[i]);
}

int main(void) {
    /* "\0\0" is the method code (INVITE), the rest the text split mid-word. */
    const char first[] = "\0\0INVITE tel:+10 SIP/2.0\r\nContent-Length: 9\r\n\r\nv=0\r\na=rtp";
    const char second[] = "map:1\r\n";
    int n1 = sizeof first - 1, n2 = sizeof second - 1;
    uint8_t p[256];
    frame(1, 0x01, 0x06, p, part(p, 2, 1, 5, first, n1));
    frame(1, 0x01, 0x06, p, part(p, 2, 2, 5, second, n2));
    /* A part of another message without its first: dropped. */
    frame(1, 0x01, 0x06, p, part(p, 2, 2, 6, second, n2));
    /* A message of one part. */
    frame(2, 0x01, 0x06, p, part(p, 1, 1, 7, "\0\0BYE", 5));

    ask_l3();
    uint8_t joined[256];
    int n = 0;
    joined[n++] = 0x40; joined[n++] = 0x40; joined[n++] = 0x01; joined[n++] = (n1 + n2) & 0xff; joined[n++] = (n1 + n2) >> 8;
    memcpy(joined + n, first, n1); n += n1;
    memcpy(joined + n, second, n2); n += n2;
    char want[600], key[700];
    hex(want, joined, n);
    snprintf(key, sizeof key, "\"r\":1,\"g\":1,\"c\":3,\"hex\":\"%s\"", want);
    CHECK(strstr(reply, key), "joined INVITE as common 0x03: %s", reply);
    CHECK(strstr(reply, "\"r\":2,\"g\":1,\"c\":3,\"hex\":\"40400105000000425945\""), "one part as it is: %s", reply);
    CHECK(!strstr(reply, "\"c\":6,"), "no part kept on its own: %s", reply);
    int messages = 0;
    for (const char *at = reply; (at = strstr(at, "\"n\":")); at++) messages++;
    CHECK(messages == 2, "two messages, got %d: %s", messages, reply);

    printf("%s\n", failures ? "FAILED" : "ok");
    return failures != 0;
}
