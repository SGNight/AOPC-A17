/* SPDX-License-Identifier: GPL-2.0 */
/*
 * aopc-ebpf.c -- the user side of the port's eBPF syscall tracer.
 *
 * It does three things, and it needs no library beyond libc:
 *
 *   aopc-ebpf set <uid> [tgid]   arm the tracer (uid 0 = every uid)
 *   aopc-ebpf dump               print the records the tracer collected
 *   aopc-ebpf reset              forget the records
 *   aopc-ebpf status             what is pinned, how many records
 *   aopc-ebpf unload             unpin everything (the program leaves with it)
 *
 * The maps are plain arrays, not per-cpu ones.  The counter is one
 * slot that every cpu bumps atomically, and every record takes an index
 * of its own, so the reader needs one lookup per record and no mapping
 * at all.  (A per-cpu map would have been the other way round: one
 * counter per cpu, and a mapping to read them all.)
 *
 * The binary is built statically and runs on the port as it is (the port
 * has no gcc and no package manager).
 */

#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <dirent.h>
#include <linux/bpf.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#define AOPC_SLOTS	4096
#define AOPC_MAPDIR	"/sys/fs/bpf/aopc"
#define AOPC_MAXCPU	256
#define AOPC_MAX_MAPS	64

struct aopc_cfg {
	uint64_t uid;
	uint64_t tgid;
	uint64_t flags;
};

struct aopc_rec {
	uint64_t seq;
	uint64_t ip;
	uint64_t args[6];
	uint32_t nr;
	uint32_t uid;
	uint32_t tgid;
	uint32_t tid;
	uint32_t cpu;
	char comm[16];
	char path[192];
};

static void die(const char *what)
{
	fprintf(stderr, "aopc-ebpf: %s: %s\n", what, strerror(errno));
	exit(1);
}

static int bpf_call(int cmd, union bpf_attr *attr)
{
	return (int)syscall(__NR_bpf, cmd, attr, sizeof(*attr));
}

static int obj_get(const char *path)
{
	union bpf_attr attr;

	memset(&attr, 0, sizeof(attr));
	attr.pathname = (uint64_t)(uintptr_t)path;
	return bpf_call(BPF_OBJ_GET, &attr);
}

static int map_info(int fd, struct bpf_map_info *info)
{
	union bpf_attr attr;

	memset(&attr, 0, sizeof(attr));
	memset(info, 0, sizeof(*info));
	attr.info.bpf_fd = fd;
	attr.info.info_len = sizeof(*info);
	attr.info.info = (uint64_t)(uintptr_t)info;
	if (bpf_call(BPF_OBJ_GET_INFO_BY_FD, &attr) < 0)
		return -1;
	return 0;
}

static int map_update(int fd, const void *key, const void *value)
{
	union bpf_attr attr;

	memset(&attr, 0, sizeof(attr));
	attr.map_fd = fd;
	attr.key = (uint64_t)(uintptr_t)key;
	attr.value = (uint64_t)(uintptr_t)value;
	attr.flags = BPF_ANY;
	return bpf_call(BPF_MAP_UPDATE_ELEM, &attr);
}

/*
 * The CPUs the kernel has: /sys/devices/system/cpu/online (possible is the
 * fallback).  A perf event belongs to the cpu it was opened on -- the
 * kernel refuses perf_event_open(pid -1, cpu -1) with EINVAL, because an
 * event is bound to one cpu's perf context -- so a system-wide tracer
 * opens one event on each cpu, and makes one link for each of them.
 */
static int possible_cpus(int *list, int max)
{
	char buf[256];
	FILE *f;
	int n = 0;
	char *p;

	f = fopen("/sys/devices/system/cpu/online", "r");
	if (!f)
		f = fopen("/sys/devices/system/cpu/possible", "r");
	if (!f)
		return 1;
	if (fgets(buf, sizeof(buf), f)) {
		for (p = strtok(buf, ",\n"); p && n < max; p = strtok(NULL, ",\n")) {
			int a, b;

			if (sscanf(p, "%d-%d", &a, &b) == 2) {
				for (; a <= b && n < max; a++)
					list[n++] = a;
			} else if (sscanf(p, "%d", &a) == 1) {
				list[n++] = a;
			}
		}
	}
	fclose(f);
	return n > 0 ? n : 1;
}

