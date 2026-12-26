/*
 * aopc_control -- the port's control socket.
 *
 * The Games Manager needs to change two things that only root can change: the runtime
 * Mesa drirc, and the device's ro.* properties. It cannot write them itself -- the port's
 * policy gives appdomain read on /data/aopc and nothing more -- so it asks this daemon.
 *
 * The drirc has two homes now. The person's own copy is in the emulated storage, at
 * /storage/emulated/0/aopc, where it can be edited with any file manager. Mesa cannot
 * read it there: the emulated storage is a FUSE mount that is closed to an app without
 * READ_EXTERNAL_STORAGE, and a game is such an app. This daemon therefore projects that
 * copy into /data/aopc/dric, which an app can read, and Mesa parses the projection.
 *
 * The socket is 0666 and the authorisation is here, not in the socket's mode: the app is
 * uid 10035 with gids=[3003] and is NOT in group system, so a 0660 root:system socket is
 * unreachable from it. Every connection is checked with SO_PEERCRED against the uid map,
 * which the seed script refreshes from pm list packages -U at every boot.
 *
 * The map is re-read on EVERY accept, so a reinstall -- which changes the uid -- is
 * picked up as soon as the map is refreshed, with no restart of this daemon.
 *
 * The protocol is one request and one reply per connection:
 *
 *     <VERB> [ARG ...]\n      the verb, and its argument
 *     <LENGTH>\n               the body's length in bytes
 *     <BODY bytes>             the body
 *
 * and the reply is
 *
 *     OK\n                     nothing more to say
 *     <LENGTH>\n
 *     <BODY bytes>
 *
 * or
 *
 *     ERR <message>\n
 *
 * The length line is always there, even for an empty body, so the reader never has to
 * guess: it reads a status, a length and a body, in that order, every time.
 */

#define _GNU_SOURCE

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <pthread.h>
#include <signal.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/socket.h>
#include <sys/system_properties.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "aopc_control", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "aopc_control", __VA_ARGS__)
#else
/* Off the device there is no logcat, but the information is the same. */
#define LOGI(...) fprintf(stderr, "aopc_control: " __VA_ARGS__)
#define LOGE(...) fprintf(stderr, "aopc_control: " __VA_ARGS__)
#endif

/*
 * Where the daemon listens, and the map that says who may talk to it.
 *
 * They are compile-time constants, so the daemon has no configuration to get wrong
 * and no way to be pointed somewhere else. They are overridable so the host test
 * can run the daemon in a temporary directory: tools/test-control-daemon.sh.
 */
#ifndef AOPC_CONTROL_ROOT
#define AOPC_CONTROL_ROOT "/data/aopc"
#endif
#ifndef AOPC_CONTROL_SOCKET
#define AOPC_CONTROL_SOCKET AOPC_CONTROL_ROOT "/control.sock"
#endif
#ifndef AOPC_CONTROL_UIDS
#define AOPC_CONTROL_UIDS AOPC_CONTROL_ROOT "/control.uids"

/* The command that closes a package, and the one that erases a package's
 * data. They are compile-time constants so the host test can point them at
 * stubs -- the same trick AOPC_CONTROL_ROOT is.
 *
 * Each one has its own guard.  They used to share one: the pm path was
 * defined inside the am path's guard, so a test that stubbed the am command
 * (and not the pm one) lost the pm path entirely, and the daemon did not
 * compile at all -- the host test for the daemon could not run, and the
 * clear verb -- the one the Games Manager's clean-data switch asks for --
 * had no test under it. */
#ifndef AOPC_AM_PATH
#define AOPC_AM_PATH "/system/bin/am"
#endif
#ifndef AOPC_PM_PATH
#define AOPC_PM_PATH "/system/bin/pm"
#endif

/*
 * The app list: the packages that carry the identity. The zygote reads it at
 * every fork, so a change is in force at the next launch of the package.
 */
#define AOPC_IDENTITY_DIR AOPC_CONTROL_ROOT "/identity"
#define AOPC_IDENTITY_APPS AOPC_IDENTITY_DIR "/identity.apps"
#define AOPC_IDENTITY_UIDS AOPC_IDENTITY_DIR "/identity.uids"
/*
 * The port's own property table.  It is the PORT's half: the image carries
 * it and the seed copies it at every boot.  The app READS it (it shows the
 * table on its page) and never writes it, and the daemon refuses to write
 * it for the same reason -- see write_allowed().
 */
#define AOPC_IDENTITY_ENV AOPC_IDENTITY_DIR "/identity.env"

/*
 * The player's own copy of the identity table.
 *
 * It is the file the daemon installs when the app applies an identity, and the
 * file it puts back at every boot: the seed writes the IMAGE's table over the
 * live one at every boot, so the choice has to live somewhere the seed does not
 * clobber.  The app may not write it -- see write_refused().
 */
#define AOPC_IDENTITY_APPLIED AOPC_IDENTITY_DIR "/applied.env"

/*
 * The app's own files directory, and the image's own table.
 *
 * APPLY names a file in the app's own directory: the app writes the table
 * there, and the daemon reads it as root.  Neither path is the daemon's to
 * guess, so both are compile-time constants, and both are overridable so the
 * host test can point them at a temporary directory
 * (tools/test-control-daemon.sh).
 *
 * The app's directory is /data/user/0/<package>/files: that is what the
 * framework's own Context.filesDir answers on this platform, and the daemon
 * compares the RESOLVED paths, so /data/data and /data/user/0 cannot be
 * confused for one another.
 */
#ifndef AOPC_APP_FILES
#define AOPC_APP_FILES "/data/user/0/com.aopc.keymapper/files"
#endif
#ifndef AOPC_IMAGE_IDENTITY_ENV
#define AOPC_IMAGE_IDENTITY_ENV "/system/etc/aopc/identity.env"
#endif

/*
 * The guest's cpuinfo: the port's own copy, and the image's copy it is
 * bind-mounted over.
 *
 * The guest's /proc/cpuinfo is the port's own file, and the seed writes it at
 * every boot -- /system is read-only, so the copy the translator reads is the
 * image's own file and nothing is mounted (a mount would put the path in the
 * host's mount table, and every app can read that table).  A profile whose SoC
 * is a different one carries a cpuinfo of its own, and the daemon installs it
 * the same way.
 */
#ifndef AOPC_CPUINFO_TARGET
#define AOPC_CPUINFO_TARGET "/system/etc/aopccpu/cpuinfo.arm64.txt"
#endif
#define AOPC_CPUINFO_APPLIED AOPC_IDENTITY_DIR "/cpuinfo.arm64.txt"

/*
 * The port's own guest cpuinfo: the seed's file, the one the seed mounts over
 * the image's copy at every boot.  A profile with no cpuinfo of its own puts this
 * one back, so the guest's SoC is the port's own again.
 */
#ifndef AOPC_CPUINFO_PORT
#define AOPC_CPUINFO_PORT "/data/aopc/cpuinfo.arm64.txt"
#endif

/*
 * The biggest cpuinfo the translator will read.
 *
 * Houdini drops the file outright above 16 KB (it compares against 0x3FFE), so a
 * bigger one is a guest with no cpuinfo at all.
 */
#define kCpuinfoMax 16384

/*
 * The identity table's own limits, and they are the READER's.
 *
 * The reader keeps the table in a 256 KB buffer (bionic's aopc_identity.cpp:
 * kTableBytes) and copies every value out with strlcpy(value, answer,
 * PROP_VALUE_MAX), and PROP_VALUE_MAX is 92
 * (bionic/libc/include/sys/system_properties.h).  A table that does not fit is
 * CUT there, and a cut table is a table that says one thing and means another.
 */
#define kIdentityTableMax (256u * 1024u)
#define kIdentityValueMax 92

/*
 * How many names one table may carry.
 *
 * The port's own table has a few hundred, and a phone's has a few hundred too.
 * A file with more is not a table, and the daemon must not spend its time on
 * it.
 */
#define kIdentityMaxNames 4096

/* The app list is a handful of lines; the buffer is the READER's own limit.
 *
 * The zygote's reader (bionic's aopc_identity.cpp) keeps the list in a
 * 16 KB buffer, so a list that does not fit is CUT there: the packages after
 * the cut would carry no identity, and nothing would say so.  The daemon
 * refuses such a list at its door instead, so the cut never happens.
 */
#define kAppListMax (16u * 1024u)
#endif

/*
 * The kernel's path policy: the knob, the image's paths, and the size of the
 * table the kernel will take.
 *
 * The knob and the paths are overridable for the same reason as the paths
 * above are: the host test runs the daemon in a temporary directory
 * (tools/test-control-daemon.sh) and has to be able to watch what it writes.
 */
#ifndef AOPC_POLICY_KNOB
#define AOPC_POLICY_KNOB "/proc/aopc/policy"
#endif
#ifndef AOPC_POLICY_PATHS
#define AOPC_POLICY_PATHS "/system/etc/aopc/policy.paths"
#endif
/*
 * The package manager's own list: "<package> <uid> ...", one line per
 * package.  The DAEMON reads it and publishes each package's uid with
 * its rule, so the kernel never reads it (2026-12-12): the list's format
 * belongs to the package manager and is not stable, and a second reader
 * of it in the kernel is a second thing to keep in step with a format
 * nobody promised.
 *
 * The daemon watches the list and republishes the policy when it moves:
 * a package that is installed AFTER the policy was published has no uid
 * yet, and the uid is exactly what a game that renames itself needs.
 */
#ifndef AOPC_PACKAGE_LIST
#define AOPC_PACKAGE_LIST "/data/system/packages.list"
#endif

/*
 * The size of the buffer the package manager's list is read into.
 *
 * The list holds every package on the device -- a few hundred lines -- and
 * a list that does not fit is REFUSED, not cut: read_file() fails on a
 * file that is too big, and a cut list would leave the packages after the
 * cut without a uid, which is the gap the uid closed.
 */
#define kPackageListMax (256u * 1024u)

/*
 * "This package has no uid."
 *
 * The kernel's marker for a rule without a uid is 0xffffffff, and the
 * package manager's own list carries that value for the packages that
 * have none (an APEX, an SDK library), so the two agree on what "no uid"
 * looks like.
 */
#define kNoUid 0xffffffffU

/* The first uid an app may have.  A uid below it is the system's own, and
 * publishing one would arm the framework's own processes. */
#define kAppUidStart 10000

/*
 * How many uids the kernel's fast path keeps, and how many the daemon
 * compares against.  It is the kernel's number (AOPC_POLICY_MAX_UIDS) and
 * the app list is at most kPolicyMaxPackages packages, so the two are the
 * same size: the daemon's list of armed uids cannot be longer than the
 * kernel's.
 */
#define kPolicyMaxUids 64

/*
 * The size of the buffer the knob's dump is read into.
 *
 * The dump is the table the kernel holds, and the daemon's own table is
 * at most kPolicyTableMax, so this holds it with room to spare.  A dump
 * that does not fit is refused by read_file(), and the daemon says so
 * rather than comparing half a table.
 */
#define kPolicyDumpMax (128u * 1024u)

/*
 * The kernel refuses a write that does not fit (AOPC_POLICY_INPUT_MAX) and
 * refuses it WHOLE: the table would be left empty.  So the table is built
 * here and measured against the same limit before it is written.
 */
/*
 * The kernel's input limit is 64 KB now (patches/linux/0016): a rule costs
 * about fifty-seven bytes and the table holds 1024 of them, so a full
 * table is about 58 KB and the old 32 KB would refuse it whole.
 */
#define kPolicyTableMax (128u * 1024u)

/*
 * How many paths and how many packages the table is built from.
 *
 * The paths outgrew the old sixty-four: the CPU CORE paths are in the
 * table now (the eight extra cores the PC has and the tablet has not, and
 * their frequency policies), seventeen more, and eighty paths do not fit
 * in sixty-four slots.
 *
 * That is not a detail.  split_lines() REFUSES a table it cannot hold, and
 * a refused table is not published at all -- so with the old cap the paths
 * past the sixty-fourth would have taken the WHOLE table down with them,
 * and the port would have kept the table it had, with the port's marks in
 * it.  The rule count and the byte count bind before this one does: the
 * kernel keeps 1024 rules (AOPC_POLICY_MAX_RULES) and takes a table of at
 * most 64 KB (AOPC_POLICY_INPUT_MAX), so with the eleven packages on the
 * list the ceiling is about ninety paths -- and the daemon says so out
 * loud when the table does not fit.
 */
#define kPolicyMaxPaths 96
#define kPolicyMaxPackages 64

/*
 * The KERNEL's limits, and they are the ones that matter.
 *
 * The kernel keeps a package name in 96 bytes and a path in 192
 * (patches/linux/0010, fs/aopc_path_policy.c: AOPC_POLICY_MAX_PKG and
 * AOPC_POLICY_MAX_PATH), and a rule that does not fit is refused -- and the
 * refusal is of the WHOLE write, so one long name takes the entire table
 * with it and every game goes back to seeing the port's marks.
 *
 * So the table is measured against the KERNEL's numbers here, not against a
 * limit of this daemon's own: a name the kernel would refuse is refused
 * here too, and the reason is said out loud.
 */
#define kPolicyMaxPkg 96
#define kPolicyMaxPath 192

/*
 * The kernel's own limits (patches/linux/0010): it keeps 1024 rules and
 * takes a write of 64 KB.  A write that does not fit is refused WHOLE, and
 * a table with more rules than the kernel keeps is cut off SILENTLY -- the
 * kernel stops adding rules and says nothing.  So the daemon refuses both,
 * out loud, and the port keeps the last table it published whole.
 *
 * The number here is the KERNEL's number, and it moved twice: 256 rules
 * until 2026-12-11, when the port's own path list grew past it (the phone
 * comparison found the x86-named libraries and the alsa tools), so the
 * kernel's table was raised to 512 (patches/linux/0016) and this one with
 * it; and 512 until 2026-12-15, when the phone comparison against a real
 * POCO F5 found the port's own GPU drivers in the vendor tree and four
 * more paths would have taken EVERY rule with them -- so the kernel's
 * table was raised again, to 1024 (the same patch, patches/linux/0016).
 */
