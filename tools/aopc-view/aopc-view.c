// SPDX-License-Identifier: GPL-2.0
/*
 * aopc_view -- the port's own per-app syscall view, in the kernel.
 *
 * WHY THIS FILE EXISTS
 *
 * The port's runtime spoof (tools/aopc-spoof) is a Zygisk module: a root
 * daemon injects it into the zygote, it hooks libc inside every app
 * process, and it patches the translator's syscall dispatcher in memory so
 * it can see the arm64 guest's syscalls.  It works, and it needs two
 * third-party pieces to work: KernelSU (the root stack) and ReZygisk (the
 * injector).
 *
 * This file is the same interception, done in the layer that cannot be
 * bypassed and does not need either of them.  The port BUILDS ITS OWN
 * KERNEL, so the syscall entry is ours to instrument:
 *
 *   * a kprobe on __x64_sys_openat / __x64_sys_openat2 sees every open in
 *     the system -- from libc, from the translator's own raw syscall
 *     instructions, and from the guest's translated code, which is exactly
 *     the read that no userspace hook can reach (docs/games-debugging/14);
 *
 *   * the CALL SITE on the user stack tells the guest's open apart from the
 *     translator's own.  Both arrive through the same dispatcher body with
 *     the same rewritten path (/proc/self -> /proc/<pid>), and answering the
 *     wrong one hangs the translator in its own maps parser
 *     (docs/games-debugging/15).  The module needs that call site
 *     CONFIGURED, because in userspace it cannot resolve an address to a
 *     mapping.  The kernel can: find_vma() answers which mapping holds the
 *     call site, and the guest's call sites live in the translator's JIT
 *     mappings while the translator's own live in libhoudini.so.
 *
 * So the rule here is the automatic one:
 *
 *     the call site is NOT inside libhoudini.so  ->  the guest's syscall
 *
 * and nothing has to be configured per game.
 *
 * WHAT IT SERVES
 *
 * /proc/aopc_view/view is what the intercepted open resolves to.  For a
 * maps open it serves the maps with the x86 modules dropped -- the same
 * test the anti-cheat makes (read the file's ELF header, take e_machine at
 * offset 18), the same test the port's in-tree patch 0008 makes.  It is
 * served through seq_file, so every read ends on a line boundary, exactly
 * like the kernel's own proc file: the translator's parser depends on that
 * (a plain file of our own cut a line in the middle and hung it).
 *
 * WHAT IT DOES NOT DO
 *
 * It does not touch the properties, the GL strings or the uname: those are
 * userspace answers and the port's own image owns them.  This file is the
 * syscall layer only -- the one that cannot be bypassed.
 *
 * HOW IT IS LOADED
 *
 *   insmod aopc-view.ko uid_filter=10124 intercept=1
 *
 * No root stack is involved: the port is a userdebug build, so adb is
 * already root, and the final form of this is an init service in the
 * image that loads the module at boot.
 */

#include <linux/module.h>
#include <linux/kernel.h>
#include <linux/init.h>
#include <linux/slab.h>
#include <linux/vmalloc.h>
#include <linux/string.h>
#include <linux/kprobes.h>
#include <linux/ptrace.h>
#include <linux/sched.h>
#include <linux/spinlock.h>
#include <linux/uaccess.h>
#include <linux/mm.h>
#include <linux/mmap_lock.h>
#include <linux/fs.h>
#include <linux/file.h>
#include <linux/namei.h>
#include <linux/proc_fs.h>
#include <linux/seq_file.h>
#include <linux/dcache.h>
#include <linux/path.h>
#include <linux/elf.h>
#include <linux/fcntl.h>
#include <linux/uio.h>
#include <asm/unistd.h>

#define AV_PATH_MAX	256
#define AV_FILE_MAX	128
#define AV_TASK_SLOTS	64
#define AV_LOG_SLOTS	64
#define AV_ELF_SLOTS	512
#define AV_UID_MIN	10000
#define AV_UID_MAX	20000
#define AV_FD_MAX	1024
/* The biggest read the rewrite will touch. */
#define AV_REWRITE_MAX	(16 * 1024)

/* Where an intercepted open resolves to. */
#define AV_VIEW_PATH	"/proc/aopc_view/view"

/* The translator's own image: a call site inside it is not the guest's. */
#define AV_TRANSLATOR	"libhoudini"

static int uid_filter = -1;
module_param(uid_filter, int, 0644);
MODULE_PARM_DESC(uid_filter, "the uid to watch; -1 means every app (uid >= 10000)");

static int intercept;
module_param(intercept, int, 0644);
MODULE_PARM_DESC(intercept, "1 answers the intercepted opens; 0 only observes them");

/*
 * What the module does with an intercepted call.
 *
 *   0  observe only
 *   1  answer the open with the module's own filtered copy
 *   2  leave the open alone and rewrite the CONTENT of the read, in place
 *
 * Mode 2 is the port's own semantics: the kernel's own proc file is
 * served (the translator's parser depends on its chunking) and the paths
 * in it are rewritten where the reader can see them.  The rewrite never
 * changes the LENGTH of anything -- see av_rewrite_path().
 */
static int mode;
module_param(mode, int, 0644);
MODULE_PARM_DESC(mode, "0 observe, 1 answer the open, 2 rewrite the content of the read");

static int guest_only = 1;
module_param(guest_only, int, 0644);
MODULE_PARM_DESC(guest_only, "1 answers only the calls whose call site is not the translator's own");

static char *match = "/maps";
module_param(match, charp, 0444);
MODULE_PARM_DESC(match, "comma separated substrings; an open whose path holds one of them is watched");

static int proc_only = 1;
module_param(proc_only, int, 0644);
MODULE_PARM_DESC(proc_only, "1 watches only the paths under /proc/");

/*
 * The verbose per read log: it resolves the call site of every read of a
 * maps descriptor to its mapping, which costs a lock and a walk of the
 * mapping list.  The rewrite itself does not need it.
 */
static int read_log;
module_param(read_log, int, 0644);
MODULE_PARM_DESC(read_log, "1 logs every read of a maps descriptor with its call site");

/* ------------------------------------------------------------------ */
/* the per-task state                                                  */
/* ------------------------------------------------------------------ */

/*
 * One slot per thread.  The syscall entry and the open that follows it
 * happen in the same thread, in that order, with nothing in between that
 * could take the lock for long -- but a hash on the task pointer is used
 * anyway, because two threads of the same app are two different callers.
 */
/*
 * One descriptor that is a maps file, and whose open it was.
 */
struct av_fd {
	int fd;
	u32 uid;
	bool used;
	bool guest;	/* the open came from the guest's own code */
};

struct av_task {
	struct task_struct *task;
	bool used;
	bool pending;		/* a watched path was seen at the syscall entry */
	bool guest;		/* the call site is not the translator's own */
	bool in_view;		/* we are inside our own view handler */
	u32 pid, tgid, uid;
	unsigned long site, ip;
	char path[AV_PATH_MAX];
	char site_file[AV_FILE_MAX];
	char ip_file[AV_FILE_MAX];
	int serve;		/* what the view has to serve: 0 maps, 1 file */
	char serve_path[AV_PATH_MAX];
	/* The maps descriptors are global: see av_fds. */
	/* The read in flight. */
	bool in_read;
	bool read_guest;
	long read_fd;
	unsigned long read_buf;
};