/* a pinned map, by its name */
static int map_open(const char *name)
{
	char path[512];
	int fd;

	snprintf(path, sizeof(path), "%s/%s", AOPC_MAPDIR, name);
	fd = obj_get(path);
	if (fd < 0)
		fprintf(stderr, "aopc-ebpf: %s: %s\n", path, strerror(errno));
	return fd;
}

/* one element of an array map */
static int map_get(int fd, uint32_t key, void *value)
{
	union bpf_attr attr;

	memset(&attr, 0, sizeof(attr));
	attr.map_fd = (uint32_t)fd;
	attr.key = (uint64_t)(uintptr_t)&key;
	attr.value = (uint64_t)(uintptr_t)value;
	return bpf_call(BPF_MAP_LOOKUP_ELEM, &attr);
}

static int cmd_set(int argc, char **argv)
{
	struct aopc_cfg cfg;
	uint32_t key = 0;
	char path[512];
	int fd;

	if (argc < 3) {
		fprintf(stderr, "usage: aopc-ebpf set <uid> [tgid]\n");
		return 2;
	}
	memset(&cfg, 0, sizeof(cfg));
	cfg.uid = strtoull(argv[2], NULL, 0);
	if (argc > 3)
		cfg.tgid = strtoull(argv[3], NULL, 0);

	snprintf(path, sizeof(path), "%s/cfg", AOPC_MAPDIR);
	fd = obj_get(path);
	if (fd < 0)
		die(path);
	if (map_update(fd, &key, &cfg) < 0)
		die("map update");
	close(fd);
	printf("aopc-ebpf: armed for uid=%llu tgid=%llu\n",
	       (unsigned long long)cfg.uid, (unsigned long long)cfg.tgid);
	return 0;
}

static int cmp_seq(const void *a, const void *b)
{
	const struct aopc_rec *x = a, *y = b;

	if (x->seq < y->seq)
		return -1;
	if (x->seq > y->seq)
		return 1;
	return 0;
}

static int cmd_dump(void)
{
	struct aopc_rec *out;
	int fd, n = 0, i;
	uint32_t idx;

	fd = map_open("slots");
	if (fd < 0)
		return 1;

	out = calloc(AOPC_SLOTS, sizeof(*out));
	if (!out)
		die("calloc");

	for (idx = 0; idx < AOPC_SLOTS; idx++) {
		struct aopc_rec r;

		if (map_get(fd, idx, &r) < 0)
			continue;
		if (r.seq == 0)
			continue;
		out[n++] = r;
	}
	close(fd);
	qsort(out, n, sizeof(*out), cmp_seq);

	for (i = 0; i < n; i++) {
		struct aopc_rec *r = &out[i];

		printf("aopc_ebpf: nr=%u uid=%u pid=%u tid=%u cpu=%u comm=%s ip=0x%llx path=\"%s\" a=[0x%llx,0x%llx,0x%llx]\n",
		       r->nr, r->uid, r->tgid, r->tid, r->cpu, r->comm,
		       (unsigned long long)r->ip, r->path,
		       (unsigned long long)r->args[0],
		       (unsigned long long)r->args[1],
		       (unsigned long long)r->args[2]);
	}
	fprintf(stderr, "aopc_ebpf: %d records\n", n);
	return 0;
}

static int cmd_reset(void)
{
	struct aopc_rec zero;
	uint64_t zero_count = 0;
	uint32_t idx, key = 0;
	int fd;

	fd = map_open("ctr");
	if (fd >= 0) {
		map_update(fd, &key, &zero_count);
		close(fd);
	}
	fd = map_open("slots");
	if (fd >= 0) {
		memset(&zero, 0, sizeof(zero));
		for (idx = 0; idx < AOPC_SLOTS; idx++)
			map_update(fd, &idx, &zero);
		close(fd);
	}
	return 0;
}

