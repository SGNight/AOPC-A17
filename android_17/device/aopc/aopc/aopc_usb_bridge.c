/*
 * aopc_usb_bridge.c -- the phone on the port's USB, as an adb device on a socket.
 *
 * The port is the USB host for the phone the player plugs into it, and the
 * capture has to read that phone's properties.  The phone is not on the PC that
 * runs the capture: it is on the PORT's own USB, and the port has no adb
 * client of its own, so nothing on the port can ask the phone anything.
 *
 * This is the piece that makes that possible.  The ADB protocol is the SAME
 * byte stream over USB and over a socket -- the messages, the framing and the
 * sync handshake, all of it -- so a relay that moves bytes between the phone's
 * bulk endpoints and a socket makes the phone an adb device on the far side of
 * that socket.  The PC's adb server "connects" to the socket and speaks to the
 * phone through it, and no adb client on the port is needed at all.
 *
 * **The socket is an abstract unix socket, and it takes root and the shell
 * only.**  This bridge is the one thing on the port that speaks to the phone's
 * adbd, and a game that could open it would have the phone's shell.  So the
 * peer has to be root (the port's adbd, when it is rooted) or the shell (the
 * port's own adb shell), and the way in from the PC is the "adb forward" tunnel
 * -- the same one door the capture's proxy uses.
 *
 * **Why a unix socket and not a TCP one.**  The gate is SO_PEERCRED, and the
 * kernel only fills that in for a unix socket: net/unix/af_unix.c sets
 * sk_peer_cred when the peer connects, and net/core/sock.c answers
 * SO_PEERCRED from it.  A TCP socket has no sk_peer_cred at all, so the
 * answer there is the empty one -- pid 0, uid -1, gid -1 -- for every peer,
 * and a gate on that answer would let everybody in and nobody be told apart.
 * Measured on this host: a loopback TCP peer answers (0, -1, -1) and a unix
 * peer answers the real pid and uid.
 *
 * The way in from the PC is therefore an abstract socket, which is what the
 * port's own adbd can forward to:
 *
 *     adb -s <the port> forward tcp:5556 localabstract:aopc_usb_bridge
 *     adb connect 127.0.0.1:5556
 *
 * **What it is not.**  It is not a proxy and it is not a filter: the bytes go
 * through untouched, and the gate is the tunnel and the peer check.  The
 * capture's proxy is the door that answers the app; this is the wire under it.
 *
 * usage: aopc_usb_bridge [--socket NAME]
 */

#define _GNU_SOURCE

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <pthread.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <unistd.h>

/*
 * The kernel's own USB ioctls, spelled out here.
 *
 * The port's modules are built without the kernel's headers, and these two are
 * all the bridge needs: the interface claim and the bulk transfer.  Both have
 * been the same since the first usbfs (linux/usbdevicefs.h), and the numbers
 * are the kernel's own.
 */
struct usbdevfs_bulktransfer {
    unsigned int ep;
    unsigned int len;
    unsigned int timeout;
    void *data;
};

#define USBDEVFS_CLAIMINTERFACE _IOR('U', 15, unsigned int)
#define USBDEVFS_BULK _IOWR('U', 2, struct usbdevfs_bulktransfer)

/** The ADB protocol's own sync word: "SYNC". */
static const char ADB_SYNC[4] = { 'S', 'Y', 'N', 'C' };

/** How long a bulk transfer waits before it gives up, in milliseconds. */
#define USB_TIMEOUT_MS 2000

/** The size of one transfer. */
#define CHUNK 4096

/** The interface's own class triple: vendor specific, 0x42, 0x01. */
#define ADB_CLASS 0xff
#define ADB_SUBCLASS 0x42
#define ADB_PROTOCOL 0x01

/** The peer that may open the socket: the port's own root and its own shell. */
#define UID_ROOT 0
#define UID_SHELL 2000

/** The phone's USB device node, its interface and its two endpoints. */
static int g_usb = -1;
static unsigned g_ep_in = 0;
static unsigned g_ep_out = 0;

/** The two bulk endpoints of an interface: one in, one out. */static int find_endpoints(const char *iface_dir, unsigned *ep_in, unsigned *ep_out);

/** The client on the other end of the socket. */
static int g_sock = -1;

/** The bytes the client's own handshake left over, and how many. */
static char g_pending[CHUNK];
static size_t g_pending_len = 0;

static void die(const char *what) {
    fprintf(stderr, "aopc_usb_bridge: %s: %s\n", what, strerror(errno));
    exit(1);
}

/**
 * One path, or -1 when it does not fit.
 *
 * <p>A truncated path is a wrong path, and a wrong path reads a wrong file,
 * so the fit is checked rather than assumed.
 */
