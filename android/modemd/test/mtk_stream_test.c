/*
 * mtk_stream_test.c: the MediaTek helper's raw stream (efira-mtkd.c with stream_ring.h): what levels 1 and 2 keep of
 * the log, md_monitor's traps and the classic trace; the "diag" answer; ring overrun; switching off. Runs on the
 * computer:
 *   cc -w -I android/modemd/test/host -o /tmp/mtk_stream_test android/modemd/test/mtk_stream_test.c -ldl && /tmp/mtk_stream_test
 */
#include <sys/socket.h>
#include <sys/xattr.h>
#ifndef SOCK_CLOEXEC
#define SOCK_CLOEXEC 0
#endif
#ifndef SO_PEERCRED
#define SO_PEERCRED 0
struct ucred { int pid, uid, gid; };
#define accept4(a, b, c, d) accept(a, b, c)
#endif
/* macOS getxattr takes two more arguments than Linux's. */
#define getxattr(path, name, value, size) getxattr(path, name, value, size, 0, 0)
/* A small ring, so it overruns. */
#define STREAM_BYTES 65536u
#define STREAM_REPLY 4096u
#define main helper_main
#include "../efira-mtkd.c"
#undef main

static int failures;
static void check(int ok, const char *what) { printf("%s %s\n", ok ? "ok  " : "FAIL", what); if (!ok) failures++; }

/* One "diag" answer: the JSON line and the entries after it. */
typedef struct { char line[512]; uint8_t bytes[1 << 16]; size_t n; } Reply;

static void ask(const char *line, Reply *r) {
    int sv[2];
    socketpair(AF_UNIX, SOCK_STREAM, 0, sv);
    write_stream(sv[0], line);
    close(sv[0]);
    size_t k = 0;
    char c;
    while (k + 1 < sizeof r->line && read(sv[1], &c, 1) == 1 && c != '\n') r->line[k++] = c;
    r->line[k] = 0;
    const char *b = strstr(r->line, "\"bytes\":");
    size_t want = b ? strtoul(b + 8, NULL, 10) : 0;
    r->n = 0;
    while (r->n < want) {
        ssize_t got = read(sv[1], r->bytes + r->n, want - r->n);
        if (got <= 0) break;
        r->n += (size_t)got;
    }
    close(sv[1]);
}

static long number(const Reply *r, const char *name) {
    char key[64];
    snprintf(key, sizeof key, "\"%s\":", name);
    const char *p = strstr(r->line, key);
    return p ? strtol(p + strlen(key), NULL, 10) : -999;
}

/* Splits a reply into entries: kind, length, data. */
typedef struct { int kind; uint32_t len; const uint8_t *data; } Entry;
static int entries(const Reply *r, Entry *out, int most) {
    int n = 0;
    for (size_t at = 0; at + STREAM_ENTRY <= r->n && n < most; n++) {
        uint32_t len;
        memcpy(&len, r->bytes + at + 10, 4);
        out[n] = (Entry){r->bytes[at], len, r->bytes + at + STREAM_ENTRY};
        at += STREAM_ENTRY + len;
    }
    return n;
}

/* Writes a record: u8 type, u24 length (header included), then [body]. */
static size_t record(uint8_t *at, uint8_t type, const uint8_t *body, size_t n) {
    size_t len = 4 + n;
    at[0] = type; at[1] = (uint8_t)len; at[2] = (uint8_t)(len >> 8); at[3] = (uint8_t)(len >> 16);
    memcpy(at + 4, body, n);
    return len;
}

/* Writes a frame: u32 magic, u32 length, u32 kind, u32 XOR of the three, then the payload. */
static size_t frame(uint8_t *at, uint32_t kind, const uint8_t *payload, size_t n) {
    wr32le(at, FRAME_MAGIC);
    wr32le(at + 4, (uint32_t)n);
    wr32le(at + 8, kind);
    wr32le(at + 12, FRAME_MAGIC ^ (uint32_t)n ^ kind);
    memcpy(at + 16, payload, n);
    return 16 + n;
}

