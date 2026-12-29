/*
 * The guest-call interception: the contract between the shim and whoever
 * wants to answer the guest's syscalls.
 *
 * The shim owns the translator's syscall dispatcher (src/nb_dispatch.S) and
 * calls the two hooks below around every syscall the translator makes --
 * the guest's and the translator's own.
 *
 * The POLICY is not here: the module (tools/aopc-spoof) knows the app's
 * profile, the properties it has to answer and the paths the guest must
 * not see, and it MAY register its filter when it arms an app.  Nothing in
 * the port registers one today, so what every process actually gets is the
 * shim's OWN policy (src/nb_guest.cpp): the companion is hidden from the
 * guest, and the maps the guest reads are the phone's.  A module that
 * wants to take that over registers its filter and its after-hook.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#ifndef LIBNB_NB_GUEST_H_
#define LIBNB_NB_GUEST_H_

/* The filter runs BEFORE the syscall.
 *
 *   -1    not handled: make the syscall plainly
 *   < -1  a NEGATED ERRNO: refuse the call, and the caller sees that errno
 *   >= 0  the value the guest gets, and the syscall is NOT made
 *
 * There is no special value for a refusal.  The one value that is not an
 * errno is -1, and -1 is the one that means "make the syscall plainly" --
 * so a refusal is said in the way the guest's libc understands it, and the
 * two sides of this contract do not have to agree on a magic number.
 */
typedef long (*nb_guest_filter_fn)(long nr, long a1, long a2, long a3, long a4, long retaddr);

/* The after-hook runs AFTER the syscall and may change its result.
 *
 * It is where the maps rewrite lives: the content has to be rewritten in
 * the translator's own buffer, after the kernel filled it, because the
 * kernel's seq_file hands out whole records and the translator's parser
 * depends on the line boundaries.
 */
typedef long (*nb_guest_after_fn)(long nr, long a1, long a2, long a3, long retaddr, long result);

#ifdef __cplusplus
extern "C" {
#endif

/* The slots the dispatcher calls through.  They are never NULL: the default
 * filter says "not handled" and the default after-hook returns the result
 * unchanged, so a process with no hook registered makes the syscall plainly.
 */
extern nb_guest_filter_fn nb_guest_filter_slot;
extern nb_guest_after_fn nb_guest_after_slot;

/* Register the hooks.  The module calls this in the app's own process when
 * it arms the app.  It is exported: the shim's symbols are hidden by
 * default (-fvisibility=hidden), and the module looks this one up by name.
 */
__attribute__((visibility("default")))
void nb_register_guest_hooks(nb_guest_filter_fn filter, nb_guest_after_fn after);

#ifdef __cplusplus
}
#endif

#endif  // LIBNB_NB_GUEST_H_