#define kPolicyMaxRules 1024

/*
 * The person's own copy of the drirc, in the emulated storage, and the copy Mesa reads.
 *
 * Both are overridable so the host test can run the daemon in a temporary directory:
 * tools/test-control-daemon.sh.
 */
#ifndef AOPC_USER_ROOT
#define AOPC_USER_ROOT "/storage/emulated/0/aopc"
#endif
#ifndef AOPC_RUNTIME_DRIC
#define AOPC_RUNTIME_DRIC AOPC_CONTROL_ROOT "/dric"
#endif

/*
 * How often the projection is checked for a change.
 *
 * The projection is refreshed immediately when the app writes the file, so this is only
 * the delay before a file edited with a text editor is picked up. Two seconds is short
 * enough that the next launch of the game sees it.
 */
#define kWatchSeconds 2

/*
 * The most .conf files the listing names.
 *
 * A drirc directory with more than this in it is a directory with something else in it.
 */
#define kMaxListedNames 64

/*
 * The most blindfolds the daemon publishes at once: one per package on the
 * app list, and the app list is a list of games, not of the system's uids.
 */
#define kMaxBlindfolds 64

/*
 * The biggest file the projection copies.
 *
 * A drirc is a few kilobytes. A megabyte is far past anything real and keeps a runaway
 * file from filling the daemon's memory.
 */
#define kMaxProjectedFile (256u * 1024u)

#define kSocketPath AOPC_CONTROL_SOCKET
#define kUidMapPath AOPC_CONTROL_UIDS

/*
 * The biggest body and the biggest line the daemon accepts.
 *
 * The client's own cap is the same number, and the two must agree: a body the
 * client sent and the daemon did not read is a request the daemon answered
 * about something else.
 */
#define kMaxBody (1024u * 1024u)
#define kMaxLine 1024u

/*
 * How long a connection may stay silent before the daemon drops it.
 *
 * The daemon serves one request per connection and blocks in read_line until the
 * request arrives. It is single-threaded, so a caller that connects and then says
 * nothing -- a client that opened a socket it never used, a stray probe -- would wedge
 * the whole daemon: the next client's request would sit in the backlog behind it, and
 * nothing would answer it. The timeout drops such a connection instead, and the daemon
 * carries on with the next one.
 */
#define kRequestTimeoutSeconds 10

/*
 * The body buffer. One request is served at a time, so one buffer is enough,
 * and a file-scope one cannot overflow the stack.
 */
static char gBody[kMaxBody];

/*
 * The socket: unlink the old path, create, bind, chmod, listen.
 *
 * A bind failure is fatal and logged. The daemon must not limp: a socket that
 * is there but does not work is worse than no socket, because the app would
 * report a daemon that is running and cannot do anything.
 */
static int make_socket(void)
{
    struct sockaddr_un addr;
    int fd;

    if (strlen(kSocketPath) >= sizeof(addr.sun_path)) {
        LOGE("the socket path does not fit in a unix socket\n");
        return -1;
    }
    fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) {
        LOGE("socket: %s\n", strerror(errno));
        return -1;
    }
    /*
     * A socket left behind by a previous run would make bind fail with
     * EADDRINUSE. Unlinking it is safe: only this daemon owns the path.
     */
    unlink(kSocketPath);

    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    memcpy(addr.sun_path, kSocketPath, strlen(kSocketPath));
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        LOGE("bind %s: %s\n", kSocketPath, strerror(errno));
        close(fd);
        return -1;
    }
    /*
     * 0666 on purpose. The app is uid 10035 with gids=[3003] and is not in
     * group system, so a 0660 root:system socket would be unreachable from it.
     * The authorisation is the SO_PEERCRED check below, not this mode.
     */
    if (chmod(kSocketPath, 0666) != 0) {
        LOGE("chmod %s: %s\n", kSocketPath, strerror(errno));
        close(fd);
        unlink(kSocketPath);
        return -1;
    }
    if (listen(fd, 8) != 0) {
        LOGE("listen: %s\n", strerror(errno));
        close(fd);
        unlink(kSocketPath);
        return -1;
    }
    return fd;
}

/* The uid of the process at the other end of the socket, or -1. */
static int peer_uid(int fd)
{
    struct ucred cr;
    socklen_t len = sizeof(cr);

    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cr, &len) != 0) {
        return -1;
    }
    return (int)cr.uid;
}

/*
 * Whether the uid may talk to this daemon.
 *
 * The map is read fresh on every call: a reinstall changes the app's uid, and
 * the map is refreshed at every boot and by tools/refresh-control-uids.sh on
 * demand, so no restart of this daemon is needed for that to take effect.
 *
 * A missing or unreadable map authorises NOBODY. An empty map must never mean
 * "allow all", or a daemon that cannot read its own map would accept the world.
 */
static bool uid_allowed(int uid)
{
    FILE *f = fopen(kUidMapPath, "r");
    char line[256];
    bool allowed = false;

    if (f == NULL) {
        LOGE("cannot read %s: %s\n", kUidMapPath, strerror(errno));
        return false;
    }
    while (fgets(line, sizeof(line), f) != NULL) {
        char *end = NULL;
        long value = strtol(line, &end, 10);
        if (end == line) {
            continue;   /* not a "<uid> <package>" line */
        }
        if (value == (long)uid) {
            allowed = true;
            break;
        }
    }
    fclose(f);
    return allowed;
}

/*
 * One newline-terminated line, without the newline.
 *
 * A line that does not fit is an error: the request is malformed, and the
 * connection is dropped rather than guessed at.
 */
static bool read_line(int fd, char *buf, size_t n)
{
    size_t used = 0;

    while (used + 1 < n) {
        char c;
        ssize_t got = read(fd, &c, 1);
        if (got < 0) {
            if (errno == EINTR) {
                continue;
            }
            return false;
        }
        if (got == 0) {
            return false;   /* the peer closed before the line ended */
        }
        if (c == '\n') {
            buf[used] = '\0';
            return true;
        }
        buf[used++] = c;
    }
    return false;
}

/*
 * The length line and then exactly that many bytes.
 *
 * The length is a decimal byte count. A length over the cap is an error and
 * not a truncation: half a drirc is a drirc Mesa parses as broken.
 */
static bool read_body(int fd, char *buf, size_t cap, size_t *len)
{
    char line[64];
    char *end = NULL;
    long value;
    size_t want;
    size_t done = 0;

    if (!read_line(fd, line, sizeof(line))) {
        return false;
    }
    value = strtol(line, &end, 10);
    if (end == line || value < 0 || (unsigned long)value > cap) {
        return false;
    }
    while (*end == ' ' || *end == '\t') {
        end++;
    }
    if (*end != '\0') {
        return false;   /* trailing rubbish after the number */
    }
    want = (size_t)value;
    while (done < want) {
        ssize_t got = read(fd, buf + done, want - done);
        if (got < 0) {
            if (errno == EINTR) {
                continue;
            }
            return false;
        }
        if (got == 0) {
            return false;   /* the peer closed mid-body */
        }
        done += (size_t)got;
    }
    *len = want;
    return true;
}

/* Writes the whole buffer, retrying a short write. */
static bool write_all(int fd, const void *buf, size_t n)
{
    const char *p = (const char *)buf;

    while (n > 0) {
        ssize_t put = write(fd, p, n);
        if (put < 0) {
            if (errno == EINTR) {
                continue;
            }
            return false;
        }
        p += put;
        n -= (size_t)put;
    }
    return true;
}

/*
 * OK, with the length line and the body.
 *
 * The length line is always there, even for an empty body, so the reply has
 * the same shape whatever the verb answered.
 */
static bool reply_ok(int fd, const char *body, size_t len)
{
    char head[64];
    int n = snprintf(head, sizeof(head), "OK\n%zu\n", len);

    if (n < 0 || (size_t)n >= sizeof(head)) {
        return false;
    }
    if (!write_all(fd, head, (size_t)n)) {
        return false;
    }
    return len == 0 || write_all(fd, body, len);
}

/* ERR, with the reason. The client shows it and stops. */
static bool reply_err(int fd, const char *msg)
{
    char line[256];
    int n = snprintf(line, sizeof(line), "ERR %s\n", msg);

    if (n < 0 || (size_t)n >= sizeof(line)) {
        return false;
    }
    return write_all(fd, line, (size_t)n);
}

/*
 * Whether a path is inside one root, and nowhere else.
 *
 * The daemon runs as root and writes files, so a path is restricted to the port's own
 * trees: the runtime tree under /data/aopc, and the person's own drirc directory in the
 * emulated storage. Anything else -- /system, /data/data -- is refused. A path with a
 * ".." in it is refused outright rather than normalised, because normalising it and
 * then checking the prefix is two steps where one is enough.
 *
 * The directory part is resolved and checked as well. A symlinked directory inside
 * the tree would take the write somewhere else, and the rename that ends the write
 * replaces the file but not the directory it lives in.
 */
static bool path_in_root(const char *path, const char *root)
{
    char dir[PATH_MAX];
    char resolved[PATH_MAX];
    const char *slash;
    size_t len;

    if (strncmp(path, root, strlen(root)) != 0)
        return false;
    if (path[strlen(root)] != '/')
        return false;
    if (strstr(path, "..") != NULL)
        return false;

    /* The parent directory has to exist, and it has to resolve back into the tree. */
    slash = strrchr(path, '/');
    if (slash == NULL || (size_t)(slash - path) >= sizeof(dir))
        return false;
    len = (size_t)(slash - path);
    memcpy(dir, path, len);
    dir[len] = '\0';
    if (realpath(dir, resolved) == NULL)
        return false;
    if (strncmp(resolved, root, strlen(root)) != 0)
        return false;
    if (resolved[strlen(root)] != '\0' && resolved[strlen(root)] != '/')
        return false;
    return true;
}

/* The paths a WRITE or a READ may name. */
static bool path_allowed(const char *path)
{
    return path_in_root(path, AOPC_CONTROL_ROOT) ||
           path_in_root(path, AOPC_USER_ROOT);
}

/*
 * Whether two paths name the same file.
 *
 * A raw string comparison is not enough.  "/data/aopc/./control.uids" and
 * "/data/aopc//control.uids" are the same file as
 * "/data/aopc/control.uids", and a symlink inside the tree can name a
 * file in another directory of it -- so a rule written for the plain
 * spelling would be walked past by the other ones, and the file it protects
 * would be written all the same.  Both sides are therefore compared with
 * their directory resolved.
 *
 * A directory that cannot be resolved is compared as it was written: the
 * daemon refuses every path whose directory does not resolve (path_in_root),
 * so a file in a directory that is not there cannot be named at all.
 */
static bool same_file(const char *a, const char *b)
{
    char da[PATH_MAX];
    char db[PATH_MAX];
    char ra[PATH_MAX];
    char rb[PATH_MAX];
    const char *sa;
    const char *sb;
    size_t la;
    size_t lb;

    sa = strrchr(a, '/');
    sb = strrchr(b, '/');
    if (sa == NULL || sb == NULL)
        return strcmp(a, b) == 0;
    /* The last component has to be the same name. */
    if (strcmp(sa + 1, sb + 1) != 0)
        return false;

    la = (size_t)(sa - a);
    lb = (size_t)(sb - b);
    if (la >= sizeof(da) || lb >= sizeof(db))
        return false;
    memcpy(da, a, la);
    da[la] = '\0';
    memcpy(db, b, lb);
    db[lb] = '\0';

    if (realpath(da, ra) == NULL)
        snprintf(ra, sizeof(ra), "%s", da);
    if (realpath(db, rb) == NULL)
        snprintf(rb, sizeof(rb), "%s", db);
    return strcmp(ra, rb) == 0;
}

/*
 * The files a WRITE may not name.
 *
 * The daemon runs as root, so a write is a root write.  The app has the
 * run of the tree -- it writes the app list, the person's own drirc and the
 * runtime drirc under /data/aopc/dric -- and two of the files in there are
 * the port's boundary:
 *
 *   * control.uids is the daemon's AUTHORISATION -- the map of the uids
 *     allowed to talk to it, re-read on every accept.  An app that could
 *     write it could put any uid on the device into it, and that uid would
 *     then be able to run pm clear and am force-stop as root through this
 *     daemon.  The map is the seed's to write.
 *   * identity.env is the port's own PROPERTY TABLE -- the thing the whole
 *     identity is made of.  The app READS it (its page shows it) and never
 *     writes it: the image carries it and the seed copies it at every
 *     boot.  The port's half is not the player's to write.
 *
 * Everything else under the tree is the app's, and the path check above has
 * already refused anything outside it.
 */
static bool write_refused(const char *path)
{
    return same_file(path, kUidMapPath) ||
           same_file(path, AOPC_IDENTITY_ENV) ||
           same_file(path, AOPC_IDENTITY_APPLIED);
}

/*
 * Whether a directory may be listed.
 *
 * Only the person's own drirc directory is listed. The runtime tree is the daemon's
 * own bookkeeping, and there is nothing in it the app needs to see.
 */
static bool dir_allowed(const char *path)
{
    static const char kRoot[] = AOPC_USER_ROOT;
    struct stat st;

    if (strcmp(path, kRoot) != 0)
        return false;
    if (stat(path, &st) != 0)
        return false;
    return S_ISDIR(st.st_mode);
}

/*
 * A file's bytes, or -1 when it cannot be read.
 *
 * A file bigger than the cap is refused rather than truncated: half a drirc is a
 * drirc Mesa parses as broken, and a silent truncation is worse than a refusal.
 */
static int read_file(const char *path, char *buf, size_t cap, size_t *len)
{
    int fd;
    size_t done = 0;

    fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0)
        return -1;
    for (;;) {
        ssize_t got = read(fd, buf + done, cap - done);
        if (got < 0) {
            if (errno == EINTR)
                continue;
            close(fd);
            return -1;
        }
        if (got == 0)
            break;
        done += (size_t)got;
        if (done == cap) {
            /* Full, and there may be more. */
            char extra;
            got = read(fd, &extra, 1);
            if (got > 0) {
                close(fd);
                errno = EFBIG;
                return -1;
            }
            break;
        }
    }
    close(fd);
    *len = done;
    return 0;
}

