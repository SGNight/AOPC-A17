/* SPDX-License-Identifier: GPL-2.0 */
/*
 * bpf_min.h -- the sliver of libbpf this tracer needs, without libbpf.
 *
 * The host has no libbpf (no headers, no static library), and the port
 * does not need one either: the BPF OBJECT is loaded by bpftool, which
 * brings its own libbpf.  What the host needs is only the handful of
 * helper declarations and the map-definition macros, and those are here.
 *
 * The helper numbers are the kernel's own (include/uapi/linux/bpf.h).
 */
#ifndef AOPC_BPF_MIN_H
#define AOPC_BPF_MIN_H

#include "vmlinux.h"

#define SEC(name)	__attribute__((section(name), used))

#define __uint(name, val)	int (*name)[val]
#define __type(name, val)	typeof(val) *name
#define __array(name, val)	typeof(val) *name[]

typedef long long		s64;

#ifndef __always_inline
#define __always_inline	inline __attribute__((always_inline))
#endif

/* bpf_map_lookup_elem */
static void *(*bpf_map_lookup_elem)(void *map, const void *key) = (void *)1;
/* bpf_get_smp_processor_id */
static u32 (*bpf_get_smp_processor_id)(void) = (void *)8;
/* bpf_get_current_pid_tgid */
static u64 (*bpf_get_current_pid_tgid)(void) = (void *)14;
/* bpf_get_current_comm */
static long (*bpf_get_current_comm)(void *buf, u32 size) = (void *)16;
/* bpf_get_current_uid_gid */
static u64 (*bpf_get_current_uid_gid)(void) = (void *)15;
/* bpf_probe_read_user_str */
static long (*bpf_probe_read_user_str)(void *dst, u32 size, const void *unsafe_ptr) = (void *)114;
/* bpf_probe_read_kernel */
static long (*bpf_probe_read_kernel)(void *dst, u32 size, const void *unsafe_ptr) = (void *)113;

#endif /* AOPC_BPF_MIN_H */
