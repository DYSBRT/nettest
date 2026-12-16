/*
 * subscribe_again_test.c: the DIAG helper re-sends its subscription while nothing arrives, backing off, and returns to
 * the usual pace once something arrives (quiet_due(), subscribe_again() in efira-diagd.c). Runs on the computer:
 *   cc -w -I android/modemd/test/host -o /tmp/subscribe_again_test android/modemd/test/subscribe_again_test.c -lm && /tmp/subscribe_again_test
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
#define main helper_main
#include "../efira-diagd.c"
#undef main

static char calls[256];
static int fails;
static int logs_cfg(int client, int on, uint16_t *codes, int n) { char s[16]; snprintf(s, sizeof s, "L%d%c", client, on ? '+' : '-'); strcat(calls, s); return on && fails ? 1000 : DCI_NO_ERROR; }
static int events_cfg(int client, int on, int *ids, int n) { char s[16]; snprintf(s, sizeof s, "E%d%c", client, on ? '+' : '-'); strcat(calls, s); return DCI_NO_ERROR; }

static int failures;
static void check(int ok, const char *what) { printf("%s %s\n", ok ? "ok  " : "FAIL", what); if (!ok) failures++; }

/* Fills [at] with the re-send times in [from, from + span], relative to [from] (the helper checks every 500 ms). */
static int due_times(long from, long span, long *at) {
    int n = 0;
    for (long t = from; t <= from + span; t += 500) if (quiet_due(t)) at[n++] = t - from;
    return n;
}

int main(void) {
    long at[64];
    heard_ms = 100000;
    int n = due_times(100000, 520000, at);
    check(n == 7 && at[0] == 8000 && at[1] == 24000 && at[2] == 56000 && at[3] == 120000 && at[4] == 240000 && at[5] == 360000 && at[6] == 480000,
          "silence: after 8 s, then 16, 32, 64 and 120 s later, no more rarely");
    heard_ms = 700000;
    n = due_times(700000, 10000, at);
    check(n == 1 && at[0] == 8000, "something came: 8 s again");
    heard_ms = 800000;
    n = 0;
    for (long t = 800000; t < 900000; t += 500) { if (t % 2500 == 0) heard_ms = t; n += quiet_due(t); }
    check(n == 0, "an idle phone's paging cycles: never");

    calls[0] = 0;
    check(!subscribe_again() && !calls[0], "before the library is there: nothing");
    diag.logs = logs_cfg; diag.events = events_cfg;
    sources[SOC].client = 5; sources[EXTERNAL].client = 6; sources[SOC].open = 1; sources[SOC].events = 1;
    check(subscribe_again() && !strcmp(calls, "L5-E5-L5+E5+"), "off and on, the logs and the events");
    calls[0] = 0; sources[SOC].events = 0;
    check(subscribe_again() && !strcmp(calls, "L5-L5+"), "without the events where they were refused");
    calls[0] = 0; sources[SOC].open = 0; sources[EXTERNAL].open = 1; sources[EXTERNAL].events = 1;
    check(subscribe_again() && !strcmp(calls, "L6-E6-L6+E6+"), "an external modem's client");
    fails = 1;
    check(!subscribe_again() && n_asked == 4, "a refusal is told");
    printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures != 0;
}