/*
 * The identity table: the names of one table, and the rules about them.
 *
 * The names are pointers into the buffer that was parsed, so that buffer has to
 * outlive them: the daemon's own three do.
 */
struct identity_name {
    const char *name;
    size_t name_len;
    bool absent;
    const char *value;
    size_t value_len;
};

/*
 * One table's names.
 */
struct identity_names {
    struct identity_name *names;
    size_t count;
};

static struct identity_name gAppNames[kIdentityMaxNames];
static struct identity_name gImageNames[kIdentityMaxNames];
static struct identity_names gApp = { gAppNames, 0 };
static struct identity_names gImage = { gImageNames, 0 };

/* The table being read, the table that comes out of it, and the image's own. */
static char gTable[kIdentityTableMax];
static char gMerged[kIdentityTableMax];
static char gImageTable[kIdentityTableMax];

/* The three answers a name can have. */
#define kIdentityNameOk 0
#define kIdentityNameDuplicate 1
#define kIdentityNameTooMany 2

/*
 * The name in a set, or nothing.
 */
static const struct identity_name *identity_names_find(const struct identity_names *set,
                                                       const char *name, size_t len)
{
    size_t i;

    for (i = 0; i < set->count; i++) {
        if (set->names[i].name_len == len &&
            memcmp(set->names[i].name, name, len) == 0)
            return &set->names[i];
    }
    return NULL;
}

/*
 * Whether a name is already in the set.
 */
static bool identity_names_has(const struct identity_names *set, const char *name, size_t len)
{
    return identity_names_find(set, name, len) != NULL;
}

/*
 * One name, added to the set.
 *
 * A name that is already there is refused: the reader takes the LAST one, so a
 * table with a name twice says one thing and means another.
 */
static int identity_names_add(struct identity_names *set, const char *name, size_t name_len,
                               bool absent, const char *value, size_t value_len)
{
    if (identity_names_has(set, name, name_len))
        return kIdentityNameDuplicate;
    if (set->count >= kIdentityMaxNames)
        return kIdentityNameTooMany;
    set->names[set->count].name = name;
    set->names[set->count].name_len = name_len;
    set->names[set->count].absent = absent;
    set->names[set->count].value = value;
    set->names[set->count].value_len = value_len;
    set->count++;
    return kIdentityNameOk;
}

/*
 * The names, sorted.  The port's own table is in alphabetical order, and the
 * installed table is to look like it.
 */
static int compare_identity_names(const void *a, const void *b)
{
    const struct identity_name *x = a;
    const struct identity_name *y = b;
    size_t n = x->name_len < y->name_len ? x->name_len : y->name_len;
    int c = memcmp(x->name, y->name, n);

    if (c != 0)
        return c;
    if (x->name_len == y->name_len)
        return 0;
    return x->name_len < y->name_len ? -1 : 1;
}

/*
 * Whether a path names a file in the app's own directory, and nowhere else.
 *
 * The daemon runs as root and the APPLY verb reads a file the CALLER names, so
 * the path is restricted to the app's own directory.  A ".." is refused outright
 * rather than normalised, and the directory is resolved: a symlinked directory
 * inside the app's own space would take the read somewhere else.
 */
static bool app_path_allowed(const char *path)
{
    char dir[PATH_MAX];
    char resolved[PATH_MAX];
    char root[PATH_MAX];
    const char *slash;
    size_t len;

    if (path == NULL)
        return false;
    if (strncmp(path, AOPC_APP_FILES, strlen(AOPC_APP_FILES)) != 0)
        return false;
    if (path[strlen(AOPC_APP_FILES)] != '/')
        return false;
    if (strstr(path, "..") != NULL)
        return false;

    slash = strrchr(path, '/');
    if (slash == NULL || (size_t)(slash - path) >= sizeof(dir))
        return false;
    len = (size_t)(slash - path);
    memcpy(dir, path, len);
    dir[len] = '\0';
    if (realpath(dir, resolved) == NULL)
        return false;
    /* The root is resolved too: /data/data and /data/user/0 are not one string. */
    if (realpath(AOPC_APP_FILES, root) == NULL)
        snprintf(root, sizeof(root), "%s", AOPC_APP_FILES);
    if (strncmp(resolved, root, strlen(root)) != 0)
        return false;
    if (resolved[strlen(root)] != '\0' && resolved[strlen(root)] != '/')
        return false;
    return true;
}

/*
 * The table's shape, checked before anything is installed.
 *
 * A property line is "name=value" and an absent one is "absent.name"; a comment
 * and a blank line are allowed.  The text is parsed in place -- every line's
 * newline becomes a NUL -- and the names are kept as pointers into it.
 *
 * The two names the port's own rules forbid are refused here as well: the
 * platform's codename list is the platform's (an image that claims to be a
 * release platform does not boot with its own APEXes), and the device's language
 * is the owner's.
 */
/*
 * One table, parsed.
 *
 * The text is parsed in place -- every line's newline becomes a NUL -- and the
 * names are kept as pointers into it, so the buffer has to outlive them: the
 * daemon's own two do.
 */
static bool identity_parse(char *text, size_t len, struct identity_names *set,
                           char *why, size_t why_len)
{
    size_t pos = 0;

    set->count = 0;
    while (pos < len) {
        char *line = text + pos;
        char *nl = strchr(line, '\n');
        size_t line_len;
        int added;

        if (nl != NULL) {
            *nl = '\0';
            pos = (size_t)(nl - text) + 1;
        } else {
            pos = len;
        }
        line_len = strlen(line);
        if (line_len == 0 || line[0] == '#')
            continue;
        if (strncmp(line, "absent.", 7) == 0) {
            const char *name = line + 7;
            size_t name_len = line_len - 7;

            if (name_len == 0) {
                snprintf(why, why_len, "absent. with no name");
                return false;
            }
            added = identity_names_add(set, name, name_len, true, NULL, 0);
        } else {
            char *eq = strchr(line, '=');
            size_t name_len;
            size_t value_len;

            if (eq == NULL || eq == line) {
                snprintf(why, why_len, "'%.*s' is not a property",
                         (int)line_len, line);
                return false;
            }
            name_len = (size_t)(eq - line);
            value_len = strlen(eq + 1);
            added = identity_names_add(set, line, name_len, false, eq + 1, value_len);
        }
        if (added == kIdentityNameDuplicate) {
            snprintf(why, why_len, "a name is there twice");
            return false;
        }
        if (added == kIdentityNameTooMany) {
            snprintf(why, why_len, "the table has more names than the daemon keeps");
            return false;
        }
    }
    return true;
}

/*
 * The app's table, checked before anything is installed.
 *
 * On top of the shape, two rules of the app's own: a value the property layer
 * would cut is refused (a cut value is a value that lies), and the two names
 * the port's own rules forbid are refused as well -- the platform's codename
 * list is the platform's (an image that claims to be a release platform does not
 * boot with its own APEXes), and the device's language is the owner's.
 */
static bool identity_table_valid(char *text, size_t len, char *why, size_t why_len)
{
    size_t i;

    if (len > sizeof(gTable)) {
        snprintf(why, why_len, "the table is %zu bytes and the reader keeps %u",
                 len, (unsigned)kIdentityTableMax);
        return false;
    }
    if (!identity_parse(text, len, &gApp, why, why_len))
        return false;
    for (i = 0; i < gApp.count; i++) {
        if (!gApp.names[i].absent &&
            gApp.names[i].value_len >= kIdentityValueMax) {
            snprintf(why, why_len,
                     "%.*s is %zu bytes and the property layer cuts at %u",
                     (int)gApp.names[i].name_len, gApp.names[i].name,
                     gApp.names[i].value_len, (unsigned)kIdentityValueMax);
            return false;
        }
    }
    if (identity_names_has(&gApp, "ro.build.version.all_codenames",
                           sizeof("ro.build.version.all_codenames") - 1)) {
        snprintf(why, why_len, "the platform's codename list is the platform's");
        return false;
    }
    if (identity_names_has(&gApp, "ro.product.locale",
                           sizeof("ro.product.locale") - 1)) {
        snprintf(why, why_len, "the device's language is the owner's");
        return false;
    }
    return true;
}

/*
 * The app's table, with the image's hides merged into it.
 *
 * The port's hides are not the app's to take away: every "absent." name the
 * IMAGE's table declares stays declared, whatever the app's file says.  That is
 * the boundary this daemon exists to hold, and it is the reason the verb is the
 * daemon's and not the app's.
 *
 * The image's own values are the image's own values too: a name the app's file
 * does not carry keeps the image's value, so the installed table is the port's
 * table with the DEVICE's names moved, and not a table with holes in it.
 *
 * The order does not matter to the reader; the sorted order is what makes the
 * installed table look like the port's own.
 */
static int identity_merge(char *out, size_t cap, size_t *out_len)
{
    size_t image_len = 0;
    size_t used = 0;
    size_t i;
    char ignored[192];

    if (read_file(AOPC_IMAGE_IDENTITY_ENV, gImageTable, sizeof(gImageTable) - 1,
                  &image_len) != 0) {
        LOGE("cannot read the image's identity table %s: %s\n",
             AOPC_IMAGE_IDENTITY_ENV, strerror(errno));
        return -1;
    }
    gImageTable[image_len] = '\0';
    if (!identity_parse(gImageTable, image_len, &gImage, ignored, sizeof(ignored))) {
        LOGE("the image's identity table does not parse: %s\n", ignored);
        return -1;
    }

    qsort(gApp.names, gApp.count, sizeof(gApp.names[0]), compare_identity_names);
    qsort(gImage.names, gImage.count, sizeof(gImage.names[0]), compare_identity_names);

    /* The image's names: the port's own table. */
    for (i = 0; i < gImage.count; i++) {
        const struct identity_name *n = &gImage.names[i];
        const struct identity_name *app =
            identity_names_find(&gApp, n->name, n->name_len);
        int w;

        if (n->absent || (app != NULL && app->absent)) {
            /* The image's hide cannot be lifted, and the app's own hide stays. */
            w = snprintf(out + used, cap - used, "absent.%.*s\n",
                         (int)n->name_len, n->name);
        } else if (app != NULL) {
            w = snprintf(out + used, cap - used, "%.*s=%.*s\n",
                         (int)n->name_len, n->name,
                         (int)app->value_len, app->value);
        } else {
            w = snprintf(out + used, cap - used, "%.*s=%.*s\n",
                         (int)n->name_len, n->name,
                         (int)n->value_len, n->value);
        }
        if (w < 0 || (size_t)w >= cap - used) {
            LOGE("the merged table does not fit in %zu bytes\n", cap);
            return -1;
        }
        used += (size_t)w;
    }

    /* The names the app adds: the ones the port's own table does not carry. */
    for (i = 0; i < gApp.count; i++) {
        const struct identity_name *n = &gApp.names[i];
        int w;

        if (identity_names_has(&gImage, n->name, n->name_len))
            continue;
        if (n->absent) {
            w = snprintf(out + used, cap - used, "absent.%.*s\n",
                         (int)n->name_len, n->name);
        } else {
            w = snprintf(out + used, cap - used, "%.*s=%.*s\n",
                         (int)n->name_len, n->name,
                         (int)n->value_len, n->value);
        }
        if (w < 0 || (size_t)w >= cap - used) {
            LOGE("the merged table does not fit in %zu bytes\n", cap);
            return -1;
        }
        used += (size_t)w;
    }
    *out_len = used;
    return 0;
}

/*
 * The names of the .conf files in the person's own directory.
 *
 * Only ".conf" files are listed, because that is what Mesa reads: parseConfigDir()
 * parses every regular file whose name ends in ".conf" and skips the rest. A file with
 * another name would be invisible to Mesa, so it is invisible here too.
 *
 * The names come back sorted. Mesa parses the files in alphabetical order -- parseConfigDir()
 * sorts them with alphasort -- and a later file wins for the option it names, so the app's
 * own merge of the files has to be the merge Mesa makes.
 */
/* The publisher's lock: it is called from two threads. */
static pthread_mutex_t gPolicyLock = PTHREAD_MUTEX_INITIALIZER;

/*
 * The lines of a list file: one item per line, the comments and the empty
 * lines dropped.  The items are COPIED out, because the caller reads the
 * same file again for the next item.
 *
 * An item that does not fit the slot is NOT cut: a cut path is a rule about
 * a path that does not exist, and it would be published as if it were a
 * rule.  "refused" says so, and the caller publishes nothing.
 */
static size_t split_lines(char *text, char items[][kPolicyMaxPath], size_t max,
                          size_t width, bool *refused)
{
    size_t count = 0;
    char *line = text;

    while (line != NULL && *line != '\0') {
        char *next = strchr(line, '\n');
        char *item = line;
        size_t len;

        if (next != NULL)
            *next++ = '\0';
        while (*item == ' ' || *item == '\t')
            item++;
        len = strlen(item);
        while (len > 0 && (item[len - 1] == ' ' || item[len - 1] == '\t' || item[len - 1] == '\r'))
            item[--len] = '\0';
        if (item[0] != '\0' && item[0] != '#') {
            int n;

            /*
             * More items than the slots.  The rest would be dropped without a
             * word, and a dropped path is a path the game can see: the table
             * would look published and would cover less than the file says.
             * So the list is refused, and the port keeps the table it had.
             */
            if (count >= max) {
                *refused = true;
                return count;
            }
            /*
             * The item must fit the KERNEL's slot for it.  An item that
             * does not is refused, not cut: a cut name is a rule about a
             * package or a path that does not exist.
             */
            if (strlen(item) >= width) {
                *refused = true;
                return count;
            }
            n = snprintf(items[count], kPolicyMaxPath, "%s", item);
            if (n < 0 || (size_t)n >= kPolicyMaxPath) {
                *refused = true;
                return count;
            }
            count++;
        }
        line = next;
    }
    return count;
}

