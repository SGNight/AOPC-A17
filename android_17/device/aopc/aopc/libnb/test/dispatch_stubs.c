/* dispatch_stubs.c -- the host stand-ins for the translator's syscall bodies.
 *
 * WHY THEY EXIST
 *
 * The patch sources (src/patches/<build>/) name the shim's own
 * dispatchers as the targets of the trampolines it writes into the
 * translator.  Those dispatchers are ASSEMBLY (src/nb_dispatch.S) and they
 * are built for the device.
 *
 * The host regression test compiles the patch table -- it has to, because
 * the table is what the engine reads -- so the linker needs those four
 * symbols.  It had none, and the test did not build:
 *
 *   undefined reference to `nb_dispatch2'
 *   undefined reference to `nb_dispatch3'
 *   undefined reference to `nb_dispatch4'
 *
 * So the only guard this repository has was not running at all.  These
 * stubs make it link again.
 *
 * They are never called: the test exercises the patch engine, which only
 * writes bytes into a module it loads itself.  The bodies here are empty
 * on purpose -- a stub that did something would be a second thing to keep
 * true.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

void nb_dispatch2(void) {}
void nb_dispatch3(void) {}
void nb_dispatch4(void) {}
void nb_dispatch6(void) {}
