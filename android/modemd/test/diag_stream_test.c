/*
 * diag_stream_test.c: the DIAG helper's raw stream (diag_raw.h): the ring, its "diag" answers, each level's extra
 * subscription over DCI and in memory-device masks, and switching off when the app stops asking. Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/diag_stream_test android/modemd/test/diag_stream_test.c -lm && /tmp/diag_stream_test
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
/* A small ring, so it overruns. */
#define STREAM_BYTES 4096u
#define STREAM_REPLY 1024u
#define main helper_main
#include "../efira-diagd.c"
#undef main

static int failures;
static void check(int ok, const char *what) { printf("%s %s\n", ok ? "ok  " : "FAIL", what); if (!ok) failures++; }

/* libdiag's subscription calls, counted. */
static long codes_on, codes_off, events_on, events_off, calls_most;
static int logs_cfg(int client, int on, uint16_t *codes, int n) {
    (void)client; (void)codes;
    if (n > calls_most) calls_most = n;
    if (on) codes_on += n; else codes_off += n;
    return DCI_NO_ERROR;
}
static int events_cfg(int client, int on, int *ids, int n) {
    (void)client; (void)ids;
    if (on) events_on += n; else events_off += n;
    return DCI_NO_ERROR;
}

/* Answers 0x73 operation 1 (last log item per equipment id) and 0x81 (event count). */
static int dci_answer(int client, unsigned char *req, int n, unsigned char *buf, int size, void (*done)(unsigned char *, int, void *), void *data) {
    (void)client; (void)n; (void)buf; (void)size;
    unsigned char rsp[12 + 64];
    memset(rsp, 0, sizeof rsp);
    if (req[0] == 0x73) {
        rsp[0] = 0x73;
        rsp[4] = 1;
        uint32_t last[16] = { [0xB] = 0x9FF, [0x5] = 0x2FF, [0x1] = 0xA00 };
        memcpy(rsp + 12, last, sizeof last);
        done(rsp, sizeof rsp, data);
    } else if (req[0] == 0x81) {
        rsp[0] = 0x81;
        rsp[4] = 0x10; rsp[5] = 0x0D;        /* 3344 events */
        done(rsp, 6, data);
    }
    return DCI_NO_ERROR;
}

/* A modem that answers no command (over DCI the kernel keeps the masks). */
static int dci_silent(int client, unsigned char *req, int n, unsigned char *buf, int size, void (*done)(unsigned char *, int, void *), void *data) {
    (void)client; (void)req; (void)n; (void)buf; (void)size; (void)done; (void)data;
    return 1000;
}

/* Sends one "diag" request; keeps the answer's JSON line and its bytes. */
static char line[512];
static uint8_t body[1 << 16];
static size_t body_n;
static void ask(const char *request) {
    int pair[2];
    socketpair(AF_UNIX, SOCK_STREAM, 0, pair);
    write_stream(pair[0], request);
    close(pair[0]);
    size_t n = 0;
    char c;
    while (read(pair[1], &c, 1) == 1 && c != '\n' && n + 1 < sizeof line) line[n++] = c;
    line[n] = 0;
    body_n = 0;
    ssize_t k;
    while ((k = read(pair[1], body + body_n, sizeof body - body_n)) > 0) body_n += (size_t)k;
    close(pair[1]);
}
static long key(const char *name) {
    char k[40];
    snprintf(k, sizeof k, "\"%s\":", name);
    const char *at = strstr(line, k);
    return at ? strtol(at + strlen(k), NULL, 10) : -999;
}

/* Feeds a log of [size] bytes with [code] and first payload byte [mark]. */
static void a_log(uint16_t code, int size, uint8_t mark, int sim_number) {
    uint8_t p[600];
    memset(p, 0, sizeof p);
    p[0] = (uint8_t)size; p[1] = (uint8_t)(size >> 8);
    p[2] = (uint8_t)code; p[3] = (uint8_t)(code >> 8);
    p[12] = mark;
    pthread_mutex_lock(&lock);
    decode_locked(sim_number, 1, p, size);
    pthread_mutex_unlock(&lock);
}