static struct av_task av_tasks[AV_TASK_SLOTS];

/* The paths that were rewritten, so the log can show them. */
#define AV_REWRITE_LOG_SLOTS	16
static char av_rewrite_log[AV_REWRITE_LOG_SLOTS][AV_PATH_MAX];
static u32 av_rewrite_log_head;

/* The maps descriptors, mapped directly on their number. */
static struct av_fd av_fds[AV_FD_MAX];

static DEFINE_SPINLOCK(av_lock);

/* Counters. */
static u64 av_n_opens;		/* watched opens seen at the syscall entry */
static u64 av_n_reads;		/* reads of a maps descriptor */
static u64 av_n_reads_guest;	/* of those, the guest's */
static u64 av_n_rewrites;	/* reads that were rewritten */
static u64 av_n_rewritten;	/* paths that were rewritten */
static u64 av_n_guest;		/* of those, the guest's */
static u64 av_n_intercepted;	/* of those, answered with our own file */
static u64 av_n_lines;		/* maps lines dropped */
static u64 av_n_served;		/* bytes served */

/* The last events, for the log. */
struct av_event {
	u64 seq;
	u32 pid, uid;
	unsigned long ip, site;
	long delta;
	char site_file[AV_FILE_MAX];
	char ip_file[AV_FILE_MAX];
	char path[AV_PATH_MAX];
	bool guest;
	bool intercepted;
};

static struct av_event av_log[AV_LOG_SLOTS];
static u32 av_log_head;
static u64 av_log_seq;

/* The ELF verdict per path: the maps of an app hold ~1300 of them. */
struct av_elf {
	u32 hash;
	bool used;
	bool x86;
	char path[160];
};

static struct av_elf av_elfs[AV_ELF_SLOTS];

static struct proc_dir_entry *av_dir;

static inline u32 av_hash(const char *s)
{
	u32 h = 2166136261u;

	while (*s) {
		h = (h ^ (u8)*s++) * 16777619u;
	}
	return h;
}

/* ------------------------------------------------------------------ */
/* the task table                                                      */
/* ------------------------------------------------------------------ */

static struct av_task *av_task_slot(struct task_struct *t, bool create)
{
	u32 start = av_hash((const char *)&t) % AV_TASK_SLOTS;
	unsigned long flags;
	u32 i;
	struct av_task *slot = NULL;

	spin_lock_irqsave(&av_lock, flags);
	for (i = 0; i < AV_TASK_SLOTS; i++) {
		struct av_task *s = &av_tasks[(start + i) % AV_TASK_SLOTS];

		if (s->used && s->task == t) {
			spin_unlock_irqrestore(&av_lock, flags);
			return s;
		}
		if (!s->used && !slot)
			slot = s;
	}
	if (!create || !slot) {
		spin_unlock_irqrestore(&av_lock, flags);
		return NULL;
	}
	memset(slot, 0, sizeof(*slot));
	slot->used = true;
	slot->task = t;
	slot->serve = -1;
	spin_unlock_irqrestore(&av_lock, flags);
	return slot;
}

/* ------------------------------------------------------------------ */
/* helpers                                                             */
/* ------------------------------------------------------------------ */

/*
 * Read one word out of the user address space.  copy_from_user_nofault()
 * cannot sleep and cannot fault, which is what a kprobe handler needs.
 */
static unsigned long av_user_word(unsigned long addr)
{
	unsigned long val = 0;

	if (copy_from_user_nofault(&val, (void __user *)addr, sizeof(val)))
		return 0;
	return val;
}

/*
 * Copy the path out of the user address space.  The return value is the
 * number of bytes NOT copied, so the buffer holds what could be copied.
 */
static void av_copy_path(char *buf, size_t len, const char __user *filename)
{
	size_t n;

	memset(buf, 0, len);
	if (!filename)
		return;

	n = copy_from_user_nofault(buf, filename, len - 1);
	if (n >= len - 1)
		buf[len - 1] = '\0';
}

/* Does the path hold one of the watched substrings? */
static bool av_match_path(const char *path)
{
	const char *p = match;
	size_t plen;

	if (!p || !*p)
		return false;

	plen = strlen(path);
	while (*p) {
		const char *comma = strchr(p, ',');
		size_t n = comma ? (size_t)(comma - p) : strlen(p);

		if (n && n <= plen) {
			size_t i;

			for (i = 0; i + n <= plen; i++) {
				if (!memcmp(path + i, p, n))
					return true;
			}
		}
		if (!comma)
			break;
		p = comma + 1;
	}
	return false;
}

/*
 * Is the call site the guest's?
 *
 * The call site is the return address the translator's thunk was called
 * with.  The guest's translated code lives in JIT (anonymous) mappings and
 * the translator's own code lives in libhoudini.so, so the mapping that
 * holds the address is what tells them apart -- and the kernel can answer
 * that question, which is exactly what the userspace module could not do.
 *
 * find_vma() needs the mmap lock, and a kprobe handler cannot sleep, so
 * the trylock is used: if the lock is busy the answer is "not now", and the
 * open is left alone rather than answered wrongly.
 */
/*
 * Which mapping holds an address?  "[anon]" for a mapping with no file,
 * "[none]" when the address is not mapped at all.
 */
static bool av_map_file(unsigned long addr, char *file, size_t filelen)
{
	struct mm_struct *mm = current->mm;
	struct vm_area_struct *vma;
	bool anon = false;

	if (filelen)
		file[0] = '\0';

	if (!mm)
		return false;
	if (!mmap_read_trylock(mm))
		return false;

	vma = find_vma(mm, addr);
	if (vma) {
		if (vma->vm_file) {
			/*
			 * The NAME, not the whole path: d_path() fails for a
			 * file whose path cannot be built (a deleted memfd, a
			 * dentry that is not connected), and it says nothing
			 * here that the name does not.
			 */
			const char *name = vma->vm_file->f_path.dentry->d_name.name;

			if (name)
				strscpy(file, name, filelen);
			else
				strscpy(file, "[file]", filelen);
		} else {
			strscpy(file, "[anon]", filelen);
			anon = true;
		}
	} else {
		strscpy(file, "[none]", filelen);
	}

	mmap_read_unlock(mm);
	return anon;
}

/*
 * Who made this syscall?
 *
 * The syscall's own IP is the caller's code address, and it says which
 * world the call came from:
 *
 *   * inside libhoudini.so -- the call went through the translator's
 *     dispatcher, which is how the GUEST's syscalls are issued.  Then the
 *     CALL SITE on the stack is what tells the guest's open from the
 *     translator's own: the guest's call sites are in the translated code
 *     (the JIT mappings) and the translator's are in libhoudini.so.
 *
 *   * in an anonymous mapping -- the guest's own translated code issued a
 *     syscall directly.
 *
 *   * anywhere else -- the host side of the process (libc, the app's own
 *     x86 code), which is not the guest.
 *
 * The distinction matters because answering the translator's own maps open
 * hangs the translator in its own parser: the two opens arrive with the
 * same path, and only the caller tells them apart
 * (docs/codm/README.md).
 */