/*
 * The uid of every package on the app list, from the package manager's own list.
 *
 * The list is the package manager's own: one line per package, and the
 * second field is the uid.  The format belongs to the package manager and
 * is not stable -- Settings.java says "DO NOT MODIFY THIS FORMAT UNLESS
 * YOU CAN ALSO MODIFY ITS USERS FROM NATIVE CODE" and names exactly one
 * reader (system/core/libpackagelistparser) -- so it is read HERE, in the
 * port's own program, where a line that does not parse can be refused out
 * loud, and not in the kernel, where a second reader of an unstable
 * format is a second thing to keep in step.
 *
 * Only the packages on the app list are looked up: the list is scanned
 * once and every line is compared against the app list, so the map is as
 * long as the app list and not as long as the device's package list.
 *
 * A package the list does not name keeps no uid, and its rules are
 * published without one: they are matched by their name alone, which is
 * what the table was before the uid was in it.  That is the state a game
 * that renames itself walks out of, so the caller says which packages are
 * in it.
 */
/* The file writer, below. */
static int write_file(const char *path, const char *body, size_t len);

/*
 * Publish the uids of the packages on the list, for the identity's arming.
 *
 * One line per package: the uid, then the package's name.  The reader is the
 * zygote's parent (bionic's reader), and it takes the uid off the front of
 * the line; the name is there for the person who reads the file.
 *
 * A uid that is not an app's is not published: the system uids are the
 * framework's own, and root is the port's own.  A list that named root would
 * arm every root process on the port -- the port's daemon among them.
 */
static void publish_armed_uids(char packages[][kPolicyMaxPath],
                               size_t package_count, const unsigned int *uids)
{
    char text[4096];
    size_t used = 0;
    size_t i;
    size_t published = 0;

    for (i = 0; i < package_count; i++) {
        int n;

        if (uids == NULL || uids[i] == kNoUid || uids[i] < kAppUidStart)
            continue;
        n = snprintf(text + used, sizeof(text) - used, "%u %s\n", uids[i], packages[i]);
        if (n < 0 || (size_t)n >= sizeof(text) - used)
            break;
        used += (size_t)n;
        published++;
    }
    if (write_file(AOPC_IDENTITY_UIDS, text, used) != 0) {
        LOGE("cannot write %s: %s\n", AOPC_IDENTITY_UIDS, strerror(errno));
        return;
    }
    if (chmod(AOPC_IDENTITY_UIDS, 0600) != 0) {
        LOGE("cannot chmod %s: %s\n", AOPC_IDENTITY_UIDS, strerror(errno));
        return;
    }
    LOGI("published the armed uids: %zu package(s) carry the identity by their uid as well as by their name\n",
         published);
}

/*
 * The uids the last publish blindfolded.
 *
 * The switch is a persist. property, so it outlives the daemon that set it:
 * a package that leaves the list keeps its blindfold unless somebody takes
 * it away, and the daemon that set it is gone by then -- a reboot starts it
 * afresh with nothing in its memory.
 *
 * So the uids that were blindfolded are read from the daemon's OWN file: the
 * one it writes for the identity, which holds the same uids, and which is
 * read here BEFORE it is written again.  The file is the memory that
 * survives the restart.
 */
static size_t read_published_uids(unsigned int *uids, size_t max)
{
    static char text[4096];
    size_t len = 0;
    size_t count = 0;
    char *line;

    if (read_file(AOPC_IDENTITY_UIDS, text, sizeof(text) - 1, &len) != 0)
        return 0;
    text[len] = '\0';

    /* One line per package: the uid, then the package's name. */
    line = text;
    while (line != NULL && *line != '\0' && count < max) {
        char *next = strchr(line, '\n');
        unsigned int uid = 0;
        int digits = 0;

        if (next != NULL)
            *next++ = '\0';

        while (*line >= '0' && *line <= '9') {
            uid = uid * 10 + (unsigned int)(*line - '0');
            line++;
            digits++;
        }
        if (digits == 0) {
            line = next;
            continue;
        }
        uids[count++] = uid;
        line = next;
    }
    return count;
}

/*
 * The blindfold: the packages that carry the identity are blind to the mouse
 * as well.
 *
 * The port is a tablet and it is played with a mouse, and a game that carries
 * the identity is told that it is on a tablet: the blindfold keeps the mouse
 * out of the app's own list of devices, so the mouse is a device the app
 * cannot even name, and a click that arrives as a click is a click the app
 * cannot answer.  The player clicks the game's own button and the game does
 * not answer.
 *
 * So the click becomes a tap (the dispatcher's own rule), and the tap lands
 * under the tablet's own touch screen.  The switch is a property per uid --
 * persist.aopc.input.<uid>.hide_input -- and the uid is the one THIS
 * installation gave the app, so it is taken from the package manager's own
 * list and set again every time that list or the app list moves.
 *
 * The dispatcher reads the property on every click, so the tap is in force
 * at once; the app reads it once per process, so the mouse leaves the app's
 * own device list at the app's next start.
 *
 * The daemon runs as init, and init may set a property of a named type, so
 * the write needs no rule of its own.
 */
static void publish_blindfolds(size_t package_count, const unsigned int *uids)
{
    unsigned int wanted[kMaxBlindfolds];
    unsigned int previous[kMaxBlindfolds];
    size_t wanted_count = 0;
    size_t previous_count;
    size_t i;

    /* The uids of the last publish: they are the ones that may have to lose
     * the blindfold. */
    previous_count = read_published_uids(previous, kMaxBlindfolds);

    for (i = 0; i < package_count; i++) {
        unsigned int uid = (uids != NULL) ? uids[i] : kNoUid;
        char name[128];

        /* A uid that is not an app's is not an app: the system's own uids
         * and root are not games, and a game that carries the identity is
         * never one of them. */
        if (uid == kNoUid || uid < kAppUidStart)
            continue;
        if (wanted_count >= kMaxBlindfolds)
            break;
        wanted[wanted_count++] = uid;
        snprintf(name, sizeof(name), "persist.aopc.input.%u.hide_input", uid);
        if (__system_property_set(name, "1") != 0)
            LOGE("cannot set %s: %s\n", name, strerror(errno));
    }

    /* A package that is no longer on the list loses the blindfold: the
     * switch is per uid, and a uid that is left set is an app that cannot
     * see the mouse for ever. */
    for (i = 0; i < previous_count; i++) {
        size_t j;
        bool still = false;
        char name[128];

        for (j = 0; j < wanted_count; j++) {
            if (previous[i] == wanted[j]) {
                still = true;
                break;
            }
        }
        if (still)
            continue;
        snprintf(name, sizeof(name), "persist.aopc.input.%u.hide_input", previous[i]);
        if (__system_property_set(name, "0") != 0)
            LOGE("cannot clear %s: %s\n", name, strerror(errno));
    }

    LOGI("published the blindfolds: %zu package(s) are blind to the mouse\n", wanted_count);
}


static void resolve_package_uids(char packages[][kPolicyMaxPath],
                                 size_t package_count, unsigned int *uids)
{
    static char list_text[kPackageListMax];
    size_t list_len = 0;
    char *line;
    size_t i;

    for (i = 0; i < package_count; i++)
        uids[i] = kNoUid;

    if (read_file(AOPC_PACKAGE_LIST, list_text, sizeof(list_text) - 1, &list_len) != 0) {
        /*
         * The list is not there yet at the daemon's own start-up -- the
         * package manager writes it during the boot -- and that is not a
         * failure.  The rules are published without a uid and are matched
         * by their names alone until the list is there, and the daemon
         * republishes when it moves.
         */
        if (errno == ENOENT)
            LOGI("%s is not there yet: the rules are matched by their names alone until it is\n",
                 AOPC_PACKAGE_LIST);
        else
            LOGE("cannot read %s: %s\n", AOPC_PACKAGE_LIST, strerror(errno));
        return;
    }
    list_text[list_len] = '\0';

    line = list_text;
    while (line != NULL && *line != '\0') {
        char *next = strchr(line, '\n');
        char *name;
        char *value;
        unsigned int uid = 0;
        int digits = 0;

        if (next != NULL)
            *next++ = '\0';

        /* the name is the first field */
        name = line;
        while (*name == ' ' || *name == '\t')
            name++;
        value = name;
        while (*value && *value != ' ' && *value != '\t')
            value++;
        if (*value == '\0') {
            line = next;
            continue;               /* a line with one field is not a package */
        }
        *value++ = '\0';
        while (*value == ' ' || *value == '\t')
            value++;

        /* the uid is the second */
        if (*value < '0' || *value > '9') {
            line = next;
            continue;               /* the second field is not a number */
        }
        while (*value >= '0' && *value <= '9') {
            uid = uid * 10 + (unsigned int)(*value - '0');
            value++;
            digits++;
        }
        if (digits > 10) {
            line = next;
            continue;               /* not a uid: a uid has ten digits at most */
        }
        if (uid == kNoUid) {
            line = next;
            continue;               /* the list's own "this package has no uid" */
        }

        for (i = 0; i < package_count; i++) {
            if (uids[i] == kNoUid && strcmp(packages[i], name) == 0) {
                uids[i] = uid;
                break;
            }
        }
        line = next;
    }
}

/*
 * The uid added to the set the kernel's armed uids are compared against.
 *
 * The set is built from the RULES that are published and not from the
 * package list: a package whose every path is excepted has no rule at
 * all, and the kernel cannot arm a uid that no rule carries.
 */
static bool uid_wanted(unsigned int *wanted, size_t *count, unsigned int uid)
{
    size_t j;

    for (j = 0; j < *count; j++) {
        if (wanted[j] == uid)
            return true;
    }
    if (*count >= kPolicyMaxUids)
        return false;
    wanted[(*count)++] = uid;
    return true;
}

/*
 * The armed uids the kernel reports, read back from the knob.
 *
 * The knob's dump ends with the line that names the uids the table
 * carries:
 *
 *	# uid 10143 10071 10124
 *
 * That line is the kernel's own answer to "which uids are armed", and it
 * is the only part of the dump the daemon needs: the rules say what is
 * hidden and the uids say to whom.
 *
 * The read is a read of its own: the knob answers a read with the table
 * it holds NOW, so the answer is the table that was just written and not
 * the one before it.
 *
 * -1 when the knob cannot be read, or when it does not answer with its
 * uids at all.
 */
static int read_armed_uids(unsigned int *armed, size_t max)
{
    static char dump[kPolicyDumpMax];
    size_t len = 0;
    char *line;
    size_t count = 0;
    bool found = false;

    if (read_file(AOPC_POLICY_KNOB, dump, sizeof(dump) - 1, &len) != 0) {
        LOGE("cannot read %s back: %s\n", AOPC_POLICY_KNOB, strerror(errno));
        return -1;
    }
    dump[len] = '\0';

    line = dump;
    while (line != NULL && *line != '\0') {
        char *next = strchr(line, '\n');
        char *value;

        if (next != NULL)
            *next++ = '\0';
        if (strncmp(line, "# uid", 5) != 0) {
            line = next;
            continue;
        }
        found = true;
        value = line + 5;
        while (*value != '\0') {
            unsigned int uid = 0;
            int digits = 0;

            while (*value == ' ' || *value == '\t')
                value++;
            while (*value >= '0' && *value <= '9') {
                uid = uid * 10 + (unsigned int)(*value - '0');
                value++;
                digits++;
            }
            if (digits == 0)
                break;
            if (count < max)
                armed[count++] = uid;
        }
        break;
    }

    if (!found) {
        LOGE("%s does not answer with the uids it has armed\n", AOPC_POLICY_KNOB);
        return -1;
    }
    return (int)count;
}

/*
 * The kernel's armed uids against the ones that were published.
 *
 * A mismatch is a failure of the port's own policy and it is said out
 * loud, because the games are covered by the rules of the packages the
 * daemon published, and a uid the kernel armed that the daemon did not
 * publish is a process that is armed for nothing (measured 2026-12-12:
 * the launcher's uid and the test shim's uid, which belong to no rule
 * and to no package on the list).
 *
 * The other direction matters too: a uid the daemon published and the
 * kernel did not arm is a game that is NOT covered -- the rule is in the
 * table and the process does not answer to it.
 */
static bool verify_armed_uids(const unsigned int *wanted, size_t wanted_count)
{
    unsigned int armed[kPolicyMaxUids];
    int armed_count;
    size_t i;
    size_t j;
    bool ok = true;

    armed_count = read_armed_uids(armed, kPolicyMaxUids);
    if (armed_count < 0)
        return false;

    for (i = 0; i < wanted_count; i++) {
        bool found = false;

        for (j = 0; j < (size_t)armed_count; j++) {
            if (armed[j] == wanted[i]) {
                found = true;
                break;
            }
        }
        if (!found) {
            LOGE("the kernel did not arm the uid %u, which the daemon published\n",
                 wanted[i]);
            ok = false;
        }
    }
    for (j = 0; j < (size_t)armed_count; j++) {
        bool found = false;

        for (i = 0; i < wanted_count; i++) {
            if (wanted[i] == armed[j]) {
                found = true;
                break;
            }
        }
        if (!found) {
            LOGE("the kernel armed the uid %u, which the daemon did not publish\n",
                 armed[j]);
            ok = false;
        }
    }
    return ok;
}

/*
 * The kernel's path policy.
 *
 * The table lives in the kernel's memory, so it is EMPTY after every boot:
 * with an empty table the port's own x86 marks are visible to the game, and
 * the game names the port an emulator (measured 2026-12-07: the verdict
 * reads Win11X86 with an empty table and UnknownX86 with the table
 * published).  So the daemon publishes it: at its start-up, and whenever the
 * app list changes.
 *
 * The paths are the image's and the packages are the app list's -- the same
 * list the identity follows -- so the policy follows the player's own
 * choice, and a game that enters the list is covered at once: no reboot and
 * nothing to arm by hand.
 *
 * The kernel's write REPLACES the table, so the whole table goes every time.
 */
