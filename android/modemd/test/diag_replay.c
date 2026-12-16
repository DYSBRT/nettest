/*
 * diag_replay.c: replays log packets through the DIAG helper's readers on the computer and prints the resulting stats,
 * to check that a change to a reader or to a diag_layouts.h table changes only what it should.
 *
 * Input, one line each:
 *   <log code, hex> <sim> <payload, hex>    a log, as libdiag would hand it over
 *   stats <sim>                             prints that SIM's "stats" answer
 *   tick <ms>                               moves the helper's clock on
 *
 * test/diag_vectors.txt holds made-up packets of every log and version the helper decodes (made by
 * test/diag_vectors.py), test/diag_vectors.out the expected output. Build, run and compare (in android/modemd):
 *   cc -w -I test/host -o /tmp/diag_replay test/diag_replay.c -lm
 *   /tmp/diag_replay < test/diag_vectors.txt | cmp - test/diag_vectors.out && echo same
 * With -fsanitize=address,undefined a reader that reads past a log's end is caught too: each packet gets a buffer of
 * exactly its size. To compare with other sources (an earlier commit, say), build a second binary with
 * -DHELPER_SOURCE='"/path/to/efira-diagd.c"' and diff the two outputs.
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
/* The helper runs on the test's clock: each read advances it 1 ms, "tick" by the given amount. */
static long long replay_ms = 1000000;
static int replay_clock(int id, struct timespec *t) { (void)id; replay_ms += 1; t->tv_sec = replay_ms / 1000; t->tv_nsec = replay_ms % 1000 * 1000000; return 0; }
#define clock_gettime(id, t) replay_clock(id, t)
#define main helper_main
#ifndef HELPER_SOURCE
#define HELPER_SOURCE "../efira-diagd.c"
#endif
#include HELPER_SOURCE
#undef main
#undef clock_gettime

int main(void) {
    static char line[140000], out[262144];
    while (fgets(line, sizeof line, stdin)) {
        if (!strncmp(line, "stats ", 6)) {
            write_stats(out, sizeof out, atoi(line + 6));
            /* The version belongs to the build, not to a reader: blanked so the expected output stays valid. */
            char *version = strstr(out, "\"version\":\""), *end = version ? strchr(version + 11, '"') : NULL;
            if (end) memmove(version + 11, end, strlen(end) + 1);
            puts(out);
            continue;
        }
        if (!strncmp(line, "tick ", 5)) { replay_ms += atoll(line + 5); continue; }
        unsigned code; int sim, used = 0;
        if (sscanf(line, "%x %d %n", &code, &sim, &used) < 2 || !used) continue;
        const char *hex = line + used;
        int n = 0;
        while (hex[2 * n] && hex[2 * n + 1] && hex[2 * n] != '\n' && n < 65536) n++;
        uint8_t *f = malloc((size_t)n + 12);          /* exactly the log: 12-byte header and payload */
        for (int i = 0; i < n; i++) { unsigned v = 0; sscanf(hex + 2 * i, "%2x", &v); f[12 + i] = (uint8_t)v; }
        f[0] = (uint8_t)(n + 12); f[1] = (uint8_t)((n + 12) >> 8);
        f[2] = (uint8_t)code; f[3] = (uint8_t)(code >> 8);
        memset(f + 4, 0, 8);
        pthread_mutex_lock(&lock);
        decode_locked(sim, 1, f, n + 12);
        pthread_mutex_unlock(&lock);
        free(f);
    }
    return 0;
}