static bool av_call_is_guest(unsigned long ip, unsigned long sp,
			     unsigned long *site_out, char *ip_file,
			     char *site_file)
{
	char ifile[AV_FILE_MAX];
	unsigned long site;
	bool anon;

	*site_out = 0;
	anon = av_map_file(ip, ifile, sizeof(ifile));
	strscpy(ip_file, ifile, AV_FILE_MAX);

	if (strstr(ifile, AV_TRANSLATOR)) {
		/* Through the dispatcher: the call site is on the stack. */
		site = av_user_word(sp + 16);
		*site_out = site;
		av_map_file(site, site_file, AV_FILE_MAX);
		return !strstr(site_file, AV_TRANSLATOR);
	}

	site_file[0] = '\0';
	if (anon)
		return true;
	return false;
}

/* ------------------------------------------------------------------ */
/* the log                                                             */
/* ------------------------------------------------------------------ */

/* The reads are logged apart from the opens: they have no path, so they
 * get their own ring. */
struct av_read_event {
	u64 seq;
	u32 pid, uid;
	unsigned long ip, site;
	long fd;
	char ip_file[AV_FILE_MAX];
	char site_file[AV_FILE_MAX];
	bool guest;
};

static struct av_read_event av_read_log[AV_LOG_SLOTS];
static u32 av_read_log_head;

static void av_log_read(u32 pid, u32 uid, unsigned long ip, unsigned long site,
			const char *ip_file, const char *site_file, long fd,
			bool guest)
{
	unsigned long flags;
	struct av_read_event *e;

	spin_lock_irqsave(&av_lock, flags);
	e = &av_read_log[av_read_log_head % AV_LOG_SLOTS];
	memset(e, 0, sizeof(*e));
	e->seq = ++av_log_seq;
	e->pid = pid;
	e->uid = uid;
	e->ip = ip;
	e->site = site;
	e->fd = fd;
	strscpy(e->ip_file, ip_file, sizeof(e->ip_file));
	strscpy(e->site_file, site_file, sizeof(e->site_file));
	e->guest = guest;
	av_read_log_head++;
	spin_unlock_irqrestore(&av_lock, flags);
}

static void av_log_event(u32 pid, u32 uid, unsigned long ip, unsigned long site,
			 const char *site_file, const char *ip_file,
			 const char *path, bool guest, bool intercepted)
{
	unsigned long flags;
	struct av_event *e;

	spin_lock_irqsave(&av_lock, flags);
	e = &av_log[av_log_head % AV_LOG_SLOTS];
	memset(e, 0, sizeof(*e));
	e->seq = ++av_log_seq;
	e->pid = pid;
	e->uid = uid;
	e->ip = ip;
	e->site = site;
	e->delta = (long)(site - ip);
	strscpy(e->site_file, site_file, sizeof(e->site_file));
	strscpy(e->ip_file, ip_file, sizeof(e->ip_file));
	strscpy(e->path, path, sizeof(e->path));
	e->guest = guest;
	e->intercepted = intercepted;
	av_log_head++;
	spin_unlock_irqrestore(&av_lock, flags);
}

/* ------------------------------------------------------------------ */
/* reading a file, and the ELF verdict                                 */
/* ------------------------------------------------------------------ */

static char *av_read_file(const char *path, size_t *out_len)
{
	struct file *f;
	char *buf;
	size_t cap = 1 << 20, len = 0;
	loff_t pos = 0;
	ssize_t n;

	f = filp_open(path, O_RDONLY | O_CLOEXEC, 0);
	if (IS_ERR(f))
		return ERR_CAST(f);

	buf = kvmalloc(cap, GFP_KERNEL);
	if (!buf) {
		filp_close(f, NULL);
		return ERR_PTR(-ENOMEM);
	}

	for (;;) {
		if (len + PAGE_SIZE >= cap) {
			char *nb;
			size_t ncap = cap * 2;

			if (ncap > (32u << 20))
				break;
			nb = kvrealloc(buf, ncap, GFP_KERNEL);
			if (!nb)
				break;
			buf = nb;
			cap = ncap;
		}
		n = kernel_read(f, buf + len, cap - len - 1, &pos);
		if (n < 0) {
			kvfree(buf);
			filp_close(f, NULL);
			return ERR_PTR((int)n);
		}
		if (n == 0)
			break;
		len += n;
	}

	filp_close(f, NULL);
	buf[len] = '\0';
	*out_len = len;
	return buf;
}

/*
 * Is this file an x86 ELF?
 *
 * The anti-cheat's own test: open every mapped file and take e_machine at
 * offset 18.  EM_X86_64 (62) and EM_386 (3) are the x86 ones.  The verdict
 * is cached per path, because one app holds about 1300 mappings and the
 * same library is mapped in several segments.
 */
static bool av_path_is_x86(const char *path)
{
	unsigned long flags;
	u32 hash = av_hash(path);
	u32 start = hash % AV_ELF_SLOTS;
	struct file *f;
	unsigned char hdr[2];
	loff_t pos = 18;
	ssize_t n;
	bool x86 = false;
	u32 i;

	spin_lock_irqsave(&av_lock, flags);
	for (i = 0; i < AV_ELF_SLOTS; i++) {
		struct av_elf *e = &av_elfs[(start + i) % AV_ELF_SLOTS];

		if (e->used && e->hash == hash && !strcmp(e->path, path)) {
			bool cached = e->x86;

			spin_unlock_irqrestore(&av_lock, flags);
			return cached;
		}
	}
	spin_unlock_irqrestore(&av_lock, flags);

	f = filp_open(path, O_RDONLY | O_CLOEXEC, 0);
	if (!IS_ERR(f)) {
		n = kernel_read(f, hdr, sizeof(hdr), &pos);
		filp_close(f, NULL);
		if (n == (ssize_t)sizeof(hdr)) {
			unsigned int em = hdr[0] | (hdr[1] << 8);

			x86 = (em == EM_X86_64 || em == EM_386);
		}
	}

	spin_lock_irqsave(&av_lock, flags);
	for (i = 0; i < AV_ELF_SLOTS; i++) {
		struct av_elf *e = &av_elfs[(start + i) % AV_ELF_SLOTS];

		if (!e->used) {
			e->used = true;
			e->hash = hash;
			e->x86 = x86;
			strscpy(e->path, path, sizeof(e->path));
			break;
		}
		if (e->hash == hash && !strcmp(e->path, path)) {
			e->x86 = x86;
			break;
		}
	}
	spin_unlock_irqrestore(&av_lock, flags);
	return x86;
}

/* ------------------------------------------------------------------ */
/* the rewrite                                                         */
/* ------------------------------------------------------------------ */

/*
 * The path field of a maps line, and its length.  NULL when the line has
 * no path: an anonymous mapping has five fields, a file-backed one six.
 *
 * The path may hold spaces of its own -- "/memfd:jit-cache (deleted)" is
 * ONE path -- so it runs to the end of the line and not to the next
 * space.  The search is bounded by the length of the field: a match that
 * belongs to the NEXT line is not a match here.
 */
static char *av_path_field(char *line, long len, long *plen)
{
	long field = 0;
	long i = 0;

	while (i < len) {
		long start;

		while (i < len && line[i] == ' ')
			i++;
		start = i;
		while (i < len && line[i] != ' ')
			i++;
		if (i == start)
			break;
		field++;
		if (field == 6) {
			long end = len;

			while (end > start &&
			       (line[end - 1] == ' ' || line[end - 1] == '\t'))
				end--;
			*plen = end - start;
			return line + start;
		}
	}
	return NULL;
}