static void publish_path_policy_locked(void)
{
    static char paths_text[kPolicyTableMax];
    static char list_text[kAppListMax];
    static char table[kPolicyTableMax];
    static char paths[kPolicyMaxPaths][kPolicyMaxPath];
    /*
     * The packages are held in the wider slot and measured against the
     * kernel's own package limit (kPolicyMaxPkg) by split_lines(), which
     * is the one that matters: a name the kernel would refuse is refused
     * here too.
     */
    static char packages[kPolicyMaxPackages][kPolicyMaxPath];
    static char path_except[kPolicyMaxPaths][kPolicyMaxPkg];
    unsigned int uids[kPolicyMaxPackages];
    unsigned int wanted[kPolicyMaxUids];
    size_t wanted_count = 0;
    size_t paths_len = 0;
    size_t list_len = 0;
    size_t table_len = 0;
    size_t path_count;
    size_t package_count;
    unsigned int rules = 0;
    size_t i;
    size_t j;
    int fd;
    bool refused = false;

    if (read_file(AOPC_POLICY_PATHS, paths_text, sizeof(paths_text) - 1, &paths_len) != 0) {
        LOGE("cannot read %s: %s\n", AOPC_POLICY_PATHS, strerror(errno));
        return;
    }
    paths_text[paths_len] = '\0';

    if (read_file(AOPC_IDENTITY_APPS, list_text, sizeof(list_text) - 1, &list_len) != 0) {
        if (errno == ENOENT) {
            /* The list is gone: there is nothing left to cover, so the table
             * goes with it. */
            list_len = 0;
        } else {
            /* The list does not fit the reader's own buffer.  The reader
             * would cut it, and a cut list arms half the packages, so
             * nothing is published and the port keeps the table it had. */
            LOGE("cannot read %s: %s\n", AOPC_IDENTITY_APPS, strerror(errno));
            /* And NOBODY is armed by the uid either: the reader's own rule
             * is that a list that cannot be read is an empty list, and a
             * stale uid list would arm what the app list no longer names. */
            publish_armed_uids(packages, 0, uids);
            return;
        }
    }
    list_text[list_len] = '\0';

    path_count = split_lines(paths_text, paths, kPolicyMaxPaths, kPolicyMaxPath, &refused);
    /*
     * A path line may carry an EXCEPTION: "!<package> <path>" hides the path
     * from every package on the list EXCEPT that one.
     *
     * The port's own instrument is on the app list -- it has to be, it
     * measures what a game sees -- and it runs the translator's runner to
     * read the translator's version, which is the one thing the policy
     * denies.  So the runner carries the instrument as its exception, and
     * the games still do not see it.
     */
    for (j = 0; j < path_count; j++) {
        char *p = paths[j];
        char *sp;
        int n;

        if (p[0] != '!') {
            path_except[j][0] = '\0';
            continue;
        }
        sp = strchr(p + 1, ' ');
        if (sp == NULL) {
            LOGE("the path policy has an exception with no path: %s\n", p);
            return;
        }
        *sp = '\0';
        n = snprintf(path_except[j], sizeof(path_except[j]), "%s", p + 1);
        if (n < 0 || (size_t)n >= sizeof(path_except[j])) {
            LOGE("the path policy has an exception whose package does not fit: %s\n", p + 1);
            return;
        }
        /*
         * The PATH of the exception is a path like any other, and it goes
         * into the table under the kernel's own limit.  A path that is too
         * long is refused here, because the kernel refuses the WHOLE write
         * for it -- and one long path takes every rule down with it.
         */
        if (strlen(sp + 1) >= kPolicyMaxPath) {
            LOGE("the path policy has an exception whose path does not fit: %s\n", sp + 1);
            return;
        }
        memmove(paths[j], sp + 1, strlen(sp + 1) + 1);
    }
    package_count = split_lines(list_text, packages, kPolicyMaxPackages, kPolicyMaxPkg, &refused);
    if (refused) {
        LOGE("the path policy has more paths or packages than the daemon keeps, or one that does not fit a rule: it was not published\n");
        return;
    }

    /*
     * The uid of every package on the list, from the package manager's own
     * list.  The daemon resolves them and publishes them WITH the rule:
     * the kernel does not read that list (2026-12-12), because the list's
     * format is not the kernel's to keep in step with, and because a rule
     * that learned its uid from the first process that used the name took
     * the rule with it.
     */
    resolve_package_uids(packages, package_count, uids);

    /*
     * The same list, for the blindfold: the packages that carry the identity
     * are blind to the mouse as well, so a click on their screen is a tap.
     *
     * This one goes FIRST, and the order is the point: the blindfold reads
     * the file the identity writes -- the uids of the LAST publish -- to know
     * which blindfolds it may have to take away.  Read it after the
     * identity has written it and the file says what is wanted now, and
     * nothing is ever taken away.
     */
    publish_blindfolds(package_count, uids);

    /*
     * The same uids, published for the IDENTITY.
     *
     * The kernel's half of the port's hiding is keyed on the uid already:
     * the rule carries it, and a process that renames itself keeps it.  The
     * property half was keyed on the NAME, and the name is the one thing a
     * packer can change -- the packers that ship with the games rename the
     * game to the name of a system app, about 0.12 s into the process's
     * life.
     *
     * So the uids are published here as well, in a file the zygote's parent
     * reads before every fork: a process whose uid is on this list carries
     * the identity even when its name is not the package's name.  The uid is
     * assigned at install time and the process cannot change it -- and no
     * pid is involved anywhere in it.
     *
     * The file is the daemon's own: an image knows no uid.
     */
    publish_armed_uids(packages, package_count, uids);

    /*
     * A package with no uid is matched by its name alone, and a game that
     * renames itself walks out of it.  It is said out loud: this is the
     * state a packer walks out of, and the owner is the one who can fix
     * it (install the package, or take it off the list).
     */
    {
        char missing[512];
        size_t used = 0;
        size_t missing_count = 0;

        for (i = 0; i < package_count; i++) {
            int n;

            if (uids[i] != kNoUid)
                continue;
            missing_count++;
            n = snprintf(missing + used, sizeof(missing) - used, "%s%s",
                         used == 0 ? "" : ", ", packages[i]);
            if (n < 0 || (size_t)n >= sizeof(missing) - used)
                break;
            used += (size_t)n;
        }
        if (missing_count > 0)
            LOGI("%zu package(s) on the list have no uid in the package manager's list, and their rules are matched by their name alone: %s\n",
                 missing_count, missing);
    }

    /*
     * More rules than the kernel keeps would be dropped without a word, and
     * the games at the end of the list would keep seeing the port's marks.
     * That is not published: the port keeps the table it had.
     */
    if (path_count > 0 && package_count * path_count > kPolicyMaxRules) {
        LOGE("the path policy needs %zu rules (%zu packages x %zu paths) and the kernel keeps %u: it was not published\n",
             package_count * path_count, package_count, path_count,
             (unsigned int)kPolicyMaxRules);
        return;
    }

    for (i = 0; i < package_count; i++) {
        for (j = 0; j < path_count; j++) {
            int n;
            /* The exception: this one package keeps the path. */
            if (path_except[j][0] != '\0' && strcmp(path_except[j], packages[i]) == 0) {
                continue;
            }
            /*
             * The rule names the package, its uid and the path.  The uid
             * is what a packer cannot change, and the kernel reads it out
             * of the rule (2026-12-12).  A package with no uid is written
             * without one, and the kernel matches it by its name alone.
             */
            if (uids[i] != kNoUid) {
                /*
                 * The uid the kernel will be armed with, and the set it is
                 * compared against after the write.  It is added here, where
                 * the rule is written, because the kernel arms the uids its
                 * RULES carry: a package whose every path is excepted has no
                 * rule, and the kernel cannot arm a uid that no rule names.
                 */
                if (!uid_wanted(wanted, &wanted_count, uids[i])) {
                    LOGE("the path policy has more packages with a uid than the kernel's fast path holds (%u): it was not published\n",
                         (unsigned int)kPolicyMaxUids);
                    return;
                }
                n = snprintf(table + table_len, sizeof(table) - table_len, "%s %u %s\n",
                             packages[i], uids[i], paths[j]);
            } else {
                n = snprintf(table + table_len, sizeof(table) - table_len, "%s %s\n",
                             packages[i], paths[j]);
            }
            if (n < 0 || (size_t)n >= sizeof(table) - table_len) {
                LOGE("the path policy does not fit: %u rules, %zu bytes\n", rules, table_len);
                return;
            }
            table_len += (size_t)n;
            rules++;
        }
    }

    fd = open(AOPC_POLICY_KNOB, O_WRONLY | O_CLOEXEC);
    if (fd < 0) {
        LOGE("cannot open %s: %s\n", AOPC_POLICY_KNOB, strerror(errno));
        return;
    }
    if (write(fd, table, table_len) != (ssize_t)table_len) {
        LOGE("cannot write %s: %s\n", AOPC_POLICY_KNOB, strerror(errno));
        close(fd);
        return;
    }
    close(fd);

    /*
     * THE KNOB IS READ BACK, and the armed uids are compared with the ones
     * that were published (2026-12-12).
     *
     * A write that says "written" is not proof that the kernel took the
     * table: the kernel refuses a table whole, and it used to arm a uid
     * that the publisher never named (the learning, measured on the port
     * on the same day: the launcher and the test shim).  So the knob is
     * read and the two sets are compared, and a difference is said out
     * loud -- a game that is not covered is not covered silently.
     */
    if (verify_armed_uids(wanted, wanted_count))
        LOGI("published the path policy: %u rules, %zu armed uid(s), and the kernel agrees\n",
             rules, wanted_count);
    else
        LOGE("published the path policy: %u rules, %zu armed uid(s), and the kernel does NOT agree\n",
             rules, wanted_count);
}

/*
 * The publisher is called from two threads: the one that answers the Games
 * Manager and the one that watches the app list.  They share the buffers the
 * table is built in, so the table is built under a lock -- without it, two
 * calls at once can splice two lists into one table, and the kernel would be
 * given rules that belong to neither.
 */
static void publish_path_policy(void)
{
    pthread_mutex_lock(&gPolicyLock);
    publish_path_policy_locked();
    pthread_mutex_unlock(&gPolicyLock);
}

/*
 * The app list's size and mtime: the policy is republished when they move.
 *
 * The list is the daemon's own file, so a change made by the Games Manager
 * is seen by the WRITE verb at once; this is for a list that was edited with
 * a text editor, and for the daemon's own start-up.
 */
static long long gAppListSize = -1;
static long long gAppListMtime = -1;

/*
 * The package list's size and mtime, and the same answer for the uid.
 *
 * The kernel takes each package's uid from the package manager's list, so a
 * package that was installed AFTER the policy was published has no uid yet
 * -- and the uid is exactly what a game that renames itself needs.  So the
 * policy is republished when the package list moves: a game that is
 * reinstalled (which gives it a new uid) is picked up without a reboot.
 */
static long long gPkgListSize = -1;
static long long gPkgListMtime = -1;

/*
 * Did the package list move?  The file is the package manager's, and it is
 * rewritten when a package comes or goes.
 */
static bool package_list_changed(void)
{
    struct stat st;

    if (stat(AOPC_PACKAGE_LIST, &st) != 0) {
        if (gPkgListSize != -1) {
            gPkgListSize = -1;
            gPkgListMtime = -1;
            return true;
        }
        return false;
    }
    if ((long long)st.st_size == gPkgListSize &&
        (long long)st.st_mtime == gPkgListMtime)
        return false;
    gPkgListSize = (long long)st.st_size;
    gPkgListMtime = (long long)st.st_mtime;
    return true;
}

static void publish_policy_if_list_changed(void)
{
    struct stat st;
    bool changed = false;

    pthread_mutex_lock(&gPolicyLock);
    if (stat(AOPC_IDENTITY_APPS, &st) != 0) {
        if (gAppListSize != -1) {
            /* The list is gone: there is nothing left to cover. */
            gAppListSize = -1;
            gAppListMtime = -1;
            changed = true;
        }
    } else if ((long long)st.st_size != gAppListSize ||
               (long long)st.st_mtime != gAppListMtime) {
        gAppListSize = (long long)st.st_size;
        gAppListMtime = (long long)st.st_mtime;
        changed = true;
    }
    if (package_list_changed())
        changed = true;
    if (changed)
        publish_path_policy_locked();
    pthread_mutex_unlock(&gPolicyLock);
}

static int compare_names(const void *a, const void *b)
{
    return strcmp((const char *)a, (const char *)b);
}

static int list_conf_files(const char *dir, char *buf, size_t cap, size_t *len)
{
    DIR *d;
    struct dirent *entry;
    char names[kMaxListedNames][256];
    int count = 0;
    int i;
    size_t used = 0;

    d = opendir(dir);
    if (d == NULL)
        return -1;
    while ((entry = readdir(d)) != NULL) {
        size_t n = strlen(entry->d_name);
        if (n <= 5 || strcmp(entry->d_name + n - 5, ".conf") != 0)
            continue;
        if (n >= sizeof(names[0]) || count >= kMaxListedNames)
            continue;
        memcpy(names[count++], entry->d_name, n + 1);
    }
    closedir(d);

    qsort(names, (size_t)count, sizeof(names[0]), compare_names);

    for (i = 0; i < count; i++) {
        size_t n = strlen(names[i]);
        if (used + n + 2 > cap)
            break;
        memcpy(buf + used, names[i], n);
        used += n;
        buf[used++] = '\n';
    }
    *len = used;
    return 0;
}

/*
 * The write is atomic: a temporary file beside the target, fsync, then a rename.
 * A half-written drirc is a drirc Mesa parses as broken, and the runtime file is
 * read by every game that starts.
 */
static int write_file(const char *path, const char *body, size_t len)
{
    char tmp[PATH_MAX];
    int fd;
    int n;
    size_t done = 0;

    n = snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    if (n < 0 || (size_t)n >= sizeof(tmp))
        return -1;
    /*
     * O_NOFOLLOW: the temporary file must be a new file, not something that was
     * already there. The rename at the end replaces the target anyway, so a
     * planted temporary file would only be a way to write through it.
     */
    fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0644);
    if (fd < 0)
        return -1;
    /*
     * 0644, and not whatever the umask left.
     *
     * The daemon runs with init's umask, which is 077, so the file would be 0600
     * root:root. The mode on the open() is only the MODE the file is created with,
     * and the umask takes bits away from it: a file under /data/aopc that the Games
     * Manager writes and a game process then reads would be one the game cannot
     * open at all -- and a game that cannot read the file is a game that is not
     * spoofed, with nothing in the log to say why.
     *
     * The same reasoning is in project_one(), for the drirc projection.
     */
    if (fchmod(fd, 0644) != 0) {
        LOGE("cannot chmod the temporary file %s: %s\n", tmp, strerror(errno));
    }
    while (done < len) {
        ssize_t put = write(fd, body + done, len - done);
        if (put <= 0) {
            if (put < 0 && errno == EINTR)
                continue;
            close(fd);
            unlink(tmp);
            return -1;
        }
        done += (size_t)put;
    }
    if (fsync(fd) != 0) {
        close(fd);
        unlink(tmp);
        return -1;
    }
    close(fd);
    if (rename(tmp, path) != 0) {
        unlink(tmp);
        return -1;
    }
    return 0;
}