static int build_path(char *out, size_t len, const char *format, ...) {
    va_list args;
    va_start(args, format);
    int written = vsnprintf(out, len, format, args);
    va_end(args);
    if (written < 0 || (size_t)written >= len) {
        return -1;
    }
    return 0;
}

/** One file, read whole and trimmed. */
static int read_file(const char *path, char *out, size_t len) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return -1;
    }
    ssize_t got = read(fd, out, len - 1);
    close(fd);
    if (got <= 0) {
        return -1;
    }
    out[got] = '\0';
    while (got > 0 && (out[got - 1] == '\n' || out[got - 1] == '\r' || out[got - 1] == ' ')) {
        out[--got] = '\0';
    }
    return 0;
}

/** One attribute of a sysfs directory, read whole and trimmed. */
static int read_attr(const char *dir, const char *name, char *out, size_t len) {
    char path[PATH_MAX];
    if (build_path(path, sizeof(path), "%s/%s", dir, name) != 0) {
        return -1;
    }
    return read_file(path, out, len);
}

/** One attribute as a number: hexadecimal for the USB ids, decimal for the rest. */
static unsigned attr_number(const char *dir, const char *name, int base) {
    char value[32];
    if (read_attr(dir, name, value, sizeof(value)) != 0) {
        return 0;
    }
    return (unsigned)strtoul(value, NULL, base);
}

/** The two bulk endpoints of an interface: one in, one out. */
static int find_endpoints(const char *iface_dir, unsigned *ep_in, unsigned *ep_out) {
    DIR *dir = opendir(iface_dir);
    if (dir == NULL) {
        return -1;
    }
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        if (strncmp(entry->d_name, "ep_", 3) != 0) {
            continue;
        }
        char path[PATH_MAX];
        if (build_path(path, sizeof(path), "%s/%s/bEndpointAddress", iface_dir,
                      entry->d_name) != 0) {
            continue;
        }
        char value[16];
        if (read_file(path, value, sizeof(value)) != 0) {
            continue;
        }
        unsigned address = (unsigned)strtoul(value, NULL, 16);
        if (address & 0x80) {
            *ep_in = address;
        } else {
            *ep_out = address;
        }
    }
    closedir(dir);
    return (*ep_in != 0 && *ep_out != 0) ? 0 : -1;
}

/**
 * The phone's adb interface: the two bulk endpoints and the node they live on.
 *
 * <p>The interface is the one whose class triple is the ADB one, wherever it
 * sits on the bus: the phone is whatever the player plugged in, and the port's
 * own gadget is not on this bus at all.
 */
static int find_phone(char *node, size_t node_len, unsigned *interface,
                      unsigned *ep_in, unsigned *ep_out) {
    DIR *dir = opendir("/sys/bus/usb/devices");
    if (dir == NULL) {
        die("the usb devices");
    }
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        /* The interface directories are the ones with a colon in their name. */
        const char *colon = strchr(entry->d_name, ':');
        if (colon == NULL) {
            continue;
        }
        char iface[PATH_MAX];
        if (build_path(iface, sizeof(iface), "/sys/bus/usb/devices/%s", entry->d_name) != 0) {
            continue;
        }
        if (attr_number(iface, "bInterfaceClass", 16) != ADB_CLASS ||
            attr_number(iface, "bInterfaceSubClass", 16) != ADB_SUBCLASS ||
            attr_number(iface, "bInterfaceProtocol", 16) != ADB_PROTOCOL) {
            continue;
        }
        /* The device the interface belongs to is the part before the colon. */
        char device[PATH_MAX];
        if (build_path(device, sizeof(device), "/sys/bus/usb/devices/%.*s",
                       (int)(colon - entry->d_name), entry->d_name) != 0) {
            continue;
        }
        unsigned bus = attr_number(device, "busnum", 10);
        unsigned dev = attr_number(device, "devnum", 10);
        if (bus == 0 || dev == 0) {
            continue;
        }
        /*
         * The interface's own number: the part after the dot.
         *
         * The sysfs name of an interface is "<bus>-<port>:<config>.<interface>",
         * so "3-1:1.0" is the interface 0 of the configuration 1.  The claim
         * wants the interface number, and interface 0 is the ordinary one, so
         * zero is a value and not a reason to skip the device.
         */
        const char *dot = strchr(colon + 1, '.');
        if (dot == NULL) {
            continue;
        }
        int config_ok = 1;
        for (const char *at = colon + 1; at < dot; at++) {
            if (*at < '0' || *at > '9') {
                config_ok = 0;
                break;
            }
        }
        if (!config_ok) {
            continue;
        }
        unsigned number = 0;
        int digits = 0;
        for (const char *at = dot + 1; *at >= '0' && *at <= '9'; at++) {
            number = number * 10 + (unsigned)(*at - '0');
            digits++;
        }
        if (digits == 0) {
            continue;
        }
        if (find_endpoints(iface, ep_in, ep_out) != 0) {
            continue;
        }
        snprintf(node, node_len, "/dev/bus/usb/%03u/%03u", bus, dev);
        *interface = number;
        closedir(dir);
        return 0;
    }
    closedir(dir);
    return -1;
}