static long av_find(const char *s, long len, const char *needle)
{
	long n = (long)strlen(needle);
	long i;

	if (n <= 0 || len < n)
		return -1;
	for (i = 0; i + n <= len; i++)
		if (!memcmp(s + i, needle, (size_t)n))
			return i;
	return -1;
}

/*
 * Is this buffer a piece of a maps listing?
 *
 * The descriptor table says which reads are INTERESTING, but a table
 * entry can be stale: the number can be given to another file once the
 * maps is closed, and a child process has the same numbers for
 * something else entirely.  So the CONTENT has the last word: a maps
 * listing starts with an address range and a permission word, and
 * nothing else does.
 *
 * A buffer that is not a maps listing is left completely alone -- that
 * is what makes a stale entry harmless instead of a corrupt file.
 */
static bool av_is_maps_buffer(const char *buf, long len)
{
	long i = 0, f, j, dash;
	int k;

	/* the first field: the address range, hex-hex */
	while (i < len && buf[i] == ' ')
		i++;
	f = i;
	while (i < len && buf[i] != ' ')
		i++;
	if (i - f < 8)
		return false;
	dash = -1;
	for (j = f; j < i; j++) {
		if (buf[j] == '-') {
			if (dash >= 0)
				return false;
			dash = j;
		} else if (!isxdigit((unsigned char)buf[j])) {
			return false;
		}
	}
	if (dash < 0)
		return false;

	/* the second field: the permissions, four characters */
	while (i < len && buf[i] == ' ')
		i++;
	f = i;
	while (i < len && buf[i] != ' ')
		i++;
	if (i - f != 4)
		return false;
	if (buf[f + 3] != 'p' && buf[f + 3] != 's')
		return false;
	for (k = 0; k < 3; k++)
		if (!strchr("rwx-", buf[f + k]))
			return false;

	return true;
}

/*
 * Rewrite ONE path in place, keeping its length.
 *
 * This is the port's own rule (tools/aopc-spoof/src/maps-rewrite.c), and
 * the reason it exists is the translator's parser: the maps are read in
 * 4096-byte chunks into a buffer of the translator's own and walked field
 * by field, and the kernel's seq_file is what makes the chunk boundaries
 * land on line boundaries.  A buffer whose lines are cut in the middle is
 * a buffer the parser never comes back from (measured on the port,
 * 2026-11-14: 100 % CPU inside libhoudini at +0x2a62ba).
 *
 * So the rewrite may change the BYTES of a path but never the NUMBER of
 * them: "x86_64" becomes "arm64" and the character it gives up comes back
 * in front of the extension.
 *
 * Why rewriting the path is enough: the anti-cheat counts an x86 module
 * by OPENING the file the maps name and reading its ELF e_machine at
 * offset 18.  A rewritten path names a file that is not there, so the
 * open fails and the mapping is not counted -- and the mapping itself
 * stays in the maps, so the translator still finds its own image.
 */
static int av_rewrite_path(char *path, long plen)
{
	long k;

	if (plen >= 10 && !memcmp(path, "/data/adb/", 10)) {
		/* A file of the port's own, named like a system library. */
		static const char fake[] = "/system/lib64/";
		long flen = (long)sizeof(fake) - 1;
		long i;

		if (plen < flen)
			return 0;
		memcpy(path, fake, (size_t)flen);
		for (i = flen; i < plen; i++)
			path[i] = 'x';
		return 1;
	}

	k = av_find(path, plen, "x86_64");
	if (k >= 0) {
		char *hit = path + k;
		long dot = -1;
		long j;

		memmove(hit + 5, hit + 6, (size_t)(plen - (k + 6)));
		memcpy(hit, "arm64", 5);
		for (j = 0; j < plen - 1; j++)
			if (path[j] == '.')
				dot = j;
		if (dot > 0) {
			memmove(path + dot + 1, path + dot, (size_t)(plen - 1 - dot));
			path[dot] = 'x';
		} else if (plen >= 2) {
			memmove(path + plen - 1, path + plen - 2, 1);
			path[plen - 2] = 'x';
		}
		return 1;
	}

	k = av_find(path, plen, "x86");
	if (k >= 0) {
		/* "arm" is the same length: nothing has to move. */
		memcpy(path + k, "arm", 3);
		return 1;
	}

	return 0;
}

/*
 * Rewrite the paths of a buffer the user just read.
 *
 * The buffer is in the user's address space and is walked a line at a
 * time: only the path field of a line that changed is copied back, so
 * nothing but those bytes moves and the offsets of everything else stay
 * exactly where they were.
 */
static int av_rewrite_user_buffer(unsigned long ubuf, long len)
{
	char *kbuf;
	long i = 0;
	int rewritten = 0;

	if (len <= 0)
		return 0;

	/*
	 * The buffer is the USER's: it is copied in, rewritten here, and
	 * only the path fields that changed are copied back -- so nothing
	 * else in the buffer moves, and the offsets of everything else stay
	 * exactly where they were.
	 */
	/*
	 * The buffer is allocated in ATOMIC context: this runs in a
	 * kretprobe handler, where a sleeping allocator is a bug (and the
	 * kernel says so).  A maps read is a page, so an atomic kmalloc is
	 * always able to serve it; a read bigger than the cap is left
	 * alone rather than half rewritten.
	 */
	if (len > AV_REWRITE_MAX)
		return 0;
	kbuf = kmalloc((size_t)len, GFP_ATOMIC);
	if (!kbuf)
		return 0;
	if (copy_from_user_nofault(kbuf, (void __user *)ubuf, (size_t)len)) {
		kfree(kbuf);
		return 0;
	}

	/*
	 * Only a maps listing is rewritten.  The descriptor table is a
	 * filter, not the proof: the number can be given to another file
	 * once the maps is closed, and then this would rewrite somebody
	 * else's file.  The CONTENT decides.
	 */
	if (!av_is_maps_buffer(kbuf, len)) {
		kfree(kbuf);
		return 0;
	}

	while (i < len) {
		long eol = i;
		long llen;
		long plen = 0;
		char *path;

		while (eol < len && kbuf[eol] != '\n')
			eol++;
		llen = eol - i;

		/*
		 * A line that does not end in the buffer is a line the read cut
		 * in the middle: its path field is a part of a path, and a part
		 * of a path is not rewritten.  (The kernel's seq_file serves the
		 * maps line by line, so this does not happen in practice.)
		 */
		if (eol >= len)
			break;

		if (llen > 0) {
			path = av_path_field(kbuf + i, llen, &plen);
			if (path && plen > 0 && av_rewrite_path(path, plen)) {
				copy_to_user_nofault((void __user *)
						     (ubuf + (path - kbuf)),
						     path, (size_t)plen);
				rewritten++;

				/* keep the path, so the log can show it */
				{
					unsigned long flags;
					char *slot;

					spin_lock_irqsave(&av_lock, flags);
					slot = av_rewrite_log[av_rewrite_log_head %
						       AV_REWRITE_LOG_SLOTS];
					av_rewrite_log_head++;
					spin_unlock_irqrestore(&av_lock, flags);

					memset(slot, 0, AV_PATH_MAX);
					memcpy(slot, path,
					       (size_t)(plen < AV_PATH_MAX - 1 ?
							plen : AV_PATH_MAX - 1));
				}
			}
		}
		i = eol + 1;
	}

	kfree(kbuf);
	return rewritten;
}

/* ------------------------------------------------------------------ */
/* the descriptors of a task                                            */
/* ------------------------------------------------------------------ */

