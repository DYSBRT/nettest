/* A fake md_monitor (a Helio's): session, receiver, subscriptions and traps as the README's "md_monitor" section
 * describes them. Logs each call to stderr; test/mtkd/run.sh runs efira-mtkd against it. GPL-3.0.
 *   fake_monitor <abstract socket> */
#include <pthread.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

static char receiver[64];
static void w16(uint8_t *p, unsigned v) { p[0] = v; p[1] = v >> 8; }
static void w32(uint8_t *p, uint32_t v) { w16(p, v); w16(p + 2, v >> 16); }

static int abstract(const char *name, int server) {
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    struct sockaddr_un a;
    memset(&a, 0, sizeof a);
    a.sun_family = AF_UNIX;
    memcpy(a.sun_path + 1, name, strlen(name));
    socklen_t n = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + strlen(name));
    if (server ? bind(fd, (struct sockaddr *)&a, n) < 0 || listen(fd, 2) < 0 : connect(fd, (struct sockaddr *)&a, n) < 0) { perror(name); return -1; }
    return fd;
}

static void *traps(void *unused) {
    (void)unused;
    int fd = abstract(receiver, 0);
    for (int i = 0; fd >= 0 && i < 100; i++) {
        uint8_t em[64] = {0}, ota[24] = {0}, f[10 + 5 + 64 + 5 + 24];
        w16(em, 753); w16(em + 6, 16370); w32(em + 24, 249);
        w32(ota, 0x01000123); w16(ota + 6, 664); w16(ota + 12, 4); w16(ota + 14, 701); w16(ota + 18, 4);
        static const uint8_t sib[4] = {0x60, 0x00, 0xAA, 0xBB};
        memcpy(ota + 20, sib, 4);
        w32(f, 0xF4E8CDAE); w16(f + 4, 0xCAAC); w32(f + 6, sizeof f - 10);
        uint8_t *p = f + 10;
        *p = 3; w32(p + 1, sizeof em); memcpy(p + 5, em, sizeof em); p += 5 + sizeof em;
        *p = 2; w32(p + 1, sizeof ota); memcpy(p + 5, ota, sizeof ota);
        if (write(fd, f, sizeof f) != (ssize_t)sizeof f) break;
        usleep(500000);
    }
    return NULL;
}

static int all(int fd, void *p, size_t n) {
    size_t at = 0;
    while (at < n) { ssize_t k = read(fd, (char *)p + at, n - at); if (k <= 0) return -1; at += (size_t)k; }
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) return 2;
    signal(SIGPIPE, SIG_IGN);
    int s = abstract(argv[1], 1);
    for (;;) {
        int c = accept(s, NULL, NULL);
        if (c < 0) return 1;
        uint8_t h[10];
        static char json[65536];
        while (all(c, h, 10) == 0) {
            uint32_t n = h[6] | h[7] << 8;
            if (n >= sizeof json || all(c, json, n)) break;
            json[n] = 0;
            char api[64] = "", method[32] = "";
            sscanf(strstr(json, "MDMonitor.") ? strstr(json, "MDMonitor.") + 10 : "", "%63[^\"]", api);
            char *m = strstr(json, "\"method\":\"");
            if (m) sscanf(m + 10, "%31[^\"]", method);
            fprintf(stderr, "%s.%s\n", api, method);
            char *r = strstr(json, "\"server_name\":\"");
            if (r) sscanf(r + 15, "%63[^\"]", receiver);
            if (!strcmp(api, "Trap") && !strcmp(method, "enable")) { pthread_t t; pthread_create(&t, NULL, traps, NULL); }
            const char *said = "{\"ret\":0,\"sessionId\":7}";
            uint8_t o[10];
            w32(o, 0xF4E8CDAE); w16(o + 4, 0x5875); w32(o + 6, (uint32_t)strlen(said));
            if (write(c, o, 10) < 0 || write(c, said, strlen(said)) < 0) break;
        }
        close(c);
    }
}