/*
 * The table, installed.
 *
 * The live table is the port's half and the copy is the player's choice: the
 * seed writes the image's table over the live one at every boot, and the daemon
 * puts the choice back when it starts (see identity_reapply()).
 *
 * Both are 0600.  write_file() creates 0644 and the rename carries that mode
 * over, so the chmod after it is what makes them 0600 -- and the identity files
 * are the port's own.
 */

/*
 * The guest's cpuinfo: the file, and what it has to hold.
 *
 * The port's own file has a shape: a processor block per core, a Features line and
 * a Hardware line that names ONE SoC.  The shape, the core count and the Features
 * line are the translator's and do not move -- only the Hardware line's SoC does,
 * for a profile whose SoC is a different one.
 *
 * A file that does not hold that shape is refused: the translator drops a file over
 * 16 KB outright, and a guest with no cpuinfo is a guest that answers nothing.
 */
static char gCpuinfo[kCpuinfoMax];

static bool cpuinfo_valid(const char *text, size_t len, char *why, size_t why_len)
{
    bool processors = false;
    bool features = false;
    bool hardware = false;
    size_t pos = 0;

    if (len > sizeof(gCpuinfo)) {
        snprintf(why, why_len,
                 "the cpuinfo is %zu bytes and the translator drops it over %u",
                 len, (unsigned)kCpuinfoMax);
        return false;
    }
    while (pos < len) {
        const char *line = text + pos;
        const char *nl = strchr(line, '\n');

        if (nl != NULL)
            pos = (size_t)(nl - text) + 1;
        else
            pos = len;
        if (strncmp(line, "processor\t: ", 12) == 0)
            processors = true;
        else if (strncmp(line, "Features\t: ", 10) == 0)
            features = true;
        else if (strncmp(line, "Hardware\t: ", 11) == 0)
            hardware = true;
    }
    if (!processors) {
        snprintf(why, why_len, "the cpuinfo has no processor block");
        return false;
    }
    if (!features) {
        snprintf(why, why_len, "the cpuinfo has no Features line");
        return false;
    }
    if (!hardware) {
        snprintf(why, why_len, "the cpuinfo has no Hardware line");
        return false;
    }
    return true;
}

/*
 * The cpuinfo, installed.
 *
 * The copy is written first and the mount second: the copy is the port's own file
 * (and what the seed writes at every boot), and the mount is what makes the guest
 * read it.  A mount that fails is not a failed install -- the copy is there and the
 * table is in force -- so the caller is told which of the two happened.
 *
 * The umount first is the seed's own trick: a second apply re-points the mount
 * instead of stacking it on the old inode.
 */
/*
 * A file, mounted over the image's copy of the guest's cpuinfo.
 *
 * The umount first is the seed's own trick: a second mount re-points the mount
 * instead of stacking it on the old inode.
 */
static int cpuinfo_mount(const char *source)
{
    umount2(AOPC_CPUINFO_TARGET, MNT_DETACH);
    if (mount(source, AOPC_CPUINFO_TARGET, NULL, MS_BIND, NULL) != 0) {
        LOGE("cannot bind mount %s over %s: %s\n", source, AOPC_CPUINFO_TARGET,
             strerror(errno));
        return -1;
    }
    return 0;
}
/*
 * The image's own copy of the guest's cpuinfo, back.
 *
 * The mount comes off and the image's file shows through: it IS the port's own
 * cpuinfo (the seed copies it to AOPC_CPUINFO_PORT at every boot), so the
 * guest reads the port's own SoC again without a mount.
 *
 * The mount is what the games could see: a bind mount puts the translator's
 * path in the host's mount table, and every app can read that table
 * (measured 2026-12-21: the one /proc/mounts line the games could read was
 * the translator's own cpuinfo mount).  So the port's own cpuinfo is served
 * with no mount at all.
 */
static int cpuinfo_unmount(void)
{
    if (umount2(AOPC_CPUINFO_TARGET, MNT_DETACH) != 0 && errno != EINVAL) {
        LOGE("cannot unmount %s: %s\n", AOPC_CPUINFO_TARGET, strerror(errno));
        return -1;
    }
    return 0;
}

/*
 * Is this the port's own cpuinfo -- the one the image carries?
 *
 * The image's copy IS the port's own (a real SM8550 dump), and the seed keeps
 * a copy of it at AOPC_CPUINFO_PORT at every boot.  So a file that says the
 * same thing as that one is the file that is already in place, and it needs no
 * mount: the translator reads the image's file and is given exactly this.
 */
static bool cpuinfo_is_port_own(const char *text, size_t len)
{
    char own[kCpuinfoMax];
    size_t own_len = 0;

    if (read_file(AOPC_CPUINFO_PORT, own, sizeof(own) - 1, &own_len) != 0)
        return false;
    return own_len == len && !memcmp(own, text, len);
}

static int cpuinfo_install(const char *text, size_t len)
{
    if (write_file(AOPC_CPUINFO_APPLIED, text, len) != 0) {
        LOGE("cannot write the guest's cpuinfo: %s\n", strerror(errno));
        return -1;
    }
    if (chmod(AOPC_CPUINFO_APPLIED, 0644) != 0) {
        LOGE("cannot chmod the guest's cpuinfo: %s\n", strerror(errno));
        return -1;
    }
    /*
     * The port's own cpuinfo is the image's own copy, so a file that says the
     * same thing needs no mount.  A mount would put the translator's path in
     * the host's mount table, and every app can read that table.
     */
    if (cpuinfo_is_port_own(text, len))
        return cpuinfo_unmount() == 0 ? 0 : 1;
    if (cpuinfo_mount(AOPC_CPUINFO_APPLIED) != 0)
        return 1;
    return 0;
}


/*
 * The port's own guest cpuinfo, back.
 *
 * A profile with no cpuinfo of its own leaves the guest's SoC as the port's own.
 * The image's copy IS the port's own (the seed copies it to AOPC_CPUINFO_PORT at
 * every boot), so putting it back is UNMOUNTING: what is under the mount is the
 * image's file, and it says what the port's own says.  Without this, a profile
 * with a cpuinfo followed by one without would leave the guest naming the FIRST
 * profile's SoC -- and the table and the guest would disagree, which is the one
 * thing a profile must not do.
 */
static int cpuinfo_restore(void)
{
    int mounted = cpuinfo_unmount();

    /*
     * The daemon's own copy goes: it held the LAST profile's cpuinfo, and the
     * applied profile has none of its own, so the file must not be there for the
     * next boot to mount it again.
     */
    unlink(AOPC_CPUINFO_APPLIED);
    return mounted == 0 ? 0 : 1;
}
/*
 * The table, installed.
 *
 * The live table is the port's half and the copy is the player's choice: the
 * seed writes the image's table over the live one at every boot, and the daemon
 * puts the choice back when it starts (see identity_reapply()).
 *
 * Both are 0600.  write_file() creates 0644 and the rename carries that mode
 * over, so the chmod after it is what makes them 0600 -- and the identity files
 * are the port's own.
 */
static int identity_install(const char *text, size_t len)
{
    if (write_file(AOPC_IDENTITY_ENV, text, len) != 0)
        return -1;
    if (chmod(AOPC_IDENTITY_ENV, 0600) != 0)
        return -1;
    if (write_file(AOPC_IDENTITY_APPLIED, text, len) != 0)
        return -1;
    if (chmod(AOPC_IDENTITY_APPLIED, 0600) != 0)
        return -1;
    return 0;
}
/*
 * The port's table, back.
 *
 * The image's own table goes over the live one, the copy the daemon kept for the
 * boot is removed, and the guest's cpuinfo is the port's own again.  The player
 * who has changed the device's identity must be able to put it back without a PC
 * and a cable.
 */
static int identity_revert(void)
{
    size_t len = 0;

    if (read_file(AOPC_IMAGE_IDENTITY_ENV, gImageTable, sizeof(gImageTable) - 1,
                  &len) != 0) {
        LOGE("cannot read the image's identity table %s: %s\n",
             AOPC_IMAGE_IDENTITY_ENV, strerror(errno));
        return -1;
    }
    gImageTable[len] = '\0';
    if (identity_install(gImageTable, len) != 0)
        return -1;
    unlink(AOPC_IDENTITY_APPLIED);
    cpuinfo_restore();
    return 0;
}

/*
 * The player's choice, put back.
 *
 * The seed writes the image's table over the live one at every boot, and the
 * daemon starts after the seed -- so the daemon puts the choice back when it
 * starts.  Without this the choice would be gone after the next reboot, and a
 * player who changed the device's identity would find that the port has
 * forgotten it.
 *
 * The table is merged with the image's hygiene AGAIN, because the image's table
 * may have moved since the apply: the choice is the player's, and the port's
 * hides are the port's.
 */
static void identity_reapply(void)
{
    size_t len = 0;
    size_t merged_len = 0;
    char why[192];

    if (read_file(AOPC_IDENTITY_APPLIED, gTable, sizeof(gTable) - 1, &len) != 0)
        return;  /* nothing was applied: the port's own table is the port's own */
    gTable[len] = '\0';
    if (!identity_table_valid(gTable, len, why, sizeof(why))) {
        LOGE("cannot re-apply the identity table: %s\n", why);
        return;
    }
    if (identity_merge(gMerged, sizeof(gMerged), &merged_len) != 0)
        return;
    if (identity_install(gMerged, merged_len) != 0)
        return;
    /*
     * The guest's cpuinfo, if the applied profile carried one of its own: the
     * daemon's copy holds it, and it is the copy that is mounted.
     */
    if (access(AOPC_CPUINFO_APPLIED, R_OK) == 0) {
        char cpuinfo[kCpuinfoMax];
        size_t cpuinfo_len = 0;

        if (read_file(AOPC_CPUINFO_APPLIED, cpuinfo, sizeof(cpuinfo) - 1,
                      &cpuinfo_len) == 0) {
            cpuinfo[cpuinfo_len] = '\0';
            if (cpuinfo_valid(cpuinfo, cpuinfo_len, why, sizeof(why)))
                cpuinfo_mount(AOPC_CPUINFO_APPLIED);
            else
                LOGE("cannot re-apply the guest's cpuinfo: %s\n", why);
        }
    }
    LOGI("re-applied the identity table (%zu bytes)\n", merged_len);
}


/*
 * The projection: the person's own copy of the drirc, copied into the directory Mesa
 * reads.
 *
 * The copy is mechanical -- the same bytes -- and it is refreshed when the source
 * changes. That is what makes a file edited with a text editor work: the watcher
 * notices the change and copies it, and the next launch of the game sees it.
 *
 * The state kept here is what the daemon last copied: the name, the size and the
 * modification time of every file. A file whose state is unchanged is not copied again.
 */
#define kMaxProjectedFiles 64

struct projected {
    char name[128];
    long long size;
    long long mtime;
};

static struct projected gProjected[kMaxProjectedFiles];
static int gProjectedCount;
static pthread_mutex_t gProjectionLock = PTHREAD_MUTEX_INITIALIZER;

/* Whether a name is one Mesa would parse: parseConfigDir() takes the ".conf" files. */
static bool ends_with_conf(const char *name)
{
    size_t n = strlen(name);
    return n > 5 && strcmp(name + n - 5, ".conf") == 0;
}

/* The record of a file, or -1 when there is none. */
static int find_projected(const char *name)
{
    int i;
    for (i = 0; i < gProjectedCount; i++) {
        if (strcmp(gProjected[i].name, name) == 0)
            return i;
    }
    return -1;
}

static void remember_projected(const char *name, const struct stat *st)
{
    int idx = find_projected(name);
    if (idx < 0) {
        if (gProjectedCount >= kMaxProjectedFiles)
            return;
        idx = gProjectedCount++;
        snprintf(gProjected[idx].name, sizeof(gProjected[idx].name), "%s", name);
    }
    gProjected[idx].size = (long long)st->st_size;
    gProjected[idx].mtime = (long long)st->st_mtime;
}

/* One file: copied into the runtime directory when it has changed. */
static void project_one(const char *name)
{
    char src[PATH_MAX];
    char dst[PATH_MAX];
    struct stat st;
    char *buf;
    size_t len = 0;
    int idx;

    if (snprintf(src, sizeof(src), "%s/%s", AOPC_USER_ROOT, name) >= (int)sizeof(src))
        return;
    if (snprintf(dst, sizeof(dst), "%s/%s", AOPC_RUNTIME_DRIC, name) >= (int)sizeof(dst))
        return;
    if (stat(src, &st) != 0 || !S_ISREG(st.st_mode))
        return;

    idx = find_projected(name);
    if (idx >= 0 && gProjected[idx].size == (long long)st.st_size &&
        gProjected[idx].mtime == (long long)st.st_mtime)
        return;   /* unchanged */

    buf = malloc(kMaxProjectedFile);
    if (buf == NULL)
        return;
    if (read_file(src, buf, kMaxProjectedFile, &len) != 0) {
        LOGE("cannot read %s: %s\n", src, strerror(errno));
        free(buf);
        return;
    }
    if (write_file(dst, buf, len) != 0) {
        LOGE("cannot write the projection %s: %s\n", dst, strerror(errno));
        free(buf);
        return;
    }
    /*
     * 0644, and not whatever the umask left. The daemon runs with init's umask, which
     * is 077, so the file would be 0600 root:root -- and a game process runs as the
     * game's own uid, so it could not read it. The file is read by every game that
     * starts, and a projection nobody can read is a projection that does nothing.
     *
     * The SELinux side is the port's policy: /data/aopc is aopc_runtime_file, and
     * appdomain may read it.
     */
    if (chmod(dst, 0644) != 0) {
        LOGE("cannot chmod the projection %s: %s\n", dst, strerror(errno));
    }
    free(buf);
    remember_projected(name, &st);
    LOGI("projected %s -> %s (%zu bytes)\n", src, dst, len);
}