/*
 * The descriptors that are maps files.
 *
 * The table is global and not per thread: the guest may open the maps on
 * one thread and read them on another, and the DESCRIPTOR is what says
 * which file a read is about.  It is mapped directly on the number, so a
 * read costs one lookup and not a scan.
 */
/*
 * Remember a descriptor.  It takes av_lock itself, so it must never
 * be called with that lock already held.
 */
static void av_note_fd(int fd, u32 uid, bool guest)
{
	unsigned long flags;
	struct av_fd *e = &av_fds[fd & (AV_FD_MAX - 1)];

	spin_lock_irqsave(&av_lock, flags);
	e->fd = fd;
	e->uid = uid;
	e->used = true;
	e->guest = guest;
	spin_unlock_irqrestore(&av_lock, flags);
}

static bool av_fd_is_maps(int fd, u32 uid, bool *guest)
{
	unsigned long flags;
	struct av_fd *e = &av_fds[fd & (AV_FD_MAX - 1)];
	bool found;

	spin_lock_irqsave(&av_lock, flags);
	found = e->used && e->fd == fd && e->uid == uid && fd != 0;
	if (found && guest)
		*guest = e->guest;
	spin_unlock_irqrestore(&av_lock, flags);
	return found;
}

/* ------------------------------------------------------------------ */
/* the view file                                                       */
/* ------------------------------------------------------------------ */

/*
 * The content the view serves: the maps without the x86 modules.
 *
 * The lines are kept one by one, so the seq_file machinery hands them out
 * at line boundaries -- the same property the kernel's own proc file has,
 * and the one the translator's parser depends on.
 */
struct av_view {
	int mode;			/* 0 maps, 1 file */
	char path[AV_PATH_MAX];
	u32 uid;
	char *out;			/* the kept lines, NUL separated */
	size_t *off;			/* where each kept line starts */
	size_t nlines;
	size_t lcap;
};

static void av_view_free(struct av_view *v)
{
	if (!v)
		return;
	kvfree(v->out);
	kvfree(v->off);
	kfree(v);
}

/* The path of a maps line: everything after the fifth field. */
static const char *av_line_path(const char *line, size_t len)
{
	const char *p = line, *end = line + len;
	int fields = 0;

	while (p < end && fields < 5) {
		while (p < end && *p == ' ')
			p++;
		while (p < end && *p != ' ')
			p++;
		fields++;
	}
	while (p < end && *p == ' ')
		p++;
	if (p >= end)
		return NULL;
	return p;
}

static int av_view_build_maps(struct av_view *v)
{
	size_t raw_len = 0, i, out_len = 0;
	char *raw;
	char *out;
	size_t *off;
	size_t nlines = 0, lcap = 1024;

	raw = av_read_file("/proc/self/maps", &raw_len);
	if (IS_ERR(raw))
		return (int)PTR_ERR(raw);

	out = kvmalloc(raw_len + 1, GFP_KERNEL);
	off = kvmalloc(lcap * sizeof(*off), GFP_KERNEL);
	if (!out || !off) {
		kvfree(raw);
		kvfree(out);
		kvfree(off);
		return -ENOMEM;
	}

	i = 0;
	while (i < raw_len) {
		const char *line = raw + i;
		size_t llen = 0;
		const char *path;
		bool keep = true;

		while (i + llen < raw_len && raw[i + llen] != '\n')
			llen++;
		i += llen + 1;

		path = av_line_path(line, llen);
		if (path && *path == '/') {
			char pbuf[AV_PATH_MAX];
			size_t n = llen - (size_t)(path - line);

			if (n >= sizeof(pbuf))
				n = sizeof(pbuf) - 1;
			memcpy(pbuf, path, n);
			pbuf[n] = '\0';
			/* a path with " (deleted)" at the end is still that file */
			if (av_path_is_x86(pbuf)) {
				keep = false;
				av_n_lines++;
			}
		}

		if (!keep)
			continue;

		if (nlines == lcap) {
			size_t *nb;

			lcap *= 2;
			nb = kvrealloc(off, lcap * sizeof(*off), GFP_KERNEL);
			if (!nb)
				break;
			off = nb;
		}

		memcpy(out + out_len, line, llen);
		out_len += llen;
		out[out_len++] = '\0';
		off[nlines++] = out_len - llen - 1;
	}

	kvfree(raw);
	v->out = out;
	v->off = off;
	v->nlines = nlines;
	return 0;
}

static int av_view_build_file(struct av_view *v)
{
	char shadow[AV_PATH_MAX + 64];
	size_t len = 0, i;
	char *raw;
	size_t *off;
	size_t nlines = 0, lcap = 256;

	/* The shadow file: the uid's own copy of the path. */
	snprintf(shadow, sizeof(shadow), "/data/local/tmp/aopc-view/%u/%s",
		 v->uid, v->path);

	raw = av_read_file(shadow, &len);
	if (IS_ERR(raw))
		return (int)PTR_ERR(raw);

	off = kvmalloc(lcap * sizeof(*off), GFP_KERNEL);
	if (!off) {
		kvfree(raw);
		return -ENOMEM;
	}

	for (i = 0; i < len; ) {
		size_t llen = 0;

		while (i + llen < len && raw[i + llen] != '\n')
			llen++;
		i += llen + 1;

		if (nlines == lcap) {
			size_t *nb;

			lcap *= 2;
			nb = kvrealloc(off, lcap * sizeof(*off), GFP_KERNEL);
			if (!nb)
				break;
			off = nb;
		}
		off[nlines++] = i - llen - 1;
	}

	v->out = raw;
	v->off = off;
	v->nlines = nlines;
	return 0;
}

static void *av_view_start(struct seq_file *m, loff_t *pos)
{
	struct av_view *v = m->private;

	if (*pos == 0 && !v->out) {
		int err;

		if (v->mode == 0)
			err = av_view_build_maps(v);
		else
			err = av_view_build_file(v);
		if (err) {
			v->nlines = 0;
			return NULL;
		}
	}

	if (*pos >= v->nlines)
		return NULL;
	return (void *)(uintptr_t)(*pos + 1);
}

static void *av_view_next(struct seq_file *m, void *v, loff_t *pos)
{
	struct av_view *cv = m->private;

	(*pos)++;
	if (*pos >= cv->nlines)
		return NULL;
	return (void *)(uintptr_t)(*pos + 1);
}

static int av_view_show(struct seq_file *m, void *v)
{
	struct av_view *cv = m->private;
	loff_t i = (loff_t)(uintptr_t)v - 1;

	if (i < 0 || (size_t)i >= cv->nlines)
		return 0;
	seq_puts(m, cv->out + cv->off[i]);
	seq_putc(m, '\n');
	return 0;
}

static const struct seq_operations av_view_seq_ops = {
	.start	= av_view_start,
	.next	= av_view_next,
	.show	= av_view_show,
	.stop	= NULL,
};

