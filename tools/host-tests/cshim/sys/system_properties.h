/*
 * A stand-in for bionic's <sys/system_properties.h>, for the host build.
 *
 * The identity reader is bionic's own file, and it is compiled for the host
 * so its parser can be driven by a fixture (see identity_parser_test.c).
 * The host has no <sys/system_properties.h>, so the limits, the prop_info
 * type and the C11 atomic names are written down here.
 *
 * The atomic type is a plain integer wrapper, and so are the atomic
 * functions: the host's glibc does not offer C11's atomics in C++, and the
 * files under test are written against C11.  The test is single threaded, so
 * the atomicity is not what is under test.
 */
#ifndef AOPC_SHIM_SYSTEM_PROPERTIES_H
#define AOPC_SHIM_SYSTEM_PROPERTIES_H

#include <stdint.h>

#if defined(__cplusplus)

struct atomic_uint_least32_t {
    uint_least32_t v;
    atomic_uint_least32_t() : v(0) {}
    atomic_uint_least32_t(uint_least32_t x) : v(x) {}
    operator uint_least32_t() const { return v; }
    atomic_uint_least32_t& operator=(uint_least32_t x) { v = x; return *this; }
};

enum memory_order {
    memory_order_relaxed,
    memory_order_acquire,
    memory_order_release,
    memory_order_seq_cst,
};

inline uint_least32_t atomic_load_explicit(const atomic_uint_least32_t* s, memory_order mo) {
    (void)mo;
    return s->v;
}

inline void atomic_store_explicit(atomic_uint_least32_t* s, uint_least32_t v, memory_order mo) {
    (void)mo;
    s->v = v;
}

#else
#include <stdatomic.h>
#endif

#define PROP_VALUE_MAX 92
#define PROP_NAME_MAX 32

typedef struct prop_info prop_info;

#endif /* AOPC_SHIM_SYSTEM_PROPERTIES_H */
