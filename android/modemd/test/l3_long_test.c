/*
 * l3_long_test.c: the signalling ring keeps an RRC segment longer than 8192 bytes whole (diag_keep.h, efira-54); an X85
 * logs its NR and LTE capabilities in two segments, the first of 9031 bytes. Also: a reply of 48 such logs, and a log
 * longer than L3_MAX, cut with its true length in "len". Runs on the computer (in android/modemd):
 *   cc -w -I test/host -o /tmp/l3_long_test test/l3_long_test.c -lm && /tmp/l3_long_test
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

static int failures;
static void check(int ok, const char *what) {
    printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

/* Returns write_l3's whole reply after [since]. */
static char *reply(uint32_t since, size_t *size) {
    FILE *f = tmpfile();
    write_l3(fileno(f), since);
    fflush(f);
    long n = ftell(f);
    rewind(f);
    char *out = malloc((size_t)n + 1);
    *size = fread(out, 1, (size_t)n, f);
    out[*size] = 0;
    fclose(f);
    return out;
}

/* Counts the occurrences of [what] in [s]. */
static int count(const char *s, const char *what) {
    int n = 0;
    for (const char *p = strstr(s, what); p; p = strstr(p + 1, what)) n++;
    return n;
}

/* Returns the length of the first "hex" value in [s]. */
static size_t hex_length(const char *s) {
    const char *p = strstr(s, "\"hex\":\"");
    if (!p) return 0;
    p += 7;
    return (size_t)(strchr(p, '"') - p);
}

int main(void) {
    static uint8_t log[20000];
    for (size_t i = 0; i < sizeof log; i++) log[i] = (uint8_t)i;
    size_t size;

    /* The first segment of the X85's capabilities: 9031 bytes, kept whole. */
    pthread_mutex_lock(&lock);
    l3_keep(0xB821, 1, log, 9031);
    pthread_mutex_unlock(&lock);
    char *one = reply(0, &size);
    check(strstr(one, "\"len\":9031") != NULL, "the segment's true length");
    check(hex_length(one) == 2 * 9031, "the segment whole, not cut at 8192");
    check(strstr(one, "\"last\":1}") != NULL, "the next to ask for");
    free(one);

    /* Longer than L3_MAX: cut, with the true length in "len". */
    pthread_mutex_lock(&lock);
    l3_keep(0xB821, 1, log, 20000);
    pthread_mutex_unlock(&lock);
    char *cut = reply(1, &size);
    check(strstr(cut, "\"len\":20000") != NULL && hex_length(cut) == 2 * L3_MAX, "a log longer than L3_MAX is cut there");
    free(cut);

    /* 60 segments plus one short message: a reply takes 48, each whole; the rest comes in the next one. */
    pthread_mutex_lock(&lock);
    for (int i = 0; i < 60; i++) l3_keep(0xB821, 1, log, i == 10 ? 2 : 9031);
    pthread_mutex_unlock(&lock);
    char *many = reply(2, &size);
    check(count(many, "\"n\":") == L3_REPLY, "a reply takes L3_REPLY logs");
    check(count(many, "\"len\":9031") == L3_REPLY - 1 && count(many, "\"len\":2,") == 1, "each with its own length");
    check(strstr(many, "\"last\":50}") != NULL, "the rest after the 48th");
    check(size > (size_t)(L3_REPLY - 1) * 2 * 9031 && many[size - 1] == '\n', "all their bytes, one line");
    free(many);
    char *rest = reply(50, &size);
    check(count(rest, "\"n\":") == 12 && strstr(rest, "\"last\":62}") != NULL, "the rest in the next reply");
    free(rest);

    /* Nothing new: an empty list. */
    char *none = reply(62, &size);
    check(strcmp(none, "{\"ok\":true,\"msgs\":[],\"last\":62}\n") == 0, "nothing new");
    free(none);

    printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures != 0;
}