int main(void) {
    ring = malloc(RING_BYTES);
    recent = calloc(RECENT, sizeof(Recent));
    rbuf = malloc(RBUF);
    otas = calloc(OTA_RING, sizeof(OtaRec));
    cbuf = malloc(CBUF);
    em_ring = calloc(EM_RING, sizeof(EmEvent));

    /* A data frame as a Dimensity's agent sends it: an ICD record, a text trace, an OTA message, an engineering
     * message, the agent's answer and a request mark. */
    uint8_t body[256];
    uint8_t payload[2048];
    size_t pn = 0;
    memset(body, 0, sizeof body);
    body[2] = 0x01; body[3] = 0x90;                               /* ICD 0x9001 at byte 6 of the record */
    size_t icd_at = pn; size_t icd_len = record(payload + pn, 0x11, body, 24); pn += icd_len;
    memset(body, 0, sizeof body);
    body[1] = 1; body[8] = 0x0E;                                  /* an indexed trace, not OTA */
    size_t text_at = pn; size_t text_len = record(payload + pn, 0x15, body, 60); pn += text_len;
    (void)text_at;
    memset(body, 0, sizeof body);
    body[1] = 1; body[4 + 4] = 0x0F;                              /* an indexed OTA trace */
    memcpy(body + 4 + 12, PEER, 4);
    body[4 + 12 + 6] = 0x5D; body[4 + 12 + 7] = 0x05;             /* channel 1373 */
    body[4 + 12 + 10] = 6;                                        /* the message: 6 bytes */
    memcpy(body + 4 + 12 + 12, "\x01\x02\x03\x04\x05\x06", 6);
    size_t ota_at = pn; size_t ota_len = record(payload + pn, 0x15, body, 4 + 12 + 12 + 6 + 2); pn += ota_len;
    memset(body, 0, sizeof body);
    body[16] = 0x44; body[17] = 0x44;                             /* message 17476 at 20 */
    size_t em_at = pn; size_t em_len = record(payload + pn, 0x13, body, 32); pn += em_len;
    memset(body, 0, sizeof body);
    pn += record(payload + pn, 0x12, body, 20);
    pn += record(payload + pn, 0x17, body, 4);
    uint8_t log[8192];
    size_t ln = frame(log, 0x10, payload, pn);
    uint8_t l1[600];
    for (size_t i = 0; i < sizeof l1; i++) l1[i] = (uint8_t)(i * 7);
    ln += frame(log + ln, 0x9610, l1, sizeof l1);

    Reply r;
    Entry e[64];

    /* Off: nothing kept, no ring. */
    feed(log, (ssize_t)ln);
    check(stream_ring == NULL, "off: no ring");

    /* Level 1: the records except the text trace, the answer and the mark, each unchanged. */
    ask("{\"cmd\":\"diag\",\"since\":0}", &r);
    check(number(&r, "level") == 1 && number(&r, "bytes") == 0, "the first \"diag\" turns the records on");
    feed(log, (ssize_t)ln);
    ask("{\"cmd\":\"diag\",\"since\":0}", &r);
    int n = entries(&r, e, 64);
    check(n == 3, "three records kept");
    check(n == 3 && e[0].kind == 0x70 && e[0].len == icd_len && !memcmp(e[0].data, payload + icd_at, icd_len), "the ICD record as it came");
    check(n == 3 && e[1].kind == 0x70 && e[1].len == ota_len && !memcmp(e[1].data, payload + ota_at, ota_len), "the message over the air as it came");
    check(n == 3 && e[2].kind == 0x70 && e[2].len == em_len && !memcmp(e[2].data, payload + em_at, em_len), "the engineering message as it came");
    check(ota_next == 3, "the message over the air still reaches the app's signalling (once each time, numbered from 1)");
    long last = number(&r, "last");

    /* Level 2: every byte as read, in the chunks it was read in. */
    ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}", &r);
    uint32_t since = (uint32_t)number(&r, "last");
    feed(log, 100);
    feed(log + 100, (ssize_t)(ln - 100));
    char line[128];
    snprintf(line, sizeof line, "{\"cmd\":\"diag\",\"since\":%u,\"all\":true}", since);
    ask(line, &r);
    n = entries(&r, e, 64);
    uint8_t joined[8192];
    size_t jn = 0;
    int bytes_only = 1;
    for (int i = 0; i < n; i++) {
        if (e[i].kind != 0x71) bytes_only = 0;
        memcpy(joined + jn, e[i].data, e[i].len);
        jn += e[i].len;
    }
    check(number(&r, "level") == 2 && n == 2 && bytes_only, "everything: the two reads, nothing else");
    check(jn == ln && !memcmp(joined, log, ln), "everything: the log byte for byte, L1's frame too");
    check(last > 0, "numbers go on");

    /* md_monitor's traps, at either level, unchanged. */
    uint8_t trap[64];
    memset(trap, 0, sizeof trap);
    trap[0] = 3; trap[1] = 20;                                    /* an engineering message of 20 bytes */
    since = (uint32_t)number(&r, "last");
    process_mdm_traps(trap, 25);
    snprintf(line, sizeof line, "{\"cmd\":\"diag\",\"since\":%u}", since);
    ask(line, &r);
    n = entries(&r, e, 64);
    check(n == 1 && e[0].kind == 0x72 && e[0].len == 25 && !memcmp(e[0].data, trap, 25), "a trap of md_monitor as it came");

    /* The classic trace (a Helio without the agent): recognised records, with their header. */
    static uint16_t ems[1] = {17476};
    em_ids = ems;
    em_id_count = 1;
    classic = 1;
    uint8_t trace[256];
    memset(trace, 0x55, sizeof trace);
    uint8_t *c = trace + 40;
    c[0] = 0x20; c[1] = 0; c[2] = 32; c[3] = 0;                   /* a primitive of 32 bytes */
    memset(c + 4, 0, 4 + 32);
    c[8 + 6] = 0x44; c[8 + 7] = 0x44;                             /* message 17476 */
    since = (uint32_t)number(&r, "last");
    feed(trace, sizeof trace);
    snprintf(line, sizeof line, "{\"cmd\":\"diag\",\"since\":%u}", since);
    ask(line, &r);
    n = entries(&r, e, 64);
    check(n == 1 && e[0].kind == 0x73 && e[0].len == 40 && !memcmp(e[0].data, c, 40), "a record found in the classic trace, its head too");
    classic = 0;

    /* The ring overwrites unread entries: the next answer reports how many were lost. */
    ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}", &r);
    since = (uint32_t)number(&r, "last");
    for (int i = 0; i < 200; i++) feed(log, (ssize_t)ln);
    snprintf(line, sizeof line, "{\"cmd\":\"diag\",\"since\":%u,\"all\":true}", since);
    ask(line, &r);
    check(number(&r, "lost") > 0, "lost counts what the ring ran over");
    check(r.n <= STREAM_REPLY + ln, "an answer is about STREAM_REPLY");

    /* Off: the ring is freed and nothing is kept afterwards. */
    ask("{\"cmd\":\"diag\",\"on\":false}", &r);
    check(stream_ring == NULL && stream_level == 0 && number(&r, "level") == 0, "on:false lets the ring go");
    feed(log, (ssize_t)ln);
    check(stream_ring == NULL, "and nothing comes after");

    printf(failures ? "%d failed\n" : "all passed\n", failures);
    return failures != 0;
}