/**
 * The phone on the port's USB, claimed and ready.
 *
 * <p>The phone may be plugged in after the bridge starts, and it may be
 * unplugged while it serves, so the phone is looked for when a client arrives
 * and the search waits for one to show up.
 */
static int attach_phone(void) {
    for (int attempt = 0; attempt < 30; attempt++) {
        char node[PATH_MAX];
        unsigned interface = 0;
        unsigned ep_in = 0;
        unsigned ep_out = 0;
        if (find_phone(node, sizeof(node), &interface, &ep_in, &ep_out) == 0) {
            int fd = open(node, O_RDWR | O_CLOEXEC);
            if (fd < 0) {
                fprintf(stderr, "aopc_usb_bridge: %s: %s\n", node, strerror(errno));
                return -1;
            }
            if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &interface) != 0) {
                fprintf(stderr, "aopc_usb_bridge: the adb interface of %s: %s\n",
                        node, strerror(errno));
                close(fd);
                return -1;
            }
            g_usb = fd;
            g_ep_in = ep_in;
            g_ep_out = ep_out;
            printf("aopc_usb_bridge: the phone is %s, interface %u, endpoints %u and %u\n",
                   node, interface, ep_in, ep_out);
            return 0;
        }
        if (attempt == 0) {
            fprintf(stderr, "aopc_usb_bridge: no phone with an adb interface is on this "
                            "port; waiting for one\n");
        }
        sleep(1);
    }
    fprintf(stderr, "aopc_usb_bridge: no phone showed up\n");
    return -1;
}

/** One bulk transfer: how many bytes moved, or -1. */
static int usb_bulk(unsigned ep, void *data, unsigned len) {
    struct usbdevfs_bulktransfer transfer;
    transfer.ep = ep;
    transfer.len = len;
    transfer.timeout = USB_TIMEOUT_MS;
    transfer.data = data;
    return ioctl(g_usb, USBDEVFS_BULK, &transfer);
}

/**
 * The phone's own handshake: the host says "SYNC" until the device says it back.
 *
 * <p>The phone's adbd wants that before it will talk to anybody, so the bridge
 * says it for the PC's adb server and does not pass it on: the two sides each
 * have their own handshake, and each answers its own.
 */
static int usb_sync(void) {
    char back[4];
    for (int attempt = 0; attempt < 8; attempt++) {
        if (usb_bulk(g_ep_out, (void *)ADB_SYNC, sizeof(ADB_SYNC)) != (int)sizeof(ADB_SYNC)) {
            continue;
        }
        int got = usb_bulk(g_ep_in, back, sizeof(back));
        if (got == (int)sizeof(back) && memcmp(back, ADB_SYNC, sizeof(ADB_SYNC)) == 0) {
            return 0;
        }
    }
    return -1;
}

/**
 * The client's own handshake, and the bytes it left over.
 *
 * <p>The PC's adb server says "SYNC" until the device says it back, and the
 * bridge is the device here: it answers, and the first real message -- the
 * connect -- is kept for the relay.
 */
static int client_sync(void) {
    char word[4];
    for (;;) {
        size_t at = 0;
        while (at < sizeof(word)) {
            ssize_t got = read(g_sock, word + at, sizeof(word) - at);
            if (got <= 0) {
                return -1;
            }
            at += (size_t)got;
        }
        if (memcmp(word, ADB_SYNC, sizeof(word)) != 0) {
            memcpy(g_pending, word, sizeof(word));
            g_pending_len = sizeof(word);
            return 0;
        }
        if (write(g_sock, ADB_SYNC, sizeof(ADB_SYNC)) != (ssize_t)sizeof(ADB_SYNC)) {
            return -1;
        }
    }
}

/** The PC's bytes, on to the phone. */
static void *pump_to_phone(void *unused) {
    (void)unused;
    char buffer[CHUNK];
    size_t at = 0;
    while (at < g_pending_len) {
        int moved = usb_bulk(g_ep_out, g_pending + at, (unsigned)(g_pending_len - at));
        if (moved <= 0) {
            goto done;
        }
        at += (size_t)moved;
    }
    for (;;) {
        ssize_t got = read(g_sock, buffer, sizeof(buffer));
        if (got <= 0) {
            break;
        }
        at = 0;
        while (at < (size_t)got) {
            int moved = usb_bulk(g_ep_out, buffer + at, (unsigned)(got - at));
            if (moved <= 0) {
                goto done;
            }
            at += (size_t)moved;
        }
    }
done:
    shutdown(g_sock, SHUT_RDWR);
    return NULL;
}