static int av_view_open(struct inode *inode, struct file *file)
{
	struct av_view *v;
	struct av_task *t;
	unsigned long flags;
	int mode = 0;
	char path[AV_PATH_MAX];
	u32 uid;
	int err;

	path[0] = '\0';
	uid = from_kuid_munged(current_user_ns(), current_uid());

	/* What the intercepted open asked for. */
	t = av_task_slot(current, false);
	if (t) {
		spin_lock_irqsave(&av_lock, flags);
		mode = t->serve;
		strscpy(path, t->serve_path, sizeof(path));
		t->serve = -1;
		spin_unlock_irqrestore(&av_lock, flags);
	}
	if (mode < 0)
		mode = 0;

	v = kzalloc(sizeof(*v), GFP_KERNEL);
	if (!v)
		return -ENOMEM;
	v->mode = mode;
	v->uid = uid;
	strscpy(v->path, path, sizeof(v->path));

	err = seq_open(file, &av_view_seq_ops);
	if (err) {
		av_view_free(v);
		return err;
	}

	/* seq_open() gives the file its seq_file; the private data is ours. */
	((struct seq_file *)file->private_data)->private = v;
	return 0;
}

static int av_view_release(struct inode *inode, struct file *file)
{
	struct av_view *v = file->private_data;

	av_view_free(v);
	return seq_release(inode, file);
}

static const struct proc_ops av_view_ops = {
	.proc_open	= av_view_open,
	.proc_read	= seq_read,
	.proc_lseek	= seq_lseek,
	.proc_release	= av_view_release,
};

/* ------------------------------------------------------------------ */
/* the stats and the log                                               */
/* ------------------------------------------------------------------ */

static int av_stats_show(struct seq_file *m, void *v)
{
	unsigned long flags;

	spin_lock_irqsave(&av_lock, flags);
	seq_printf(m, "watched opens      %llu\n", av_n_opens);
	seq_printf(m, "the guest's        %llu\n", av_n_guest);
	seq_printf(m, "intercepted        %llu\n", av_n_intercepted);
	seq_printf(m, "maps lines dropped %llu\n", av_n_lines);
	seq_printf(m, "bytes served       %llu\n", av_n_served);
	seq_printf(m, "reads of maps     %llu\n", av_n_reads);
	seq_printf(m, "of those, guest's  %llu\n", av_n_reads_guest);
	seq_printf(m, "reads rewritten    %llu\n", av_n_rewrites);
	seq_printf(m, "paths rewritten    %llu\n", av_n_rewritten);
	seq_printf(m, "mode               %d\n", mode);
	seq_printf(m, "uid filter         %d\n", uid_filter);
	seq_printf(m, "intercept          %d\n", intercept);
	seq_printf(m, "guest only         %d\n", guest_only);
	seq_printf(m, "match              %s\n", match);
	spin_unlock_irqrestore(&av_lock, flags);
	return 0;
}

static int av_stats_open(struct inode *inode, struct file *file)
{
	return single_open(file, av_stats_show, NULL);
}

static const struct proc_ops av_stats_ops = {
	.proc_open	= av_stats_open,
	.proc_read	= seq_read,
	.proc_lseek	= seq_lseek,
	.proc_release	= single_release,
};

static int av_log_show(struct seq_file *m, void *v)
{
	unsigned long flags;
	u32 i, count = av_log_head;

	seq_printf(m, "%-6s %-6s %-18s %-18s %-20s %-10s %s\n",
		   "pid", "uid", "ip", "site", "ip-in", "guest", "path");
	for (i = 0; i < count; i++) {
		struct av_event *e = &av_log[(count - 1 - i) % AV_LOG_SLOTS];
		char in[AV_FILE_MAX];

		strscpy(in, e->ip_file, sizeof(in));
		if (!in[0])
			strscpy(in, "?", sizeof(in));
		seq_printf(m, "%-6u %-6u %-18lx %-18lx %-20s %-10s %s\n",
			   e->pid, e->uid, e->ip, e->site, in,
			   e->guest ? "guest" : "host", e->path);
	}

	seq_printf(m, "\n-- the reads --\n");
	seq_printf(m, "%-6s %-6s %-18s %-18s %-20s %-10s %s\n",
		   "pid", "uid", "ip", "site", "ip-in", "guest", "fd");
	for (i = 0; i < av_read_log_head; i++) {
		struct av_read_event *e = &av_read_log[(av_read_log_head - 1 - i) % AV_LOG_SLOTS];
		char in[AV_FILE_MAX];

		strscpy(in, e->ip_file, sizeof(in));
		if (!in[0])
			strscpy(in, "?", sizeof(in));
		seq_printf(m, "%-6u %-6u %-18lx %-18lx %-20s %-10s %ld\n",
			   e->pid, e->uid, e->ip, e->site, in,
			   e->guest ? "guest" : "host", e->fd);
	}

	spin_lock_irqsave(&av_lock, flags);
	seq_printf(m, "\n-- the paths the rewrite changed --\n");
	for (i = 0; i < av_read_log_head; i++) {
	}

	seq_printf(m, "\n-- the paths the rewrite changed --\n");
	for (i = 0; i < av_rewrite_log_head; i++) {
		const char *p = av_rewrite_log[(av_rewrite_log_head - 1 - i) %
					       AV_REWRITE_LOG_SLOTS];

		if (p[0])
			seq_printf(m, "%s\n", p);
	}

	seq_printf(m, "\n%llu events\n", av_log_seq);
	spin_unlock_irqrestore(&av_lock, flags);
	return 0;
}

static int av_log_open(struct inode *inode, struct file *file)
{
	return single_open(file, av_log_show, NULL);
}

static const struct proc_ops av_log_ops = {
	.proc_open	= av_log_open,
	.proc_read	= seq_read,
	.proc_lseek	= seq_lseek,
	.proc_release	= single_release,
};

/* ------------------------------------------------------------------ */
/* the probes                                                          */
/* ------------------------------------------------------------------ */

/*
 * The syscall entry.
 *
 * On x86_64 the syscall wrappers are generated as
 *
 *	long __x64_sys_openat(const struct pt_regs *regs)
 *
 * so the probed function's FIRST argument is a pointer to the USER's
 * pt_regs -- the frame entry_SYSCALL_64 built on the per-CPU entry stack.
 * The handler's own "regs" is the kernel exception frame, in which
 * regs->ip is the kernel address of the breakpoint, which says nothing.
 * The user's RIP and the user's stack pointer live in the user frame.
 */