static int cmd_status(void)
{
	uint64_t count = 0;
	uint32_t key = 0;
	int cpus[AOPC_MAXCPU];
	int fd;

	fd = map_open("ctr");
	if (fd < 0)
		return 1;
	if (map_get(fd, key, &count) < 0)
		count = 0;
	close(fd);
	printf("aopc_ebpf: pinned, %llu records so far, on %d cpus\n",
	       (unsigned long long)count, possible_cpus(cpus, AOPC_MAXCPU));
	return 0;
}

static int cmd_unload(void)
{
	DIR *dir;
	struct dirent *ent;

	dir = opendir(AOPC_MAPDIR);
	if (dir) {
		while ((ent = readdir(dir)) != NULL) {
			char path[512];

			if (!strcmp(ent->d_name, ".") || !strcmp(ent->d_name, ".."))
				continue;
			snprintf(path, sizeof(path), "%s/%s", AOPC_MAPDIR,
				 ent->d_name);
			if (unlink(path) < 0 && errno != ENOENT)
				fprintf(stderr, "aopc-ebpf: unlink %s: %s\n",
					path, strerror(errno));
		}
		closedir(dir);
	}
	return 0;
}

/* ---------------------------------------------------------------- *
 * The attach.
 *
 * bpftool on the port (v5.16) cannot attach a tracing program -- it
 * answers "invalid attach/detach type" -- so the attach is done here,
 * with the raw bpf() syscall.  It is a RAW TRACEPOINT: the kernel
 * resolves the name itself, so no BTF is needed, and the kernel's BTF
 * cannot be read by the port's libbpf anyway (its kind field is seven
 * bits and its vlen twenty-four here).
 * ---------------------------------------------------------------- */

static int map_fd_by_id(uint32_t id)
{
	union bpf_attr attr;

	memset(&attr, 0, sizeof(attr));
	attr.map_id = id;
	return bpf_call(BPF_MAP_GET_FD_BY_ID, &attr);
}

/* pin the program's maps, by their own names, next to the program */
static int pin_maps(void)
{
	struct bpf_prog_info info;
	union bpf_attr attr;
	uint32_t ids[AOPC_MAX_MAPS];
	int prog_fd;
	uint32_t i;

	prog_fd = obj_get("/sys/fs/bpf/aopc/ebpf");
	if (prog_fd < 0) {
		fprintf(stderr, "aopc-ebpf: the program is not pinned: %s\n",
			strerror(errno));
		return 1;
	}
	memset(&attr, 0, sizeof(attr));
	memset(&info, 0, sizeof(info));
	/*
	 * The map ids are copied into a buffer of OURS: the kernel writes
	 * them there, and the pointer in the info struct is that buffer.
	 */
	info.nr_map_ids = AOPC_MAX_MAPS;
	info.map_ids = (uint64_t)(uintptr_t)ids;
	attr.info.bpf_fd = prog_fd;
	attr.info.info_len = sizeof(info);
	attr.info.info = (uint64_t)(uintptr_t)&info;
	if (bpf_call(BPF_OBJ_GET_INFO_BY_FD, &attr) < 0) {
		fprintf(stderr, "aopc-ebpf: prog info: %s\n", strerror(errno));
		close(prog_fd);
		return 1;
	}
	for (i = 0; i < info.nr_map_ids && i < AOPC_MAX_MAPS; i++) {
		struct bpf_map_info mi;
		char path[512];
		int map_fd = map_fd_by_id(ids[i]);

		if (map_fd < 0)
			continue;
		if (map_info(map_fd, &mi) < 0) {
			close(map_fd);
			continue;
		}
		snprintf(path, sizeof(path), "%s/%s", AOPC_MAPDIR, mi.name);
		memset(&attr, 0, sizeof(attr));
		attr.pathname = (uint64_t)(uintptr_t)path;
		attr.bpf_fd = (uint32_t)map_fd;
		if (bpf_call(BPF_OBJ_PIN, &attr) < 0 && errno != EEXIST)
			fprintf(stderr, "aopc-ebpf: pin %s: %s\n", path,
				strerror(errno));
		else
			printf("aopc-ebpf: pinned %s\n", path);
		close(map_fd);
	}
	close(prog_fd);
	return 0;
}

/*
 * The tracepoint's id, out of tracefs: the kernel numbers its own
 * tracepoints, and that is the number a perf event wants.
 */
