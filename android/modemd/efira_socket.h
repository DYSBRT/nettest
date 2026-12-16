/*
 * efira_socket.h — the abstract Unix socket a root helper serves the app on. Only the app's uid and root may
 * connect; the name vanishes with the process that holds it.
 */
#ifndef EFIRA_SOCKET_H
#define EFIRA_SOCKET_H

#include <errno.h>
#include <stddef.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/un.h>
#include <unistd.h>

/* The argument after option [name] on the command line; NULL when the option is absent. */
static inline const char *helper_option(int argc, char **argv, const char *name) {
    for (int i = 1; i + 1 < argc; i++) if (!strcmp(argv[i], name)) return argv[i + 1];
    return NULL;
}

/* Listens on abstract socket [name] with a backlog of [waiting]. Returns -1 with errno set; EADDRINUSE means another
 * helper of the same kind already runs. */
static inline int helper_listen(const char *name, int waiting) {
    struct sockaddr_un at;
    size_t named = strlen(name);
    if (named == 0 || named + 1 > sizeof at.sun_path) {
        errno = ENAMETOOLONG;
        return -1;
    }
    memset(&at, 0, sizeof at);
    at.sun_family = AF_UNIX;
    memcpy(&at.sun_path[1], name, named);       /* the leading NUL makes the name abstract */
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    socklen_t size = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + named);
    if (bind(fd, (const struct sockaddr *)&at, size) == 0 && listen(fd, waiting) == 0) return fd;
    int why = errno;                            /* close() may overwrite errno */
    close(fd);
    errno = why;
    return -1;
}

/* Accepts a connection on [listener] from root or [uid]; any other is closed. -1 when none was accepted. */
static inline int helper_accept(int listener, long uid) {
    int fd = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
    if (fd < 0) return -1;
    struct ucred who;
    socklen_t size = sizeof who;
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &who, &size) == 0 && (who.uid == 0 || (long)who.uid == uid)) return fd;
    close(fd);
    return -1;
}

/* Sends all [n] bytes; -1 when the peer is gone. MSG_NOSIGNAL makes a closed peer fail the send instead of raising
 * SIGPIPE in the helper. */
static inline int helper_send(int fd, const char *bytes, size_t n) {
#ifdef MSG_NOSIGNAL
    const int quietly = MSG_NOSIGNAL;
#else
    const int quietly = 0;
#endif
    while (n > 0) {
        ssize_t sent = send(fd, bytes, n, quietly);
        if (sent < 0 && errno == EINTR) continue;
        if (sent <= 0) return -1;
        bytes += sent;
        n -= (size_t)sent;
    }
    return 0;
}

#endif