/*
 * A file that is no longer in the person's directory is not in the runtime one either.
 *
 * A drirc that was deleted has to stop being applied, or the way to take a spoof away
 * would be to delete the file and watch nothing happen.
 */
static void drop_missing(void)
{
    int i = 0;
    while (i < gProjectedCount) {
        char src[PATH_MAX];
        char dst[PATH_MAX];
        struct stat st;

        snprintf(src, sizeof(src), "%s/%s", AOPC_USER_ROOT, gProjected[i].name);
        snprintf(dst, sizeof(dst), "%s/%s", AOPC_RUNTIME_DRIC, gProjected[i].name);
        if (stat(src, &st) == 0) {
            i++;
            continue;
        }
        if (unlink(dst) == 0)
            LOGI("dropped the projection %s\n", dst);
        gProjected[i] = gProjected[gProjectedCount - 1];
        gProjectedCount--;
    }
}

/*
 * The whole projection: what is in the person's directory is what is in the runtime
 * one.
 */
static void project_dric(void)
{
    DIR *d;
    struct dirent *entry;

    pthread_mutex_lock(&gProjectionLock);

    /*
     * The directories may not be there yet. The emulated storage is mounted late, and
     * the person may have deleted their own directory; either way there is nothing to
     * copy and no reason to fail over it.
     */
    mkdir(AOPC_USER_ROOT, 0777);
    mkdir(AOPC_RUNTIME_DRIC, 0755);

    d = opendir(AOPC_USER_ROOT);
    if (d != NULL) {
        while ((entry = readdir(d)) != NULL) {
            if (!ends_with_conf(entry->d_name))
                continue;
            project_one(entry->d_name);
        }
        closedir(d);
    }
    drop_missing();

    pthread_mutex_unlock(&gProjectionLock);
}

/*
 * The watcher.
 *
 * The daemon answers one request per connection and is otherwise idle, so this thread
 * does the one thing that has to happen without being asked: it notices that a file was
 * edited with a text editor and copies it where Mesa will read it.
 */
static void *watch_dric(void *arg)
{
    (void)arg;
    for (;;) {
        struct timespec ts;
        ts.tv_sec = kWatchSeconds;
        ts.tv_nsec = 0;
        project_dric();
        publish_policy_if_list_changed();
        nanosleep(&ts, NULL);
    }
    return NULL;
}

/*
 * A package name is a package name: letters, digits, dots and underscores.
 *
 * The name goes into an exec() argument, so anything else is refused here
 * rather than passed on. A name is not a path and not a shell word.
 */
static bool package_name_allowed(const char *name)
{
    if (name == NULL || name[0] == '\0')
        return false;
    for (const char *p = name; *p != '\0'; p++) {
        if (!isalnum((unsigned char)*p) && *p != '.' && *p != '_')
            return false;
    }
    return true;
}

/*
 * WHICH PACKAGES MAY BE CLOSED AND WHICH MAY BE ERASED.
 *
 * The daemon is root, and the two verbs run `am force-stop` and `pm clear`
 * as root: without a rule, any uid in the map could name any package on the
 * device -- including the device's own -- and a name that is not even
 * installed would be handed to the package manager.
 *
 * The rule is the package manager's own list: the package must be INSTALLED,
 * and it must be an APP -- a uid in the app range, 10000 and up -- and not
 * one of the device's own system packages.  The system's own packages are
 * the ones whose data is worth protecting: erasing
 * com.android.providers.settings is a device that does not come back.
 *
 * The identity's app list is NOT the rule, and the reason is the clean-data
 * switch: it is offered for a game whose identity is OFF, and a game whose
 * identity is off is not in that list any more.  The list holds the packages
 * that CARRY the identity, not the packages the player manages.
 */
static bool package_may_be_touched(const char *name)
{
    static char list_text[kPackageListMax];
    size_t list_len = 0;
    size_t name_len = strlen(name);
    char *line;

    if (read_file(AOPC_PACKAGE_LIST, list_text, sizeof(list_text) - 1, &list_len) != 0)
        return false;
    list_text[list_len] = '\0';

    line = list_text;
    while (line != NULL && *line != '\0') {
        char *next = strchr(line, '\n');
        char *value;
        char *end;
        unsigned int uid = 0;
        int digits = 0;

        if (next != NULL)
            *next++ = '\0';

        value = line;
        while (*value == ' ' || *value == '\t')
            value++;
        end = value;
        while (*end != '\0' && *end != ' ' && *end != '\t')
            end++;
        if ((size_t)(end - value) != name_len || memcmp(value, name, name_len) != 0) {
            line = next;
            continue;
        }

        /* the uid is the field after the name */
        value = end;
        while (*value == ' ' || *value == '\t')
            value++;
        while (*value >= '0' && *value <= '9') {
            uid = uid * 10 + (unsigned int)(*value - '0');
            value++;
            digits++;
        }
        if (digits == 0)
            return false;
        return uid >= 10000;
    }
    return false;
}

/*
 * Close one package: am force-stop.
 *
 * The child execs the command, so the SELinux domain changes with it: init
 * transitions into the shell domain for a shell_exec file
 * (system/sepolicy/private/init.te:24, domain_trans(init, shell_exec, shell)),
 * which is the domain am expects.
 */
static int close_package(const char *name)
{
    pid_t pid = fork();
    if (pid < 0)
        return -1;
    if (pid == 0) {
        char *const argv[] = { (char *)"am", (char *)"force-stop", (char *)name, NULL };
        execv(AOPC_AM_PATH, argv);
        _exit(127);
    }
    int status = 0;
    if (waitpid(pid, &status, 0) < 0)
        return -1;
    if (!WIFEXITED(status) || WEXITSTATUS(status) != 0)
        return -1;
    return 0;
}

/*
 * Erase one package's data: pm clear.
 *
 * The app cannot do this for itself: CLEAR_APP_USER_DATA is signature|installer,
 * and the installer of an app that came from a store is the store, so a
 * platform-signed app does NOT hold it -- the permission is the installer's, and
 * only the installer's.  The daemon is root, and root may clear any package.
 *
 * The child execs the command, so the SELinux domain changes with it: init
 * transitions into the shell domain for a shell_exec file, which is the domain
 * pm expects.
 *
 * The erase takes as long as the data is big -- a game that downloaded twelve
 * gigabytes is erased in minutes -- so the caller is given a long deadline and
 * not the daemon's own two seconds.  THE DEADLINE IS THE CALLER'S: ten
 * minutes, the same as the Games Manager's own (ControlClient.kt,
 * CLEAR_TIMEOUT_MS).
 *
 * The wait is a POLL and not a plain waitpid: a pm that hangs would otherwise
 * hold this thread, and the connection with it, for ever.  When the deadline
 * passes the child is killed and the caller is told that the erase failed.
 */
#define kClearTimeoutSeconds 600

static int clear_package_data(const char *name)
{
    pid_t pid = fork();
    long deadline;

    if (pid < 0)
        return -1;
    if (pid == 0) {
        char *const argv[] = { (char *)"pm", (char *)"clear", (char *)name, NULL };
        execv(AOPC_PM_PATH, argv);
        _exit(127);
    }
    deadline = (long)time(NULL) + kClearTimeoutSeconds;
    for (;;) {
        int status = 0;
        pid_t done = waitpid(pid, &status, WNOHANG);

        if (done < 0) {
            if (errno == EINTR)
                continue;
            kill(pid, SIGKILL);
            return -1;
        }
        if (done == pid) {
            if (!WIFEXITED(status) || WEXITSTATUS(status) != 0)
                return -1;
            return 0;
        }
        if ((long)time(NULL) >= deadline) {
            LOGE("the erase of '%s' did not finish in %d seconds: it is killed\n",
                 name, kClearTimeoutSeconds);
            kill(pid, SIGKILL);
            while (waitpid(pid, NULL, 0) < 0 && errno == EINTR)
                ;
            return -1;
        }
        usleep(200000);
    }
}

/*
 * The erase, on a thread of its own.
 *
 * pm clear takes as long as the data is big -- minutes, for a game with twelve
 * gigabytes of downloads -- and the daemon answers one connection at a time.
 * An erase that ran in the accept loop would hold every other request behind
 * it: the page's own status check would time out, and the player would be
 * told the daemon is gone while it is busy erasing.  A request that times out
 * on the client's side is not lost either: it is still in the queue, and the
 * daemon serves it after the erase -- so the app would say "the write
 * failed" and the file would change a minute later.
 *
 * The thread owns the connection: it answers it and closes it.  It touches
 * nothing the accept loop touches -- the body buffer is the daemon's, and the
 * CLEAR verb has no body.
 */
struct clear_job {
    int fd;
    char name[256];
};

static void *clear_worker(void *arg)
{
    struct clear_job *job = (struct clear_job *)arg;

    if (clear_package_data(job->name) != 0) {
        LOGE("cannot clear the data of '%s'\n", job->name);
        reply_err(job->fd, "clear failed");
    } else {
        LOGI("cleared the data of %s\n", job->name);
        reply_ok(job->fd, NULL, 0);
    }
    close(job->fd);
    free(job);
    return NULL;
}

/*
 * Starts the erase on a thread of its own.
 *
 * @return true when the thread owns the connection now.
 */
static bool start_clear(int fd, const char *name)
{
    struct clear_job *job = (struct clear_job *)malloc(sizeof(*job));
    pthread_t thread;

    if (job == NULL) {
        return false;
    }
    job->fd = fd;
    snprintf(job->name, sizeof(job->name), "%s", name);
    if (pthread_create(&thread, NULL, clear_worker, job) != 0) {
        free(job);
        return false;
    }
    pthread_detach(thread);
    return true;
}

/*
 * IS THIS BODY A LIST THE FRAMEWORK CAN READ?
 *
 * The app list is one package name per line, and the comments and the empty
 * lines are not packages (the Games Manager writes a header line).  The rules
 * are the reader's own: the framework's reader cuts a list that does not fit
 * its buffer, and the publisher refuses a list with too many packages or with
 * a name the kernel's own rule would not fit -- and either of those stops the
 * WHOLE path policy from being published, with nothing said to the client
 * that wrote it.
 *
 * So the list is checked here, before the write, and a list that would be
 * refused later is refused now, with a reason.
 */
static bool app_list_allowed(const char *body, size_t len)
{
    char *text = malloc(len + 1);
    char *line;
    size_t count = 0;

    if (text == NULL)
        return false;
    memcpy(text, body, len);
    text[len] = '\0';

    line = text;
    while (line != NULL && *line != '\0') {
        char *next = strchr(line, '\n');
        char *item = line;
        size_t item_len;

        if (next != NULL)
            *next++ = '\0';
        while (*item == ' ' || *item == '\t')
            item++;
        item_len = strlen(item);
        while (item_len > 0 && (item[item_len - 1] == ' ' || item[item_len - 1] == '\t' ||
                                item[item_len - 1] == '\r'))
            item[--item_len] = '\0';
        if (item[0] != '\0' && item[0] != '#') {
            if (!package_name_allowed(item) || strlen(item) >= kPolicyMaxPkg) {
                free(text);
                return false;
            }
            if (count >= kPolicyMaxPackages) {
                free(text);
                return false;
            }
            count++;
        }
        line = next;
    }
    free(text);
    return true;
}

/*
 * Is this package in a list?
 *
 * The list is one package per line, so the test is per line and not a
 * substring test: a package name that is a prefix of another one must not
 * match.
 */
static bool list_has(const char *list, const char *name)
{
    size_t name_len = strlen(name);
    const char *line = list;
    while (line != NULL && *line != '\0') {
        const char *end = strchr(line, '\n');
        size_t len = (end != NULL) ? (size_t)(end - line) : strlen(line);
        if (len == name_len && memcmp(line, name, len) == 0)
            return true;
        line = (end != NULL) ? end + 1 : NULL;
    }
    return false;
}

/*
 * Close every package that ENTERED the list.
 *
 * A package that enters the list while it is running was running unarmed:
 * it was forked before the list named it, so its first property reads were
 * the port's own. It has to be closed, or the player keeps playing an
 * unarmed game and the measurement reads a false negative.
 */
static void close_newly_listed(const char *old_list, const char *new_list)
{
    const char *line = new_list;
    while (line != NULL && *line != '\0') {
        char buffer[256];
        const char *end = strchr(line, '\n');
        size_t len = (end != NULL) ? (size_t)(end - line) : strlen(line);
        if (len > 0 && len < sizeof(buffer)) {
            memcpy(buffer, line, len);
            buffer[len] = '\0';
            if (buffer[0] != '#' && package_name_allowed(buffer) &&
                !list_has(old_list, buffer)) {
                if (close_package(buffer) != 0) {
                    LOGE("cannot close the newly listed '%s'\n", buffer);
                } else {
                    LOGI("closed %s: it entered the list while it was running\n",
                         buffer);
                }
            }
        }
        line = (end != NULL) ? end + 1 : NULL;
    }
}

/*
 * One request: the verb, its argument and the body.
 *
 * "handed_over" says that the connection now belongs to a thread and must not
 * be closed here: the erase is the only verb that does that.
 */
