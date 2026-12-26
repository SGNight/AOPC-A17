// SPDX-License-Identifier: GPL-2.0
/*
 * aopc-ebpf.bpf.c -- the port's syscall tracer, as an eBPF program.
 *
 * WHY THIS EXISTS
 *
 * The port already has a syscall tracer: kernel/aopc_trace.c, a kprobe on
 * the syscall entry, armed by the kernel command line (aopc_trace=<uid>).
 * It sees every attempt the app makes -- through libc or through the
 * translator -- and it prints the path.  Two things about it are wrong
 * for the work that is open now:
 *
 *   1. it is armed by the KERNEL COMMAND LINE, so every measurement needs
 *      an edit of the ESP's grub.cfg and a REBOOT of the port;
 *   2. it watches a FIXED LIST of syscalls.  That list was wrong once: the
 *      first version watched openat, openat2, statx and readlinkat, and
 *      none of the four calls the anti-cheat actually makes was in it --
 *      which reads as "the game never touches that path", the wrong
 *      conclusion from the wrong measurement.
 *
 * This program watches EVERY syscall, of every process, and can be armed
 * and disarmed at runtime.  It is also invisible in a way the port's
 * ptrace tracer is not: it is kernel-side, so the app's /proc/self/status
 * carries no TracerPid, its task state never becomes "t (tracing stop)",
 * and the attachment outlives the process that made it -- so there is no
 * process of ours for the app to find while it runs.
 *
 * WHERE IT ATTACHES
 *
 * The raw tracepoint "sys_enter" -- the kernel's own tracepoint for the
 * syscall entry, which every syscall passes through.  Its context carries
 * the syscall number and the six arguments, and the arguments are the
 * app's own values, so the path a call carries can be read out of the
 * app's address space.
 *
 * WHY A RAW TRACEPOINT AND NOT fentry
 *
 * An fentry program would also see the user-space instruction pointer,
 * which the port's kernel tracer prints as "ip=" (it says whether the
 * caller was the translator or the app itself).  But an fentry program
 * names its target in the kernel's BTF, and the port's bpftool carries
 * libbpf 1.4 -- which cannot read THIS kernel's BTF: the kind field is
 * seven bits and the vlen twenty-four here, and the old reader walks off
 * the end of it.  So the program is loaded without its target and the
 * attach is refused.
 *
 * The raw tracepoint needs no BTF at all: it is named by its own name,
 * and the kernel resolves it.  What is given up is the instruction
 * pointer; the uid, the pid, the thread and the path are all still there,
 * and with the tracer armed for one uid they are what the measurement
 * wants anyway.
 *
 * THE RECORDS
 *
 * Each syscall becomes one record in a ring of slots (a plain array
 * map): the number, the arguments, the uid, the pid, the thread, the
 * cpu, the thread's name and -- for the syscalls that take a path -- the
 * path itself, read out of the app's address space with
 * bpf_probe_read_user_str.
 */

#include "bpf_min.h"

#define AOPC_SLOTS	4096	/* records kept */

/*
 * The raw tracepoint's context:
 *
 *	struct trace_event_raw_sys_enter {
 *		struct trace_entry ent;	 * 8 bytes *
 *		long id;			 * the syscall number *
 *		unsigned long args[6];	 * the arguments *
 *	};
 *
 * The layout is the kernel's own (include/trace/events/syscalls.h), and
 * the build script checks the offsets against the tree the port builds.
 */
struct aopc_tp {
	u64 ent;
	u64 id;
	u64 args[6];
};

struct aopc_cfg {
	u64 uid;		/* 0 = every uid */
	u64 tgid;		/* 0 = every process */
	u64 flags;
};

struct aopc_rec {
	u64 seq;
	u64 ip;
	u64 args[6];
	u32 nr;
	u32 uid;
	u32 tgid;
	u32 tid;
	u32 cpu;
	char comm[16];
	char path[192];
};

/*
 * The maps are plain arrays, not per-CPU ones: the counter is shared and
 * bumped atomically, so every record takes an index of its own, and the
 * reader can then fetch a record with one lookup -- no mapping, no
 * per-CPU layout to get right on the other side.
 */
struct {
	__uint(type, 2);		/* BPF_MAP_TYPE_ARRAY */
	__uint(max_entries, 1);
	__type(key, u32);
	__type(value, struct aopc_cfg);
} cfg SEC(".maps");

struct {
	__uint(type, 2);		/* BPF_MAP_TYPE_ARRAY */
	__uint(max_entries, AOPC_SLOTS);
	__type(key, u32);
	__type(value, struct aopc_rec);
} slots SEC(".maps");

