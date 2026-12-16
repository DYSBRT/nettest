/*
 * diag_license_test.c: asks a fake modem for the DIAG license status, including a late answer. Build and run
 * (in android/modemd):
 *   cc -w -I test/host -o /tmp/diag_license_test test/diag_license_test.c -lm && /tmp/diag_license_test
 */
#include <assert.h>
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
#include "../efira-diagd.c"
#undef main

static int status, length = 48, refused, silent, sent;
static void *last;

static int modem(int client, unsigned char *req, int n, unsigned char *buf, int cap, void (*reply)(unsigned char *, int, void *), void *cookie) {
    static const unsigned char expected[44] = { 0x80, 0x87, 0x77, 0x01, 0x1C, 0x0C, [40] = 0x20 };
    assert(client == 5 && n == 44 && cap >= 64 && !memcmp(req, expected, 44));
    sent++;
    if (refused) return 1007;
    if (last) {                             /* the previous command's late answer: "installed" */
        memset(buf, 0, 64);
        memcpy(buf, req, 4);
        reply(buf, 48, last);
    }
    last = cookie;
    if (silent) return DCI_NO_ERROR;
    memset(buf, 0xEE, 64);
    memcpy(buf, req, 4);
    memcpy(buf + 4, &status, 4);
    reply(buf, length, cookie);
    return DCI_NO_ERROR;
}

static void ask(const char *expected) {
    int pair[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
    struct client app = { .fd = pair[0] };
    long asked = 0;
    const char *line = "{\"cmd\":\"diag_license\"}\n";
    assert(write_all(pair[1], line, strlen(line)) == 0);
    client_read(&app, &asked);
    char said[256];
    ssize_t k = read(pair[1], said, sizeof said - 1);
    assert(k > 0);
    said[k] = 0;
    if (!strstr(said, expected)) { printf("%s instead of %s\n", said, expected); exit(1); }
    close(pair[0]);
    close(pair[1]);
}

int main(void) {
    dci_send = modem;
    sources[SOC].client = 5;
    sources[SOC].open = 1;
    ask("{\"ok\":true,\"status\":0}");
    for (int i = 8; i < 48; i++) assert(efs_rsp[i] == 0);      /* the license number is not kept */
    status = 7;
    ask("{\"ok\":true,\"status\":7}");
    status = -3;
    ask("{\"ok\":true,\"status\":-3}");
    length = 12;                                              /* too short to hold a status */
    ask("\"ok\":false");
    length = 48;
    refused = 1;                                              /* as on an X52: unknown command */
    ask("\"ok\":false");
    refused = 0;
    silent = 1;                                               /* only the previous command's late answer */
    ask("\"ok\":false");
    silent = 0;
    status = 9;
    ask("{\"ok\":true,\"status\":9}");                       /* the late answer, then its own */
    assert(sent == 7);
    puts("ok");
    return 0;
}