static int av_syscall_pre(struct kprobe *p, struct pt_regs *regs, long nr)
{
	const struct pt_regs *ur = (const struct pt_regs *)regs->di;
	u32 uid;
	unsigned long ip, site;
	char path[AV_PATH_MAX];
	char site_file[AV_FILE_MAX];
	char ip_file[AV_FILE_MAX];
	bool guest = false;
	bool watched;
	struct av_task *t;
	unsigned long flags;

	if (!ur || (long)ur->orig_ax != nr)
		return 0;

	uid = from_kuid_munged(current_user_ns(), current_uid());
	if (uid_filter >= 0) {
		if (uid != (u32)uid_filter)
			return 0;
	} else if (uid < AV_UID_MIN || uid >= AV_UID_MAX) {
		return 0;
	}

	t = av_task_slot(current, true);
	if (!t)
		return 0;
	if (t->in_view)
		return 0;

	av_copy_path(path, sizeof(path), (const char __user *)ur->si);

	/*
	 * Is this one of ours?  The answer is kept, because the open
	 * that returns later asks about the descriptor it produced.
	 */
	watched = (!proc_only || !strncmp(path, "/proc/", 6)) &&
		  av_match_path(path);

	ip = ur->ip;
	/*
	 * The stack at the syscall entry:
	 *
	 *   [sp]      the return address the syscall instruction pushed
	 *   [sp + 8]  the %rax the dispatcher body pushed before it
	 *   [sp + 16] the return address of the call into the thunk --
	 *              the CALL SITE, which is what tells the guest's open
	 *              apart from the translator's own
	 */
	if (watched)
		guest = av_call_is_guest(ip, ur->sp, &site, ip_file, site_file);

	spin_lock_irqsave(&av_lock, flags);
	/*
	 * The path of THIS open, watched or not.  It has to be the
	 * current one: the open that returns later asks whether the
	 * descriptor it produced is one of ours, and a path left over
	 * from an earlier open would answer wrongly.
	 */
	strscpy(t->path, path, sizeof(t->path));
	t->pending = watched;
	if (watched) {
		t->guest = guest;
		t->pid = current->tgid;
		t->tgid = current->tgid;
		t->uid = uid;
		t->site = site;
		t->ip = ip;
		strscpy(t->site_file, site_file, sizeof(t->site_file));
		strscpy(t->ip_file, ip_file, sizeof(t->ip_file));
		av_n_opens++;
		if (guest)
			av_n_guest++;
	}
	spin_unlock_irqrestore(&av_lock, flags);

	if (watched)
		av_log_event(current->tgid, uid, ip, site, site_file, ip_file,
			     path, guest, false);
	return 0;
}

static int av_openat_pre(struct kprobe *p, struct pt_regs *regs)
{
	return av_syscall_pre(p, regs, __NR_openat);
}

static int av_openat2_pre(struct kprobe *p, struct pt_regs *regs)
{
	return av_syscall_pre(p, regs, __NR_openat2);
}

/*
 * open(path, flags, mode) -- the THREE argument open.
 *
 * The translator has one dispatcher body per ARGUMENT COUNT, so its own
 * three argument calls go through a different body than the guest's
 * four argument openat.  Watching only openat would miss half of the
 * traffic, and the half that belongs to the translator itself.
 */
static int av_open_pre(struct kprobe *p, struct pt_regs *regs)
{
	return av_syscall_pre(p, regs, __NR_open);
}

/*
 * read(fd, buf, count) -- the read of a maps file.
 *
 * The measurement on the device (2026-12-04) says the guest's maps read is
 * NOT a separate open: the translator opens /proc/<pid>/maps ONCE and
 * serves the guest's reads from that descriptor.  So the read is where the
 * guest's maps traffic enters the kernel, and the descriptor is what says
 * which file it is.
 */
static int av_read_pre(struct kretprobe_instance *ri, struct pt_regs *regs)
{
	const struct pt_regs *ur = (const struct pt_regs *)regs->di;
	u32 uid;
	bool guest = false;
	struct av_task *t;
	unsigned long flags;

	if (!ur || (long)ur->orig_ax != __NR_read)
		return 0;

	uid = from_kuid_munged(current_user_ns(), current_uid());
	if (uid_filter >= 0) {
		if (uid != (u32)uid_filter)
			return 0;
	} else if (uid < AV_UID_MIN || uid >= AV_UID_MAX) {
		return 0;
	}

	/*
	 * Is this a read of one of the maps descriptors?  The table says,
	 * and the answer costs one lookup -- the expensive part (resolving
	 * the call site to a mapping) is only done for the verbose log.
	 */
	if (!av_fd_is_maps((int)ur->di, uid, &guest))
		return 0;

	/*
	 * The read in flight: the rewrite needs the descriptor and the
	 * buffer when the read returns.
	 */
	t = av_task_slot(current, true);
	if (!t)
		return 0;

	t->in_read = true;
	t->read_guest = guest;
	t->read_fd = (long)ur->di;
	t->read_buf = ur->si;

	spin_lock_irqsave(&av_lock, flags);
	av_n_reads++;
	if (guest)
		av_n_reads_guest++;
	spin_unlock_irqrestore(&av_lock, flags);

	if (read_log) {
		unsigned long ip = ur->ip, site = 0;
		char ip_file[AV_FILE_MAX];
		char site_file[AV_FILE_MAX];
		bool g;

		g = av_call_is_guest(ip, ur->sp, &site, ip_file, site_file);
		av_log_read(current->tgid, uid, ip, site, ip_file, site_file,
			    (long)ur->di, g);
	}
	return 0;
}

/*
 * The open itself.
 *
 * do_file_open() is handed the struct filename the syscall built, with the
 * path already copied out of the user address space and into the kernel's
 * own buffer.  Rewriting the name there is a pointer change and a copy --
 * no user memory is touched, and the file the process ends up with is a
 * real file with a real inode.
 */
static int av_dofileopen_pre(struct kprobe *p, struct pt_regs *regs)
{
	struct filename *fname = (struct filename *)regs->si;
	struct av_task *t;
	unsigned long flags;
	bool do_it = false;

	/*
	 * do_file_open() accepts an ERROR POINTER as the filename -- it
	 * checks IS_ERR(pathname) itself -- so the name must not be read
	 * before that test: an ERR_PTR is not NULL, and reading through
	 * it oopses.  On this port an oops is fatal.
	 */
	if (IS_ERR_OR_NULL(fname) || !fname->name)
		return 0;

	t = av_task_slot(current, false);
	if (!t)
		return 0;

	spin_lock_irqsave(&av_lock, flags);
	if (!t->pending) {
		/*
		 * An open the module did not watch: nothing to do.  The path
		 * in the slot is the CURRENT one -- the syscall entry records
		 * every open -- so nothing has to be cleared here.
		 */
		spin_unlock_irqrestore(&av_lock, flags);
		return 0;
	}
	t->pending = false;

	if (intercept && mode == 1 && (!guest_only || t->guest)) {
		do_it = true;
		t->serve = strstr(t->path, "maps") ? 0 : 1;
		strscpy(t->serve_path, t->path, sizeof(t->serve_path));
		av_n_intercepted++;
	}
	spin_unlock_irqrestore(&av_lock, flags);

	if (do_it) {
		const char *old = fname->name;
		size_t n = strlen(AV_VIEW_PATH) + 1;

		memcpy((void *)fname->iname, AV_VIEW_PATH, n);
		fname->name = fname->iname;
		/*
		 * A path longer than the embedded buffer lives in its own
		 * allocation, and putname() frees whatever name->name points
		 * at -- so the old buffer is freed here and the embedded one
		 * is left for putname() to find.
		 */
		if (old != fname->iname)
			kfree(old);

		av_log_event(current->tgid, t->uid, t->ip, t->site, t->site_file,
			     t->ip_file, t->path, t->guest, true);
	}
	return 0;
}

/*
 * The read, at its return: the rewrite.
 *
 * The descriptor is the one the GUEST opened (the task's table says so,
 * and says whose it is), and the buffer is the one the read filled.  The
 * kernel's own proc file is served as it is -- the translator's parser
 * depends on its chunking -- and the paths in it are rewritten where the
 * reader can see them.
 */
static int av_read_post(struct kretprobe_instance *ri, struct pt_regs *regs)
{
	long n = (long)regs->ax;
	struct av_task *t;
	unsigned long flags;
	int rewritten;

	t = av_task_slot(current, false);
	if (!t || !t->in_read)
		return 0;
	t->in_read = false;

	if (n <= 0 || mode != 2 || !t->read_guest)
		return 0;

	rewritten = av_rewrite_user_buffer(t->read_buf, n);
	if (rewritten) {
		spin_lock_irqsave(&av_lock, flags);
		av_n_rewrites++;
		av_n_rewritten += rewritten;
		spin_unlock_irqrestore(&av_lock, flags);
	}
	return 0;
}