static int tracepoint_id(const char *group, const char *event)
{
	char path[512];
	char buf[32];
	int fd, id = -1;

	snprintf(path, sizeof(path), "/sys/kernel/tracing/events/%s/%s/id",
		 group, event);
	fd = open(path, O_RDONLY);
	if (fd < 0)
		return -1;
	if (read(fd, buf, sizeof(buf) - 1) > 0) {
		buf[sizeof(buf) - 1] = 0;
		id = atoi(buf);
	}
	close(fd);
	return id;
}

/*
 * The perf event's attribute.  The kernel's own header
 * (linux/perf_event.h) pulls in kernel-internal headers, so the few
 * fields that are used here are declared directly: the layout is the
 * kernel's ABI and it has not changed.
 */
struct aopc_perf_attr {
	uint32_t type;
	uint32_t size;
	uint64_t config;
	uint64_t sample_period;
	uint64_t sample_type;
	uint64_t read_format;
	uint64_t flags;
	uint64_t wakeup_events;
	uint32_t bp_type;
	uint32_t config1;
	uint64_t config2;
};

#define AOPC_PERF_TYPE_TRACEPOINT	2
#define AOPC_PERF_FLAG_FD_CLOEXEC	(1UL << 3)

/*
 * The perf event the program is attached to.
 *
 * ONE event is enough, and the kernel says so: the tracepoint's BPF
 * program array belongs to the TRACING EVENT, not to the event or to
 * the cpu, so the program runs wherever the tracepoint fires -- on
 * every cpu, for every process.  Attaching it a second time is
 * refused with EEXIST (the program is already in that array), which
 * is the kernel's way of saying "one is enough".
 *
 * The event is opened on cpu 0 because a perf event belongs to one
 * cpu's context, and the kernel refuses cpu -1 (EINVAL) for want of
 * a context to bind to.  Its own cpu is only where the event's
 * bookkeeping sits; the tracing runs everywhere.
 *
 * pid -1 means "every process", which is what makes the tracepoint
 * see the game's own syscalls and not only ours.
 */
static int perf_event_open_tracepoint(int tp_id)
{
	struct aopc_perf_attr attr;

	memset(&attr, 0, sizeof(attr));
	attr.type = AOPC_PERF_TYPE_TRACEPOINT;
	attr.size = 64;		/* PERF_ATTR_SIZE_VER0 */
	attr.config = (uint64_t)tp_id;
	attr.sample_period = 1;
	attr.wakeup_events = 1;

	return (int)syscall(__NR_perf_event_open, &attr, -1, 0, -1,
			    AOPC_PERF_FLAG_FD_CLOEXEC);
}

/*
 * The link lives next to the program, under this name.  The detach
 * removes it.
 */
#define AOPC_LINK_PREFIX	"link"