int main(void) {
    int sorted = 1;
    for (int i = 1; i < NCODES; i++) if (CODES[i] <= CODES[i - 1]) sorted = 0;
    check(sorted, "CODES ascending, as the lookups take them");
    sorted = 1;
    for (int i = 1; i < N_STANDARD_CODES; i++) if (STANDARD_CODES[i] <= STANDARD_CODES[i - 1]) sorted = 0;
    for (int i = 1; i < N_STANDARD_EVENTS; i++) if (STANDARD_EVENTS[i] <= STANDARD_EVENTS[i - 1]) sorted = 0;
    check(sorted && N_STANDARD_CODES == 412 && N_STANDARD_EVENTS == 452, "level 1's lists: 412 codes, 452 events, ascending");

    diag.logs = logs_cfg; diag.events = events_cfg; dci_send = dci_answer;
    sources[SOC].client = 5; sources[SOC].open = 1; sources[SOC].events = 1;

    a_log(0xB193, 40, 1, 1);
    check(stream_ring == NULL && stream_seq == 0, "off: nothing kept, no ring");

    /* Level 1: its fixed codes and events on top of the helper's own. */
    int own = 0, own_events = 0, own_below = 0;
    for (int i = 0; i < N_STANDARD_CODES; i++) if (in_codes(STANDARD_CODES[i]) >= 0) own++;
    /* The helper's own events within level 1 (3475 is not) and below the fake modem's 3344. */
    for (int i = 0; i < N_STANDARD_EVENTS; i++) if (in_events(STANDARD_EVENTS[i])) own_events++;
    for (int i = 0; i < NEVENTS; i++) if (EVENT_IDS[i] < 3344) own_below++;
    ask("{\"cmd\":\"diag\",\"since\":0}");
    check(key("level") == 1 && key("bytes") == 0 && key("last") == 0, "the first ask: level 1, nothing yet");
    check(codes_on == N_STANDARD_CODES - own && events_on == N_STANDARD_EVENTS - own_events && calls_most <= STREAM_BATCH,
          "level 1 adds the codes and events the helper does not ask itself, in batches");

    a_log(0xB193, 40, 1, 1);
    a_log(0xB821, 60, 2, 2);
    ask("{\"cmd\":\"diag\",\"since\":0}");
    check(key("last") == 2 && key("lost") == 0 && body_n == 2 * STREAM_ENTRY + 100, "two logs: two entries");
    check(body[0] == 0x10 && body[1] == 1 && le32(body + 10) == 40 && body[STREAM_ENTRY + 12] == 1 &&
          body[STREAM_ENTRY + 40] == 0x10 && body[STREAM_ENTRY + 41] == 2 && body[2 * STREAM_ENTRY + 40 + 12] == 2,
          "an entry: kind, SIM, length, the log from its length field");
    ask("{\"cmd\":\"diag\",\"since\":2}");
    check(key("last") == 2 && body_n == 0 && strstr(line, "\"more\":false"), "asked again: nothing new");

    /* A reply holds about STREAM_REPLY bytes and flags that more follows. */
    for (int i = 0; i < 10; i++) a_log(0xB0C0, 200, (uint8_t)(10 + i), 1);
    ask("{\"cmd\":\"diag\",\"since\":2}");
    long last = key("last");
    check(last > 2 && last < 12 && strstr(line, "\"more\":true") && body_n <= STREAM_REPLY, "a reply's share, and more after it");
    ask("{\"cmd\":\"diag\",\"since\":0}");   /* from the oldest kept entry, not the cursor */
    check(key("lost") == 0 && body[STREAM_ENTRY + 12] == 1, "since 0: from the oldest kept");

    /* The ring overwrites entries the app has not read: they count as lost. */
    for (int i = 0; i < 40; i++) a_log(0xB0C0, 200, (uint8_t)(50 + i), 1);
    ask("{\"cmd\":\"diag\",\"since\":12}");
    check(key("lost") > 0 && key("lost") + 12 + 1 == (long)stream_first, "overrun: the entries lost are counted");

    /* A log larger than a reply still goes, alone. */
    a_log(0xB0C0, 590, 99, 1);
    uint32_t newest = stream_seq;
    char ask_newest[64];
    snprintf(ask_newest, sizeof ask_newest, "{\"cmd\":\"diag\",\"since\":%u}", newest - 1);
    ask(ask_newest);
    check(key("last") == (long)newest && body_n == STREAM_ENTRY + 590, "one entry at least, whatever its size");

    uint8_t ev[22 + 12] = { 0x98, 0x01, 0, 0, 2, 0, 0, 0, 0xFE, 0xFF, 0xFF, 0xFF };
    ev[12] = 10; ev[13] = 0;               /* libdiag's length in front of the event: id and time */
    ev[14] = 0x34; ev[15] = 0x02;          /* id 564, no payload */
    event_from(SOC, ev, 24);
    ask(ask_newest);
    snprintf(ask_newest, sizeof ask_newest, "{\"cmd\":\"diag\",\"since\":%u}", newest);
    ask(ask_newest);
    check(body_n == STREAM_ENTRY + 10 && body[0] == 0x60 && body[1] == 2 && body[STREAM_ENTRY] == 0x34, "an event: kind 0x60, its SIM, from its id");

    /* A modem restart resubscribes the extra codes too. */
    long before_on = codes_on, before_off = codes_off;
    subscribe_again();
    check(codes_on - before_on == NCODES + n_extra_codes && codes_off - before_off == NCODES + n_extra_codes, "sent again: with the extra codes");

    /* Memory-device masks read the shared page. */
    stream_share();
    stream_shared->level = stream_level;
    check(md_extra(0xB0E0) && !md_extra(0xB0E8) && md_extra_last(0xD) == 0x11D, "MD masks: level 1's codes");

    /* Level 2: everything the modem says it has. */
    codes_on = codes_off = events_on = events_off = 0;
    ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}");
    check(key("level") == 2, "level 2 when asked");
    int ranged = 0;
    for (int i = 0; i < NCODES; i++) {
        int e = CODES[i] >> 12, item = CODES[i] & 0xFFF;
        if ((e == 0xB && item <= 0x9FF) || (e == 0x5 && item <= 0x2FF) || (e == 0x1 && item <= 0xA00)) ranged++;
    }
    check(codes_off == N_STANDARD_CODES - own && codes_on == 0xA00 + 0x300 + 0xA01 - ranged, "level 2: level 1's extras out, the modem's whole ranges in");
    check(n_extra_events == 3344 - own_below && events_on == n_extra_events, "level 2: every event it has a bit for");
    check(md_extra(0x52F0) && md_extra(0x1A00) && !md_extra(0x1A01) && !md_extra(0xC000) && md_extra_last(0xB) == 0x9FF, "MD masks: the modem's ranges");

    /* No answer to either query over DCI (as on an X52): each radio's whole range, every event. */
    ask("{\"cmd\":\"diag\",\"on\":false}");
    dci_send = dci_silent;
    ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}");
    check(key("level") == 2 && n_extra_codes == 6 * 4096 - NCODES && n_extra_events == ALL_EVENTS_MOST - NEVENTS,
          "no answer: 0x1, 0x4, 0x5, 0x7, 0xB and 0xD whole, all events");
    check(md_extra(0xD7FF) && md_extra(0x4000) && !md_extra(0x2000) && !md_extra(0xC123), "MD masks: the whole ranges");

    /* Off on the app's request, and when it stops asking. */
    codes_off = 0;
    ask("{\"cmd\":\"diag\",\"on\":false}");
    check(key("level") == 0 && stream_ring == NULL && codes_off > 0 && n_extra_codes == 0, "off: the extras out, the ring freed");
    ask("{\"cmd\":\"diag\",\"since\":0}");
    stream_asked_ms = now_ms() - STREAM_IDLE_MS - 1;
    stream_idle(now_ms());
    check(stream_level == 0 && stream_ring == NULL, "not asked for a while: off");

    printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures != 0;
}