static int av_read_entry(struct kretprobe_instance *ri, struct pt_regs *regs)
{
	return av_read_pre(ri, regs);
}

/*
 * The descriptor the open returned: remember it when the file was a maps
 * one, and whose it is.
 */
static int av_open_post(struct kretprobe_instance *ri, struct pt_regs *regs)
{
	long fd = (long)regs->ax;
	struct av_task *t;
	unsigned long flags;
	bool maps, guest;

	if (fd < 0)
		return 0;
	t = av_task_slot(current, false);
	if (!t)
		return 0;

	spin_lock_irqsave(&av_lock, flags);
	/*
	 * The path the syscall carried is the test -- the same one the
	 * watch uses -- so a descriptor is in the table only when the
	 * open that produced it was one of ours.
	 */
	maps = av_match_path(t->path);
	guest = t->guest;
	spin_unlock_irqrestore(&av_lock, flags);

	/*
	 * OUTSIDE the lock: av_note_fd() takes it itself, and a
	 * spinlock taken twice in one path is a self deadlock.  That is
	 * not a panic, it is a hang: the port stops answering and
	 * nothing is written to the pstore (measured 2026-12-04).
	 */
	if (maps)
		av_note_fd((int)fd, t->uid, guest);
	return 0;
}

static struct kprobe av_kp_openat = {
	.symbol_name	= "__x64_sys_openat",
	.pre_handler	= av_openat_pre,
};

static struct kprobe av_kp_open_sys = {
	.symbol_name	= "__x64_sys_open",
	.pre_handler	= av_open_pre,
};

static struct kretprobe av_kp_read = {
	.kp.symbol_name	= "__x64_sys_read",
	.entry_handler	= av_read_entry,
	.handler	= av_read_post,
	.maxactive	= 512,
};

static struct kretprobe av_kp_openat_post = {
	.kp.symbol_name	= "__x64_sys_openat",
	.handler	= av_open_post,
	.maxactive	= 64,
};

static struct kretprobe av_kp_openat2_post = {
	.kp.symbol_name	= "__x64_sys_openat2",
	.handler	= av_open_post,
	.maxactive	= 64,
};

static struct kretprobe av_kp_open_sys_post = {
	.kp.symbol_name	= "__x64_sys_open",
	.handler	= av_open_post,
	.maxactive	= 64,
};

static struct kprobe av_kp_openat2 = {
	.symbol_name	= "__x64_sys_openat2",
	.pre_handler	= av_openat2_pre,
};

static struct kprobe av_kp_dofileopen = {
	.symbol_name	= "do_file_open",
	.pre_handler	= av_dofileopen_pre,
};

/* Which of the return side's probes are armed. */
static bool av_have_read;
static bool av_have_openat_post;
static bool av_have_openat2_post;
static bool av_have_open_sys_post;
static bool av_have_dofileopen;

static int __init av_init(void)
{
	int err;

	av_dir = proc_mkdir_mode("aopc_view", 0755, NULL);
	if (!av_dir) {
		pr_err("aopc_view: cannot make /proc/aopc_view\n");
		return -ENOMEM;
	}

	if (!proc_create("view", 0444, av_dir, &av_view_ops)) {
		pr_err("aopc_view: cannot make /proc/aopc_view/view\n");
		return -ENOMEM;
	}
	if (!proc_create("stats", 0444, av_dir, &av_stats_ops)) {
		pr_err("aopc_view: cannot make /proc/aopc_view/stats\n");
		return -ENOMEM;
	}
	if (!proc_create("log", 0444, av_dir, &av_log_ops)) {
		pr_err("aopc_view: cannot make /proc/aopc_view/log\n");
		return -ENOMEM;
	}

	err = register_kprobe(&av_kp_openat);
	if (err) {
		pr_err("aopc_view: the openat probe failed: %d\n", err);
		return err;
	}
	err = register_kprobe(&av_kp_openat2);
	if (err) {
		pr_err("aopc_view: the openat2 probe failed: %d\n", err);
		goto unreg_openat;
	}
	/*
	 * The interception of mode 1 rewrites the name inside
	 * do_file_open(), and that is the ONLY place where the module
	 * touches a pointer the kernel owns.  So the probe is armed in
	 * that mode alone, and in mode 2 the module never dereferences
	 * anything that can be an error pointer.
	 */
	if (mode == 1) {
		err = register_kprobe(&av_kp_dofileopen);
		if (err) {
			pr_err("aopc_view: the do_file_open probe failed: %d\n", err);
			goto unreg_openat2;
		}
		av_have_dofileopen = true;
	}
	err = register_kprobe(&av_kp_open_sys);
	if (err) {
		pr_err("aopc_view: the open probe failed: %d\n", err);
		goto unreg_openfile;
	}
	/*
	 * The return side: the descriptor an open produced, and the file
	 * behind it.  The read one is required -- without it there is no
	 * rewrite; the others are a refinement, and a kernel that inlines
	 * do_file_open() away still tells the maps apart by their path.
	 */
	err = register_kretprobe(&av_kp_read);
	if (err) {
		pr_err("aopc_view: the read probe failed: %d\n", err);
		goto unreg_open_sys;
	}
	av_have_read = true;

	err = register_kretprobe(&av_kp_openat_post);
	if (err)
		pr_warn("aopc_view: the openat return probe failed: %d\n", err);
	else
		av_have_openat_post = true;

	err = register_kretprobe(&av_kp_openat2_post);
	if (err)
		pr_warn("aopc_view: the openat2 return probe failed: %d\n", err);
	else
		av_have_openat2_post = true;

	err = register_kretprobe(&av_kp_open_sys_post);
	if (err)
		pr_warn("aopc_view: the open return probe failed: %d\n", err);
	else
		av_have_open_sys_post = true;

	pr_info("aopc_view: armed (uid %d, intercept %d, guest_only %d, match %s)\n",
		uid_filter, intercept, guest_only, match);
	return 0;

unreg_open_sys:
	unregister_kprobe(&av_kp_open_sys);
unreg_openfile:
	if (av_have_dofileopen)
		unregister_kprobe(&av_kp_dofileopen);
unreg_openat2:
	unregister_kprobe(&av_kp_openat2);
unreg_openat:
	unregister_kprobe(&av_kp_openat);
	return -ENODEV;
}

static void __exit av_exit(void)
{
	if (av_have_open_sys_post)
		unregister_kretprobe(&av_kp_open_sys_post);
	if (av_have_openat2_post)
		unregister_kretprobe(&av_kp_openat2_post);
	if (av_have_openat_post)
		unregister_kretprobe(&av_kp_openat_post);
	if (av_have_read)
		unregister_kretprobe(&av_kp_read);
	unregister_kprobe(&av_kp_open_sys);
	if (av_have_dofileopen)
		unregister_kprobe(&av_kp_dofileopen);
	unregister_kprobe(&av_kp_openat2);
	unregister_kprobe(&av_kp_openat);
	proc_remove(av_dir);
	pr_info("aopc_view: unloaded\n");
}

module_init(av_init);
module_exit(av_exit);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("aopc_view -- the port's own per-app syscall view, in the kernel");
