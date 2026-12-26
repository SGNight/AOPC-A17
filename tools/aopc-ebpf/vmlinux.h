/* SPDX-License-Identifier: GPL-2.0 */
/*
 * vmlinux.h -- the sliver of the kernel's type information this tracer
 * needs, declared by hand so the tracer does not depend on a generated
 * vmlinux.h (and on libbpf's headers being installed on the host).
 *
 * The layout below is the port's OWN: it was read out of the kernel's BTF
 * on the port with
 *
 *     bpftool btf dump file /sys/kernel/btf/vmlinux format c
 *
 * and it matches the kernel's arch/x86/include/asm/ptrace.h (21 fields,
 * 168 bytes).  preserve_access_index is what makes the accesses
 * CO-RE relocatable: libbpf (bpftool) rewrites the field offsets at load
 * time against the running kernel's BTF, so a kernel that moves a field
 * does not break the tracer.
 */
#ifndef AOPC_VMLINUX_H
#define AOPC_VMLINUX_H

typedef unsigned char		u8;
typedef unsigned short		u16;
typedef unsigned int		u32;
typedef unsigned long long	u64;

struct pt_regs {
	unsigned long r15;
	unsigned long r14;
	unsigned long r13;
	unsigned long r12;
	unsigned long bp;
	unsigned long bx;
	unsigned long r11;
	unsigned long r10;
	unsigned long r9;
	unsigned long r8;
	unsigned long ax;
	unsigned long cx;
	unsigned long dx;
	unsigned long si;
	unsigned long di;
	unsigned long orig_ax;
	unsigned long ip;
	union {
		u16 cs;
		u64 csx;
	};
	unsigned long flags;
	unsigned long sp;
	unsigned long ss;
} __attribute__((preserve_access_index));

#endif /* AOPC_VMLINUX_H */
