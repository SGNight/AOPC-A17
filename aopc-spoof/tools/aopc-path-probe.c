/* aopc-path-probe -- does a path exist for a process armed as a package?
 *
 * The kernel's path policy (patches/linux/0010-..., and the patch that
 * widens it) arms a process by its command line: the name the zygote gave
 * the app.  A program started from a shell has a path in argv[0], so it is
 * armed by re-executing itself with the bare name -- the same thing
 * tools/eglprobe.c does for the drirc, and for the same reason.
 *
 *   aopc-path-probe com.rovio.baba /vendor/firmware/intel/   # armed
 *   aopc-path-probe --plain /vendor/firmware/intel/           # not armed
 *   aopc-path-probe --uid 10144 com.rovio.baba /vendor/firmware/intel/
 *                                                             # armed as a uid
 *
 * THE UID (2026-12-12)
 *
 * The port's arming names a process by its uid as well as by its name,
 * because a packer can rename itself: the Supercell packer rewrites
 * argv[0] to a system app's name 0.12 s into the process's life, and a
 * rule that matched the NAME only stopped matching at that moment.  The
 * uid cannot be renamed.
 *
 * So the probe can run WITH a uid, and present itself under a name that
 * no rule carries:
 *
 *   aopc-path-probe --uid 10144 com.android.nfc /sys/bus/virtio
 *
 * The answer is the same question the renamed game asks, asked from the
 * outside: the paths are hidden when the uid arms the process, and they
 * are there when it does not.  The probe prints the uid it runs with, so
 * the answer names itself.
 *
 * The two runs are the proof: the same paths, one process armed as the
 * package and one not.  The armed one must not see the paths the policy
 * hides, and the other one must still see them.
 *
 * THREE QUESTIONS PER PATH
 *
 * The policy hides a path in three places, so the probe asks three
 * questions and prints the three answers on one line:
 *
 *   stat     the path is resolved (the answer is ENOENT)
 *   open     the path is opened (the answer is ENOENT)
 *   listing  the entry is not in the listing of the path's parent
 *
 * A path that is hidden from a stat but still opens is a path the policy
 * does not reach: the open resolves its last component on a different road
 * than the stat does.  A path that is hidden from a stat and from an open
 * but still shows up in a listing is a path that is not hidden in the
 * listing either -- and a listing is a way of asking "is this here?".
 *
 * SPDX-License-Identifier: MIT
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* Re-execute this program with argv[0] set to the given name. */
static void
present_as(char **argv, const char *name)
{
   char self[PATH_MAX];
   ssize_t n;

   n = readlink("/proc/self/exe", self, sizeof(self) - 1);
   if (n <= 0) {
      fprintf(stderr, "probe: cannot read /proc/self/exe\n");
      return;
   }
   self[n] = '\0';

   argv[0] = (char *)name;
   execv(self, argv);
   /* execv only returns on failure; the original name still works, it
    * just is not armed. */
   fprintf(stderr, "probe: execv(%s) failed, staying %s\n", self, argv[0]);
}

/* What the kernel reads out of /proc/self/cmdline. */
static void
print_process_name(void)
{
   char buf[256] = {0};
   ssize_t n;
   int fd = open("/proc/self/cmdline", O_RDONLY);

   if (fd < 0) {
      printf("process name   (cannot read /proc/self/cmdline)\n");
      return;
   }
   n = read(fd, buf, sizeof(buf) - 1);
   close(fd);
   if (n <= 0) {
      printf("process name   (empty)\n");
      return;
   }
   buf[n] = '\0';
   printf("process name   %s\n", buf);
}

/* The uid this process runs with: the port's arming names a process by
 * its uid, so the answer has to say which uid it was asked with. */
static void
print_uid(void)
{
   printf("uid            %u\n", (unsigned)getuid());
}

/* The memory this process reads.
 *
 * The port's own body for a process it arms (the tablet's meminfo) and
 * the host's own for everybody else.  It is the same question the path
 * policy asks, asked of a different file: the answer is per process, and
 * the two runs -- armed and not armed -- are the proof.
 */
static void
print_meminfo(void)
{
   char buf[4096];
   char *line;
   char *end;
   ssize_t n;
   int fd;

   fd = open("/proc/meminfo", O_RDONLY);
   if (fd < 0) {
      printf("memory        (cannot read /proc/meminfo)\n");
      return;
   }
   n = read(fd, buf, sizeof(buf) - 1);
   close(fd);
   if (n <= 0) {
      printf("memory        (empty)\n");
      return;
   }
   buf[n] = '\0';
   line = strstr(buf, "MemTotal:");
   if (line == NULL) {
      printf("memory        (no MemTotal line)\n");
      return;
   }
   end = strchr(line, '\n');
   if (end != NULL)
      *end = '\0';
   printf("memory        %s\n", line);
}