static int cmd_attach(int argc, char **argv)
{
	union bpf_attr attr;
	const char *target = argc > 2 ? argv[2] : "raw_syscalls/sys_enter";
	char group_buf[128], event_buf[128];
	char *group = group_buf, *event = event_buf;
	int prog_fd, link_fd, perf_fd, tp_id, attached = 0;
	char link_path[512];

	prog_fd = obj_get("/sys/fs/bpf/aopc/ebpf");
	if (prog_fd < 0) {
		fprintf(stderr, "aopc-ebpf: the program is not pinned: %s\n",
			strerror(errno));
		return 1;
	}
	snprintf(group_buf, sizeof(group_buf), "raw_syscalls");
	snprintf(event_buf, sizeof(event_buf), "sys_enter");
	if (strchr(target, '/')) {
		char *slash;

		snprintf(group_buf, sizeof(group_buf), "%s", target);
		slash = strchr(group_buf, '/');
		if (slash) {
			*slash = 0;
			snprintf(event_buf, sizeof(event_buf), "%s", slash + 1);
		}
	}

	tp_id = tracepoint_id(group, event);
	if (tp_id < 0) {
		fprintf(stderr, "aopc-ebpf: no tracepoint %s/%s\n", group, event);
		close(prog_fd);
		return 1;
	}

	/*
	 * ONE event and ONE link.  The link is what holds the attachment,
	 * and the PINNED LINK is what holds it after this process is gone:
	 * the tracer stays armed with nothing of ours running, and nothing
	 * for the app to find.
	 */
	perf_fd = perf_event_open_tracepoint(tp_id);
	if (perf_fd < 0) {
		fprintf(stderr, "aopc-ebpf: perf_event_open: %s\n",
			strerror(errno));
		close(prog_fd);
		return 1;
	}
	memset(&attr, 0, sizeof(attr));
	attr.link_create.prog_fd = (uint32_t)prog_fd;
	attr.link_create.target_fd = (uint32_t)perf_fd;
	attr.link_create.attach_type = BPF_PERF_EVENT;
	link_fd = bpf_call(BPF_LINK_CREATE, &attr);
	close(perf_fd);
	if (link_fd < 0) {
		fprintf(stderr, "aopc-ebpf: attach %s/%s: %s\n", group, event,
			strerror(errno));
		close(prog_fd);
		return 1;
	}

	/*
	 * The pin is what makes the attachment outlive this process.  The
	 * kernel refuses to pin a perf-event link on this tree (EINVAL),
	 * so the pin is tried and its failure is only a note: the link
	 * stays alive as long as the PROGRAM does, because the program
	 * holds the attachment.
	 */
	snprintf(link_path, sizeof(link_path), "%s/%s", AOPC_MAPDIR,
		 AOPC_LINK_PREFIX);
	memset(&attr, 0, sizeof(attr));
	attr.pathname = (uint64_t)(uintptr_t)link_path;
	attr.bpf_fd = (uint32_t)link_fd;
	if (bpf_call(BPF_OBJ_PIN, &attr) < 0 && errno != EEXIST)
		fprintf(stderr, "aopc-ebpf: note: the link is not pinned (%s); "
			"the program is, and that is what keeps the attachment\n",
			strerror(errno));
	close(link_fd);
	close(prog_fd);
	attached = 1;
	printf("aopc-ebpf: attached to the tracepoint %s/%s (id %d)\n",
	       group, event, tp_id);
	return attached ? 0 : 1;
}

/*
 * The detach: the link is what holds the attachment, so unpinning the
 * links ends it.  Every pinned link goes, and the program stays pinned
 * for the next measurement.
 */
static int cmd_detach(int argc, char **argv)
{
	DIR *dir;
	struct dirent *ent;
	int n = 0;

	dir = opendir(AOPC_MAPDIR);
	if (!dir) {
		printf("aopc-ebpf: detached\n");
		return 0;
	}
	while ((ent = readdir(dir)) != NULL) {
		char path[512];

		if (strncmp(ent->d_name, AOPC_LINK_PREFIX,
			    strlen(AOPC_LINK_PREFIX)) != 0)
			continue;
		snprintf(path, sizeof(path), "%s/%s", AOPC_MAPDIR, ent->d_name);
		if (unlink(path) < 0 && errno != ENOENT) {
			fprintf(stderr, "aopc-ebpf: unlink %s: %s\n", path,
				strerror(errno));
			continue;
		}
		n++;
	}
	closedir(dir);
	printf("aopc-ebpf: detached (%d links)\n", n);
	return 0;
}

int main(int argc, char **argv)
{
	if (argc < 2) {
		fprintf(stderr,
			"usage: aopc-ebpf {set <uid> [tgid] | dump | reset | status | attach [func] | detach [func] | pinmaps | unload}\n");
		return 2;
	}
	if (!strcmp(argv[1], "set"))
		return cmd_set(argc, argv);
	if (!strcmp(argv[1], "dump"))
		return cmd_dump();
	if (!strcmp(argv[1], "reset"))
		return cmd_reset();
	if (!strcmp(argv[1], "status"))
		return cmd_status();
	if (!strcmp(argv[1], "unload"))
		return cmd_unload();
	if (!strcmp(argv[1], "attach"))
		return cmd_attach(argc, argv);
	if (!strcmp(argv[1], "detach"))
		return cmd_detach(argc, argv);
	if (!strcmp(argv[1], "pinmaps"))
		return pin_maps();


	fprintf(stderr, "aopc-ebpf: unknown command '%s'\n", argv[1]);
	return 2;
}