static void serve(int fd, bool *handed_over)
{
    char header[kMaxLine];
    char *verb;
    char *arg;
    size_t body_len = 0;

    *handed_over = false;
    if (!read_line(fd, header, sizeof(header))) {
        reply_err(fd, "no request");
        return;
    }
    /*
     * The body is read before the verb is acted on, whatever the verb: a
     * client that sends a body the daemon never reads blocks on the write,
     * and the daemon waits for a reply that never comes.
     */
    if (!read_body(fd, gBody, sizeof(gBody), &body_len)) {
        reply_err(fd, "bad request");
        return;
    }
    verb = header;
    arg = strchr(header, ' ');
    if (arg != NULL) {
        *arg = '\0';
        arg++;
    }
    if (strcmp(verb, "PING") == 0) {
        reply_ok(fd, NULL, 0);
        return;
    }
    if (strcmp(verb, "READ") == 0) {
        size_t len = 0;
        if (arg == NULL || !path_allowed(arg)) {
            LOGE("refused a read of '%s': path not allowed\n", arg == NULL ? "" : arg);
            reply_err(fd, "path not allowed");
            return;
        }
        if (read_file(arg, gBody, sizeof(gBody), &len) != 0) {
            reply_err(fd, "read failed");
            return;
        }
        reply_ok(fd, gBody, len);
        return;
    }
    if (strcmp(verb, "LIST") == 0) {
        size_t len = 0;
        if (arg == NULL || !dir_allowed(arg)) {
            LOGE("refused a listing of '%s': path not allowed\n", arg == NULL ? "" : arg);
            reply_err(fd, "path not allowed");
            return;
        }
        if (list_conf_files(arg, gBody, sizeof(gBody), &len) != 0) {
            reply_err(fd, "read failed");
            return;
        }
        reply_ok(fd, gBody, len);
        return;
    }
    if (strcmp(verb, "WRITE") == 0) {
        char old_list[kAppListMax];
        char new_list[kAppListMax];
        size_t old_len = 0;
        bool is_app_list;

        if (arg == NULL || !path_allowed(arg) || write_refused(arg)) {
            LOGE("refused a write of '%s': path not allowed\n", arg == NULL ? "" : arg);
            reply_err(fd, "path not allowed");
            return;
        }
        /*
         * The app list is the one file whose write MEANS something: a package
         * that enters it while it is running was running unarmed -- it was
         * forked before the list named it, so its first property reads were
         * the port's own. The old list is read before the write, so the
         * packages that entered it can be closed afterwards.
         */
        is_app_list = same_file(arg, AOPC_IDENTITY_APPS);
        if (is_app_list && body_len >= sizeof(new_list)) {
            LOGE("refused an app list of %zu bytes\n", body_len);
            reply_err(fd, "app list too long");
            return;
        }
        /*
         * The list is checked before it is written.  A list the framework
         * cannot read -- a name that is not a package name, too many
         * packages, a name too long for the kernel's rule -- stops the whole
         * path policy from being published, and the daemon keeps the table it
         * had: the games that were covered stay covered, the game that was
         * just added is not, and the client was told "OK".  So the list is
         * refused here, with a reason.
         */
        if (is_app_list && !app_list_allowed(gBody, body_len)) {
            LOGE("refused an app list that is not a list of package names\n");
            reply_err(fd, "the app list is not a list of package names");
            return;
        }
        if (is_app_list) {
            if (read_file(arg, old_list, sizeof(old_list) - 1, &old_len) != 0)
                old_len = 0;
            old_list[old_len] = '\0';
        }
        if (write_file(arg, gBody, body_len) != 0) {
            LOGE("write %s failed: %s\n", arg, strerror(errno));
            reply_err(fd, "write failed");
            return;
        }
        if (is_app_list) {
            /*
             * The new list is the body the daemon just wrote, verbatim. It is
             * copied into a terminated buffer, because read_body() does not
             * terminate what it reads.
             */
            memcpy(new_list, gBody, body_len);
            new_list[body_len] = '\0';
            close_newly_listed(old_list, new_list);
            /*
             * The policy follows the list: the packages the identity is
             * given to are the packages the port's own marks are hidden
             * from.  A package that enters the list is covered at once,
             * with no reboot and nothing to arm by hand.
             */
            publish_path_policy();
        }
        /*
         * A file in the person's own directory is projected into the copy Mesa reads
         * straight away, so the change is in force at the next launch of the game and
         * not two seconds later.
         */
        if (path_in_root(arg, AOPC_USER_ROOT))
            project_dric();
        reply_ok(fd, NULL, 0);
        return;
    }
    /*
     * APPLY: the app hands over a table it wrote in its own directory, and the
     * daemon installs it.
     *
     * The table is validated, the IMAGE's hides are merged into it, and it is
     * installed 0600 and saved: the seed writes the image's table over the live
     * one at every boot, and the daemon puts the player's choice back.
     */
    if (strcmp(verb, "APPLY") == 0) {
        char why[192];
        char reply[80];
        size_t len = 0;
        size_t merged_len = 0;
        size_t cpuinfo_len = 0;
        bool have_cpuinfo = false;
        int n;

        if (arg == NULL || !app_path_allowed(arg)) {
            LOGE("refused an apply of '%s': not the app's own file\n",
                 arg == NULL ? "" : arg);
            reply_err(fd, "path not allowed");
            return;
        }
        /*
         * O_NOFOLLOW: the file has to be the app's own and not a link to
         * another one.  The buffer is the reader's own limit, and a table
         * that does not fit is refused whole rather than cut.
         */
        if (read_file(arg, gTable, sizeof(gTable) - 1, &len) != 0) {
            if (errno == EFBIG) {
                LOGE("refused an apply of '%s': the table is longer than the reader's %u bytes\n",
                     arg, (unsigned)kIdentityTableMax);
                reply_err(fd, "the table is too long");
            } else {
                LOGE("cannot read the applied table '%s': %s\n", arg, strerror(errno));
                reply_err(fd, "read failed");
            }
            return;
        }
        gTable[len] = '\0';
        if (!identity_table_valid(gTable, len, why, sizeof(why))) {
            LOGE("refused an apply of '%s': %s\n", arg, why);
            reply_err(fd, why);
            return;
        }
        /*
         * The guest's cpuinfo, when the profile carries one: the file beside
         * the table, with the .env replaced by .cpuinfo.txt.
         *
         * It is checked BEFORE the table is installed, because a table that
         * names another SoC with no cpuinfo to match it is the very gap the
         * profile exists to close: half an apply is that gap.
         */
        {
            const char *dot = strrchr(arg, '.');

            if (dot != NULL && strcmp(dot, ".env") == 0) {
                char side[PATH_MAX];
                size_t side_len = (size_t)(dot - arg);

                if (side_len + sizeof(".cpuinfo.txt") <= sizeof(side)) {
                    memcpy(side, arg, side_len);
                    memcpy(side + side_len, ".cpuinfo.txt", sizeof(".cpuinfo.txt"));
                    if (read_file(side, gCpuinfo, sizeof(gCpuinfo) - 1,
                                  &cpuinfo_len) == 0) {
                        gCpuinfo[cpuinfo_len] = '\0';
                        if (!cpuinfo_valid(gCpuinfo, cpuinfo_len, why, sizeof(why))) {
                            LOGE("refused an apply of '%s': %s\n", arg, why);
                            reply_err(fd, why);
                            return;
                        }
                        have_cpuinfo = true;
                    } else if (errno == ENOENT) {
                        /* No cpuinfo beside the table: the port's own stays. */
                    } else if (errno == EFBIG) {
                        LOGE("refused an apply of '%s': the cpuinfo is too long\n", arg);
                        reply_err(fd, "the cpuinfo is too long");
                        return;
                    } else {
                        LOGE("cannot read the guest's cpuinfo '%s': %s\n",
                             side, strerror(errno));
                        reply_err(fd, "the cpuinfo cannot be read");
                        return;
                    }
                }
            }
        }
        if (identity_merge(gMerged, sizeof(gMerged), &merged_len) != 0) {
            reply_err(fd, "merge failed");
            return;
        }
        if (identity_install(gMerged, merged_len) != 0) {
            LOGE("cannot install the applied table: %s\n", strerror(errno));
            reply_err(fd, "write failed");
            return;
        }
        /*
         * The cpuinfo, after the table: the guest's own file is bind-mounted
         * over the image's copy, and the seed does it again at every boot.
         */
        n = snprintf(reply, sizeof(reply), "applied\n");
        if (have_cpuinfo) {
            int installed = cpuinfo_install(gCpuinfo, cpuinfo_len);

            if (installed < 0)
                n += snprintf(reply + n, sizeof(reply) - n, "cpuinfo not installed\n");
            else if (installed == 0)
                n += snprintf(reply + n, sizeof(reply) - n, "cpuinfo installed\n");
            else
                n += snprintf(reply + n, sizeof(reply) - n, "cpuinfo copy only\n");
        } else {
            /*
             * No cpuinfo of its own: the port's own goes back, so the guest's
             * SoC is the port's own and not the last profile's.
             */
            int restored = cpuinfo_restore();

            if (restored == 0)
                n += snprintf(reply + n, sizeof(reply) - n, "cpuinfo restored\n");
            else
                n += snprintf(reply + n, sizeof(reply) - n, "cpuinfo not restored\n");
        }
        LOGI("applied the identity table from %s (%zu bytes)\n", arg, merged_len);
        reply_ok(fd, reply, (size_t)n);
        return;
    }
    /*
     * REVERT: the port's table, back.  The page always offers it, because a
     * player who has changed the device's identity must be able to put it back
     * without a PC and a cable.
     */
    if (strcmp(verb, "REVERT") == 0) {
        if (arg != NULL) {
            LOGE("refused a revert with '%s': it takes no argument\n", arg);
            reply_err(fd, "REVERT takes no argument");
            return;
        }
        if (identity_revert() != 0) {
            reply_err(fd, "revert failed");
            return;
        }
        LOGI("reverted the identity table\n");
        reply_ok(fd, "reverted\n", 9);
        return;
    }
    if (strcmp(verb, "CLOSE") == 0) {
        if (arg == NULL || !package_name_allowed(arg)) {
            LOGE("refused a close of '%s': not a package name\n", arg == NULL ? "" : arg);
            reply_err(fd, "not a package name");
            return;
        }
        if (!package_may_be_touched(arg)) {
            LOGE("refused a close of '%s': not an installed app\n", arg);
            reply_err(fd, "not an installed app");
            return;
        }
        if (close_package(arg) != 0) {
            LOGE("cannot close '%s'\n", arg);
            reply_err(fd, "close failed");
            return;
        }
        LOGI("closed %s\n", arg);
        reply_ok(fd, NULL, 0);
        return;
    }
    if (strcmp(verb, "CLEAR") == 0) {
        if (arg == NULL || !package_name_allowed(arg)) {
            LOGE("refused a clear of '%s': not a package name\n", arg == NULL ? "" : arg);
            reply_err(fd, "not a package name");
            return;
        }
        if (!package_may_be_touched(arg)) {
            LOGE("refused a clear of '%s': not an installed app\n", arg);
            reply_err(fd, "not an installed app");
            return;
        }
        /*
         * The erase goes to a thread of its own, and the thread owns the
         * connection: the daemon keeps answering everybody else while the
         * data goes, and the answer comes when the erase is done.
         */
        if (start_clear(fd, arg)) {
            *handed_over = true;
            return;
        }
        if (clear_package_data(arg) != 0) {
            LOGE("cannot clear the data of '%s'\n", arg);
            reply_err(fd, "clear failed");
            return;
        }
        LOGI("cleared the data of %s\n", arg);
        reply_ok(fd, NULL, 0);
        return;
    }
    LOGI("unknown verb '%s' (%zu byte body)\n", verb, body_len);
    reply_err(fd, "unknown verb");
}

/* SIGTERM: take the socket with it, so a restart can bind it again. */
static void on_term(int signum)
{
    (void)signum;
    /* unlink() is async-signal-safe, and _exit() runs no atexit handler. */
    unlink(kSocketPath);
    _exit(0);
}

int main(void)
{
    pthread_t watcher;
    int fd;

    /*
     * A client that closes the connection mid-reply must not kill the
     * daemon: the reply is best effort and the next connection is the one
     * that matters.
     */
    signal(SIGPIPE, SIG_IGN);
    signal(SIGTERM, on_term);
    signal(SIGINT, on_term);

    fd = make_socket();
    if (fd < 0) {
        return 1;
    }
    LOGI("listening on %s\n", kSocketPath);

    /*
     * The watcher. A failure here is not fatal: the app's own writes are projected
     * synchronously, so only a file edited with a text editor would be late.
     */
    if (pthread_create(&watcher, NULL, watch_dric, NULL) != 0) {
        LOGE("cannot start the drirc watcher: %s\n", strerror(errno));
    }

    /*
     * The path policy is published at the start-up too.  The table lives in
     * the kernel's memory, so it is empty after every boot, and the daemon
     * is what puts it there.
     */
    publish_policy_if_list_changed();

    /*
     * The player's choice, put back.
     *
     * The seed writes the image's table over the live one at every boot, and the
     * daemon starts after the seed (init.aopc.rc: start aopc-seed, then start
     * aopc-control), so this is where the choice comes back -- with no change to
     * the seed, which keeps the image's table as the default and the player's
     * choice as the override.
     */
    identity_reapply();

    for (;;) {
        int client = accept(fd, NULL, NULL);
        int uid;
        struct timeval tv;

        if (client < 0) {
            if (errno == EINTR || errno == ECONNABORTED) {
                continue;
            }
            LOGE("accept: %s\n", strerror(errno));
            break;
        }
        /*
         * A connection may not stay silent forever. Without this a caller that opens a
         * socket and never writes to it blocks the daemon in read_line, and every other
         * client's request waits behind it.
         */
        tv.tv_sec = kRequestTimeoutSeconds;
        tv.tv_usec = 0;
        setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
        /*
         * A refused connection is closed, not left open.  The socket is 0666, so
         * every app on the device can connect to it, and a refused connection
         * that kept its descriptor would leak one per attempt -- and enough of
         * them and the daemon cannot accept anybody at all.
         */
        uid = peer_uid(client);
        if (uid < 0) {
            LOGE("SO_PEERCRED: %s\n", strerror(errno));
            close(client);
        } else if (!uid_allowed(uid)) {
            LOGE("refused uid %d: not in %s\n", uid, kUidMapPath);
            close(client);
        } else {
            bool handed_over = false;
            serve(client, &handed_over);
            if (!handed_over) {
                close(client);
            }
        }
    }

    unlink(kSocketPath);
    return 1;
}
