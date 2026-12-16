/*
 * router_proxy.c: a fake diag-router in front of the kernel's /dev/diag, to run efira-diagd's vendor-router path
 * (diag_md.h) on a phone with the kernel driver (X52). It listens where a router does (SOCK_SEQPACKET on
 * the abstract name of 108 zero bytes) and answers as a router is expected to:
 * [u32 40][12 bytes] → [u32 0x16000][the struct]; [u32 41][16] → [u32 0x32000][the struct, with the client's pid
 * while the session is the client's]; [u32 0x33] → [u32 0x10000][u16]; [u32 7][24 bytes][u32 pid] →
 * [u32 0x160000][i32 0 or -errno]; [u32 9] ends the session. [u32 0x20][...] goes to /dev/diag unchanged, and each
 * read from /dev/diag goes to the client as one packet. The kernel keys the session by process, so the proxy holds it
 * for its client and returns to USB mode when the client ends it or disconnects. One client at a time. This tests the
 * helper's side on a real kernel socket and modem stream, not what a vendor's router does.
 *   aarch64-linux-android28-clang -O2 -Wall -o router-proxy test/router_proxy.c
 *   su -c ./router-proxy &      (then efira-diagd with EFIRA_DIAG_NO_LIBDIAG=1 EFIRA_DIAG_MD_DEVICE=router)
 */
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

struct md_switch { uint32_t req_mode, peripheral_mask, pd_mask; uint8_t mode_param, diag_id, pd_val, reserved; int32_t peripheral; uint32_t device_mask; } __attribute__((packed));
struct md_con_all { uint32_t con_all, num_peripherals, upd_map_supported; };
struct md_query_pid { uint32_t peripheral_mask, pd_mask; int32_t pid; uint32_t device_mask; };

static int diag = -1, client = -1;
static int32_t client_pid;               /* the pid the client switched with */
static uint32_t held_devices;            /* the processors switched to MD mode for the client */
static long up, down, answers, data_in, data_out;
static pthread_mutex_t mx = PTHREAD_MUTEX_INITIALIZER;

static uint32_t le32(const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }

static void reply(int c, uint32_t kind, const void *p, size_t n) {
    uint8_t m[64];
    memcpy(m, &kind, 4);
    memcpy(m + 4, p, n);
    send(c, m, 4 + n, MSG_NOSIGNAL);
    answers++;
}

/* Switches the processors held for the client back to USB mode. */
static void release(void) {
    if (!held_devices) return;
    struct md_switch s;
    memset(&s, 0, sizeof s);
    s.req_mode = 1;
    s.peripheral_mask = 0x7F;
    s.device_mask = held_devices;
    int r = ioctl(diag, 7, &s);
    fprintf(stderr, "router: released (USB mode): %d %s\n", r, r < 0 ? strerror(errno) : "");
    held_devices = 0;
}

static void *pump(void *arg) {
    (void)arg;
    static uint8_t buf[256 * 1024];
    for (;;) {
        pthread_mutex_lock(&mx);
        int from = diag;
        pthread_mutex_unlock(&mx);
        ssize_t k = read(from, buf, sizeof buf);
        if (k < 0) {                   /* errors between sessions; data resumes with the next client */
            if (errno != EINTR) usleep(100 * 1000);
            continue;
        }
        if (k < 4) continue;
        pthread_mutex_lock(&mx);
        int c = client;
        pthread_mutex_unlock(&mx);
        if (c >= 0 && send(c, buf, (size_t)k, MSG_NOSIGNAL) == k) { down += k; data_out++; }
    }
}

int main(void) {
    diag = open("/dev/diag", O_RDWR | O_CLOEXEC);
    if (diag < 0) { perror("/dev/diag"); return 1; }
    int l = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    struct sockaddr_un at;
    memset(&at, 0, sizeof at);
    at.sun_family = AF_UNIX;
    if (bind(l, (struct sockaddr *)&at, sizeof at) < 0 || listen(l, 1) < 0) { perror("bind"); return 1; }
    pthread_t t;
    pthread_create(&t, NULL, pump, NULL);
    fprintf(stderr, "router: listening (pid %d)\n", getpid());
    for (;;) {
        int c = accept(l, NULL, NULL);
        if (c < 0) continue;
        /* A fresh /dev/diag per client: the kernel also keys a session by file, and one switched back to USB mode
         * ignored the next client's commands (X52, kernel 4.19). */
        int fresh = open("/dev/diag", O_RDWR | O_CLOEXEC);
        pthread_mutex_lock(&mx);
        if (fresh >= 0) { int old = diag; diag = fresh; close(old); }
        client = c;
        pthread_mutex_unlock(&mx);
        fprintf(stderr, "router: a client\n");
        static uint8_t m[65536];
        for (;;) {
            ssize_t k = recv(c, m, sizeof m, 0);
            if (k <= 0) break;
            if (k < 4) continue;
            uint32_t word = le32(m);
            if (word == 40) {
                struct md_con_all all;
                memset(&all, 0, sizeof all);
                int r = ioctl(diag, 40, &all);
                fprintf(stderr, "router: 40 → %d, con_all %#x\n", r, all.con_all);
                reply(c, 0x16000, &all, sizeof all);
            } else if (word == 41) {
                struct md_query_pid q;
                memcpy(&q, m + 4, sizeof q);
                int r = ioctl(diag, 41, &q);
                if (q.pid == getpid()) q.pid = client_pid;
                fprintf(stderr, "router: 41 → %d, pid %d\n", r, q.pid);
                reply(c, 0x32000, &q, sizeof q);
            } else if (word == 0x33) {
                uint16_t remote = 0;
                ioctl(diag, 32, &remote);
                reply(c, 0x10000, &remote, sizeof remote);
            } else if (word == 7 && k >= 4 + 24 + 4) {
                struct md_switch s;
                memcpy(&s, m + 4, sizeof s);
                int r = ioctl(diag, 7, &s);
                int32_t result = r < 0 ? -errno : 0;
                if (r == 0 && s.req_mode == 2) { held_devices |= s.device_mask; client_pid = (int32_t)le32(m + 28); }
                fprintf(stderr, "router: 7 (%zd bytes, mode %u, devices %#x, pid %u) → %d\n", k, s.req_mode, s.device_mask, le32(m + 28), result);
                reply(c, 0x160000, &result, 4);
            } else if (word == 9) {
                fprintf(stderr, "router: 9\n");
                release();
                if (!getenv("ROUTER_NO_END")) {         /* the word that ends a reader */
                    uint32_t end = 0x10;
                    send(c, &end, 4, MSG_NOSIGNAL);
                }
            } else if (word == 0x20) {
                if (write(diag, m, (size_t)k) >= 0) { up += k; data_in++; }   /* the kernel answers a write it took with 0 */
                if (getenv("ROUTER_SAY")) fprintf(stderr, "router: command %02x %02x %02x %02x %02x (%zd bytes)\n", m[4], m[5], m[6], m[7], m[8], k);
            } else {
                fprintf(stderr, "router: unknown request %#x (%zd bytes)\n", word, k);
            }
        }
        pthread_mutex_lock(&mx);
        client = -1;
        pthread_mutex_unlock(&mx);
        release();
        close(c);
        fprintf(stderr, "router: the client went (%ld commands up %ld bytes, %ld packets down %ld bytes, %ld answers)\n", data_in, up, data_out, down, answers);
    }
}