/** The phone's bytes, back to the PC. */
static void *pump_to_host(void *unused) {
    (void)unused;
    char buffer[CHUNK];
    for (;;) {
        int got = usb_bulk(g_ep_in, buffer, sizeof(buffer));
        if (got <= 0) {
            break;
        }
        size_t at = 0;
        while (at < (size_t)got) {
            ssize_t moved = write(g_sock, buffer + at, (size_t)got - at);
            if (moved <= 0) {
                goto done;
            }
            at += (size_t)moved;
        }
    }
done:
    shutdown(g_sock, SHUT_RDWR);
    return NULL;
}

/**
 * Whether the peer is one the port may talk to the phone for.
 *
 * <p>The peer's own uid, from SO_PEERCRED.  A unix socket carries it and a
 * TCP socket does not, which is why the door is a unix socket.
 */
static int peer_allowed(int client) {
    struct ucred cred;
    socklen_t len = sizeof(cred);
    if (getsockopt(client, SOL_SOCKET, SO_PEERCRED, &cred, &len) != 0) {
        fprintf(stderr, "aopc_usb_bridge: the peer's own identity is not there: %s\n",
                strerror(errno));
        return 0;
    }
    fprintf(stderr, "aopc_usb_bridge: the peer is uid %d, gid %d, pid %d\n",
            cred.uid, cred.gid, cred.pid);
    return cred.uid == UID_ROOT || cred.uid == UID_SHELL;
}

/**
 * The door: an abstract unix socket.
 *
 * <p>An abstract socket has no file behind it, so nothing on the port's own
 * storage can be made to point at it, and the peer's uid is there to be
 * checked.
 */
static int listen_abstract(const char *name) {
    int sock = socket(AF_UNIX, SOCK_STREAM, 0);
    if (sock < 0) {
        die("the socket");
    }
    struct sockaddr_un address;
    memset(&address, 0, sizeof(address));
    address.sun_family = AF_UNIX;
    /* The abstract namespace: the name follows a NUL in sun_path. */
    size_t length = strlen(name);
    if (length + 1 >= sizeof(address.sun_path)) {
        fprintf(stderr, "aopc_usb_bridge: the socket name is too long\n");
        exit(1);
    }
    address.sun_path[0] = '\0';
    memcpy(address.sun_path + 1, name, length);
    socklen_t addrlen = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + length);
    if (bind(sock, (struct sockaddr *)&address, addrlen) != 0) {
        die("the socket name");
    }
    if (listen(sock, 4) != 0) {
        die("the listen");
    }
    return sock;
}

int main(int argc, char **argv) {
    /* The bridge is a daemon whose log is a file: it has to be line buffered. */
    setvbuf(stdout, NULL, _IOLBF, 0);
    setvbuf(stderr, NULL, _IOLBF, 0);

    const char *name = "aopc_usb_bridge";
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--socket") == 0 && i + 1 < argc) {
            name = argv[++i];
        } else {
            fprintf(stderr, "usage: aopc_usb_bridge [--socket NAME]\n");
            return 1;
        }
    }

    int server = listen_abstract(name);
    printf("aopc_usb_bridge: listening on localabstract:%s\n", name);
    printf("aopc_usb_bridge: adb -s <the port> forward tcp:5556 localabstract:%s\n", name);

    for (;;) {
        int client = accept(server, NULL, NULL);
        if (client < 0) {
            if (errno == EINTR) {
                continue;
            }
            die("the accept");
        }
        if (!peer_allowed(client)) {
            fprintf(stderr, "aopc_usb_bridge: refused a peer that is not root or the shell\n");
            close(client);
            continue;
        }
        if (attach_phone() != 0) {
            close(client);
            continue;
        }
        g_sock = client;
        g_pending_len = 0;
        if (usb_sync() != 0) {
            fprintf(stderr, "aopc_usb_bridge: the phone did not answer the sync\n");
            close(g_usb);
            g_usb = -1;
            close(client);
            continue;
        }
        if (client_sync() != 0) {
            fprintf(stderr, "aopc_usb_bridge: the client did not answer the sync\n");
            close(g_usb);
            g_usb = -1;
            close(client);
            continue;
        }
        pthread_t to_phone;
        pthread_t to_host;
        if (pthread_create(&to_host, NULL, pump_to_host, NULL) != 0) {
            die("the relay");
        }
        if (pthread_create(&to_phone, NULL, pump_to_phone, NULL) != 0) {
            /* The host pump is already running: it ends when the socket closes. */
            shutdown(client, SHUT_RDWR);
            pthread_join(to_host, NULL);
            die("the relay");
        }
        pthread_join(to_phone, NULL);
        pthread_join(to_host, NULL);
        close(g_usb);
        g_usb = -1;
        close(client);
        printf("aopc_usb_bridge: the connection is over\n");
    }
    return 0;
}