struct {
	__uint(type, 2);		/* BPF_MAP_TYPE_ARRAY */
	__uint(max_entries, 1);
	__type(key, u32);
	__type(value, u64);
} ctr SEC(".maps");

/*
 * Which argument holds the path, and whether this syscall has one at
 * all.  The numbers are x86_64's own (asm/unistd_64.h); the build script
 * checks them against the host's header, so a table that drifts is a
 * build error and not a silent blind spot.
 *
 *   0 = the path is the first argument   (open, stat, access, ...)
 *   1 = the path is the second argument  (the *at() calls: a directory
 *       file descriptor first, then the path)
 */
static __always_inline int aopc_path_arg(u32 nr)
{
	switch (nr) {
	case 2:		/* open */
	case 4:		/* stat */
	case 6:		/* lstat */
	case 21:	/* access */
	case 59:	/* execve */
	case 76:	/* truncate */
	case 82:	/* rename */
	case 83:	/* mkdir */
	case 84:	/* rmdir */
	case 86:	/* link */
	case 87:	/* unlink */
	case 88:	/* symlink */
	case 89:	/* readlink */
	case 90:	/* chmod */
	case 92:	/* chown */
	case 133:	/* mknod */
	case 235:	/* utimes */
		return 0;

	case 257:	/* openat */
	case 258:	/* mkdirat */
	case 259:	/* mknodat */
	case 260:	/* fchownat */
	case 262:	/* newfstatat */
	case 263:	/* unlinkat */
	case 264:	/* renameat */
	case 265:	/* linkat */
	case 266:	/* symlinkat */
	case 267:	/* readlinkat */
	case 268:	/* fchmodat */
	case 269:	/* faccessat */
	case 280:	/* utimensat */
	case 303:	/* name_to_handle_at */
	case 322:	/* execveat */
	case 332:	/* statx */
	case 437:	/* openat2 */
	case 439:	/* faccessat2 */
		return 1;

	default:
		return -1;
	}
}

SEC("tracepoint/raw_syscalls/sys_enter")
int aopc_syscall(struct aopc_tp *ctx)
{
	u32 zero = 0;
	u32 cpu;
	u64 *count;
	u64 seq;
	u32 idx;
	struct aopc_cfg *conf;
	struct aopc_rec *r;
	u64 uid_gid, pt;
	u32 uid, tgid, tid;
	int slot;

	conf = bpf_map_lookup_elem(&cfg, &zero);
	if (!conf)
		return 0;

	uid_gid = bpf_get_current_uid_gid();
	uid = (u32)(uid_gid >> 32);
	if (conf->uid && uid != (u32)conf->uid)
		return 0;

	pt = bpf_get_current_pid_tgid();
	tgid = (u32)(pt >> 32);
	tid = (u32)pt;
	if (conf->tgid && tgid != (u32)conf->tgid)
		return 0;

	/*
	 * The counter is ONE slot, shared by every cpu, and the bump is
	 * atomic.  It used to be keyed by the cpu -- which was wrong: the
	 * map holds a single entry, so every syscall that ran on any cpu
	 * but the first one found no slot and dropped the record.  The
	 * game's threads run wherever they run, and that is exactly what
	 * the measurement missed.
	 */
	cpu = bpf_get_smp_processor_id();
	count = bpf_map_lookup_elem(&ctr, &zero);
	if (!count)
		return 0;

	/*
	 * The sequence number starts at ONE, and zero is the marker for
	 * "no record here": the reader skips a slot whose sequence is
	 * zero, so a counter that started at zero would lose the first
	 * record after every reset.
	 */
	seq = __sync_fetch_and_add(count, 1) + 1;
	idx = (u32)((seq - 1) % AOPC_SLOTS);

	r = bpf_map_lookup_elem(&slots, &idx);
	if (!r)
		return 0;

	r->seq = seq;
	r->nr = (u32)ctx->id;
	r->ip = 0;		/* a raw tracepoint does not carry it */
	r->uid = uid;
	r->tgid = tgid;
	r->tid = tid;
	r->cpu = cpu;
	r->args[0] = ctx->args[0];
	r->args[1] = ctx->args[1];
	r->args[2] = ctx->args[2];
	r->args[3] = ctx->args[3];
	r->args[4] = ctx->args[4];
	r->args[5] = ctx->args[5];
	r->path[0] = '\0';
	bpf_get_current_comm(r->comm, sizeof(r->comm));

	slot = aopc_path_arg(r->nr);
	if (slot == 0)
		bpf_probe_read_user_str(r->path, sizeof(r->path),
					(const void *)r->args[0]);
	else if (slot == 1)
		bpf_probe_read_user_str(r->path, sizeof(r->path),
					(const void *)r->args[1]);

	return 0;
}

char _license[] SEC("license") = "GPL";
