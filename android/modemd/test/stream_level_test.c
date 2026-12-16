/*
 * stream_level_test.c: the raw stream after a modem restart. A restart under level 2 brings level 1 once the modem's
 * DIAG is back (stream_down, stream_tick, stream_silent in diag_raw.h), told by the kernel's crash count or, without
 * one, by silence; logs without the SIM header stop counting as the modem's once it has named a SIM (decode_locked).
 * Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/stream_level_test android/modemd/test/stream_level_test.c -lm && /tmp/stream_level_test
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
#define STREAM_BYTES (1u << 16)
#define STREAM_REPLY (1u << 12)
#define main helper_main
#include "../efira-diagd.c"
#undef main

static int failures;
static void check(int ok, const char *what) { printf("%s %s\n", ok ? "ok  " : "FAIL", what); if (!ok) failures++; }

static int logs_cfg(int client, int on, uint16_t *codes, int n) { (void)client; (void)on; (void)codes; (void)n; return DCI_NO_ERROR; }
static int events_cfg(int client, int on, int *ids, int n) { (void)client; (void)on; (void)ids; (void)n; return DCI_NO_ERROR; }

static void write_count(const char *path, int n) {
    FILE *f = fopen(path, "w");
    fprintf(f, "%d\n", n);
    fclose(f);
}

/* The JSON line of the stream's answer to [request]. */
static char answer_line[1024];
static const char *ask(const char *request) {
    int p[2];
    if (pipe(p) < 0) return "";
    write_stream(p[1], request);
    close(p[1]);
    ssize_t n = read(p[0], answer_line, sizeof answer_line - 1);
    close(p[0]);
    answer_line[n > 0 ? n : 0] = 0;
    char *nl = strchr(answer_line, '\n');
    if (nl) *nl = 0;
    return answer_line;
}

/* A log as DCI hands it, with or without the header naming SIM 1. */
static int packet(uint8_t *p, uint16_t code, int tagged) {
    int at = 0;
    if (tagged) {
        uint8_t head[SIM_HEADER] = { 0x98, 1, 0, 0, 1, 0, 0, 0, 0xFF, 0xFF, 0xFF, 0xFF };
        memcpy(p, head, sizeof head);
        at = SIM_HEADER;
    }
    memset(p + at, 0, 20);
    p[at] = 20;
    p[at + 2] = (uint8_t)code;
    p[at + 3] = (uint8_t)(code >> 8);
    return at + 20;
}

int main(void) {
    diag.logs = logs_cfg; diag.events = events_cfg;
    sources[SOC].client = 5; sources[SOC].open = 1; sources[SOC].events = 1;

    /* level 2 over DCI, as the helper is started by default */
    crash_looked = 1;
    snprintf(crash_file, sizeof crash_file, "/tmp/stream_level_test_crashes");
    write_count(crash_file, 13);
    check(strstr(ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}"), "\"level\":2") && !strstr(answer_line, "\"most\"") &&
          n_extra_codes > 20000 && stream_crashes == 13, "level 2 over DCI, the crash count noted");

    /* a restart under level 2: level 1 once its DIAG is back */
    write_count(crash_file, 14);
    long t = now_ms();
    stream_tick(t + 1000);
    check(stream_most == 1 && stream_level == 2, "the crash count went up: level 1 due, the subscription left alone");
    check(strstr(ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}"), "\"most\":1") && stream_level == 2, "the app asking meanwhile changes nothing");
    stream_tick(t + 1000 + DOWN_WAIT_MS - 1);
    check(stream_level == 2, "...for 10 s");
    long asked_before = n_asked;
    stream_tick(t + 1000 + DOWN_WAIT_MS);
    check(stream_level == 1 && n_asked == asked_before + 1 && n_extra_codes < 500, "then level 1, resubscribed");
    check(strstr(ask("{\"cmd\":\"diag\",\"since\":0,\"all\":true}"), "\"level\":1") && strstr(answer_line, "\"most\":1") && stream_level == 1,
          "and level 1 it stays, whatever the app asks");
    stream_set(0);

    /* without a crash count: silence under level 2 is taken for a restart */
    stream_most = 2;
    crash_file[0] = 0;
    stream_set(2);
    check(stream_level == 2 && stream_crashes == -1, "level 2 where the kernel keeps no crash count");
    stream_silent(now_ms());
    check(stream_most == 1 && stream_level == 1, "silent: level 1 before the resubscription");
    /* with a count that stands still: just quiet */
    stream_most = 2;
    snprintf(crash_file, sizeof crash_file, "/tmp/stream_level_test_crashes");
    stream_set(2);
    stream_silent(now_ms());
    check(stream_most == 2 && stream_level == 2, "silent, the crash count unchanged: level 2 kept");
    stream_set(1);
    stream_silent(now_ms());
    check(stream_level == 1 && stream_most == 2, "silent at level 1: nothing to bring down");
    stream_set(0);
    remove("/tmp/stream_level_test_crashes");

    /* the modem's own logs keep the helper from going quiet, other processors' do not */
    uint8_t p[64];
    sim_tags = 1;
    heard_ms = 0;
    log_from(SOC, p, packet(p, 0x19DA, 0));
    check(heard_ms > 0, "before any log names its SIM: every log counts");
    heard_ms = 0;
    log_from(SOC, p, packet(p, 0xB193, 1));
    check(heard_ms > 0 && tags_seen, "a log naming SIM 1");
    heard_ms = 0;
    log_from(SOC, p, packet(p, 0x19DA, 0));
    check(heard_ms == 0, "after that, one without the header does not");

    printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures != 0;
}