/* The memory the C library answers, which is NOT the same question as the
 * file: sysconf() can be answered by the kernel's sysinfo() call, and that
 * one is the host's own and not the port's.
 */
static void
print_sysconf(void)
{
   long pages = sysconf(_SC_PHYS_PAGES);
   long page_size = sysconf(_SC_PAGESIZE);

   if (pages <= 0 || page_size <= 0) {
      printf("sysconf       (no answer)\n");
      return;
   }
   printf("sysconf       %ld pages of %ld bytes = %ld MB\n", pages, page_size,
          pages * page_size / 1024 / 1024);
}

/* The directory that holds the path, and the name of the path itself. */
static void
split_path(const char *path, char *parent, size_t parent_len, const char **name)
{
   const char *slash = strrchr(path, '/');

   if (!slash) {
      snprintf(parent, parent_len, ".");
      *name = path;
      return;
   }
   if (slash == path) {
      snprintf(parent, parent_len, "/");
      *name = slash + 1;
      return;
   }
   snprintf(parent, parent_len, "%.*s", (int)(slash - path), path);
   *name = slash + 1;
}

/* Does the listing of the parent carry the entry? */
static const char *
listing_sees(const char *parent, const char *name)
{
   DIR *dir;
   struct dirent *ent;
   const char *answer = "absent";

   dir = opendir(parent);
   if (!dir)
      return "noparent";
   while ((ent = readdir(dir)) != NULL) {
      if (!strcmp(ent->d_name, name)) {
         answer = "there";
         break;
      }
   }
   closedir(dir);
   return answer;
}

/* The three answers for one path. */
static void
check_path(const char *path)
{
   char parent[PATH_MAX];
   const char *name;
   const char *s, *o, *l;
   struct stat st;
   int fd;

   split_path(path, parent, sizeof(parent), &name);

   if (stat(path, &st) == 0)
      s = "there";
   else if (errno == ENOENT)
      s = "absent";
   else
      s = "error";

   fd = open(path, O_RDONLY);
   if (fd >= 0) {
      close(fd);
      o = "there";
   } else if (errno == ENOENT) {
      o = "absent";
   } else {
      o = "error";
   }

   l = listing_sees(parent, name);

   printf("%s stat=%s open=%s listing=%s\n", path, s, o, l);
}

static void
usage(const char *me)
{
   fprintf(stderr,
           "usage: %s [--uid N] [--plain] <package> <path>...\n"
           "       %s [--uid N] [--plain] <path>...\n",
           me, me);
}

int
main(int argc, char **argv)
{
   int plain = 0;
   long uid = -1;
   int argi = 1;
   int name_index = -1;
   int first;
   int i;

   /* The options are read from the front, and the layout that is left
    * over is the same in the re-executed process: only argv[0] changes
    * there. */
   while (argi < argc && strncmp(argv[argi], "--", 2) == 0) {
      if (strcmp(argv[argi], "--plain") == 0) {
         plain = 1;
         argi++;
      } else if (strcmp(argv[argi], "--uid") == 0 && argi + 1 < argc) {
         uid = strtol(argv[argi + 1], NULL, 10);
         argi += 2;
      } else {
         break;
      }
   }

   if (plain) {
      first = argi; /* the control: this process is not armed */
   } else {
      if (argi >= argc) {
         usage(argv[0]);
         return 2;
      }
      name_index = argi;
      first = argi + 1;
      /* The re-executed process has argv[0] == the package name, so it
       * does not re-execute itself again: without that test the probe
       * execs itself for ever. */
      if (strcmp(argv[0], argv[name_index]) != 0)
         present_as(argv, argv[name_index]);
   }

   /* The uid, when one was asked for: the process answers as the app
    * would, uid and all.  It has to happen after the re-execution, so
    * that the process that runs with the uid is the one that answers. */
   if (uid >= 0) {
      if (setuid((uid_t)uid) != 0) {
         fprintf(stderr, "probe: setuid(%ld) failed: %s\n", uid,
                 strerror(errno));
         return 1;
      }
   }

   print_process_name();
   print_uid();
   print_meminfo();
   print_sysconf();
   for (i = first; i < argc; i++)
      check_path(argv[i]);
   return 0;
}
