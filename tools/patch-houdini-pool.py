#!/usr/bin/env python3
"""Patch libhoudini.so (the x86_64 donor blob) to fix the game startup.

Two INDEPENDENT problems are addressed, and only together do they give a
game that loads on the first try and stays alive.

1. The pool-B workspace deadlock  (--pool-b N)
------------------------------------------------
Houdini translates ARM64 guest code to x86-64 on the fly.  Each translation
runs in a *workspace* of 154672 bytes taken from a free-list bitmap.  The
donor blob sizes both pools at ONE:

    0x87AED8  pool A count  -> 1   (pool-A worker threads and their workspaces)
    0x87AEDC  pool B count  -> 1   (the workspace the guest thread executes in)

Pool B's single bit is the whole bottleneck: the workspace is held for the
whole life of the guest thread and returned only at thread exit, so a second
guest thread spins forever in the raw sched_yield loop at 0x291C25 and the
game freezes with every core at 100 %.

The pool B count is *hard-coded* in the blob (`movl $1, 0x87AEDC`), so it
cannot be changed by configuration.  This tool patches it at both writers
(0x291351 the reset path, 0x2917C6 the gate function).

The release path recomputes the workspace index with the modular inverse of
0x25C30/16, which is exact for any pool size (verified: 9667 * 0xC179F2EB
== 1 mod 2^32), so releasing a workspace out of a pool of N works unchanged.
The free bitmap is a single u32, so the pool size is limited to 31.

2. The translation-mode switch  (--mode-pin 1)
------------------------------------------------
libhoudini decides per translation request whether to translate INLINE or to
hand the request to the shared "contexts ring", with one global counter:

    0x445d0b  cmp dword [0x67466c], 2
    0x445d12  jae 0x4466de        ; -> the ring consumer, 0x291a70

The counter starts at 1 and is raised to 2 by six sites inside the
obfuscated translator (0x27ed37 0x27f70e 0x27fc00 0x2bc7a2 0x2bcc0e
0x2bcf32, each "lea rax,[0x67466c]; mov dword [rax],2").

The ring only exists AFTER the pool initialiser 0x291550 has run, and the
initialiser is only reached from the dispatcher 0x472E10, which only runs on
the 8th translation request of a context (cmp ecx,8 at 0x4464CE).  If the
counter reaches 2 first, the guest thread takes the ring path, the ring does
not exist, and the process spins in the ring-empty wait at 0x291B42
forever: the game NEVER DRAWS.

--mode-pin 1 rewrites the immediate of those six stores so the counter
stays at 1, which is what the unmodified donor does on this port.  Proof
that the counter is the cause: forcing the counter to 2 at runtime in the
UNMODIFIED donor (tools/frida/houdini-mode-pin.js) reproduces the failure
exactly, and a donor + --mode-pin blob loads the game on the first try.

WHAT NOT TO DO
--------------
--divisor-fix   replaces the ring-capacity divisor with the constant 4 to
                dodge a SIGFPE.  It changes the control flow of the ring
                consumer, the counter is then raised before the initialiser
                has run, and the app never draws.  Not needed once the mode
                counter is pinned: with mode == 1 the ring consumer is not
                entered before the initialiser has run.
--wait-init     calls the initialiser from the ring-empty wait.  The
                initialiser takes a global mutex and then blocks until every
                pool-A workspace has been claimed by a guest thread, so
                calling it from the ring consumer self-deadlocks.  The app
                then spins at 100 % CPU and never draws.
--init-threshold  lowers the dispatcher's "run on the 8th request" gate.
                It changes the dispatch decision (the return value selects
                the inline or the ring path) and hangs the game on the
                splash.

Inside this blob, always use RIP-relative addressing for globals, never
absolute: libhoudini.so is a PIE with a single non-zero load bias and every
global of the donor is reached with a RIP-relative displacement.

    python3 tools/patch-houdini-pool.py --in donor.so --out patched.so \
        --pool-b 16 --mode-pin 1

The script refuses to write anything unless every site still holds the
exact expected bytes, so a re-run over an already-patched blob fails loudly
instead of silently doing nothing.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys

# (vaddr, expected bytes, replacement bytes, description)
# .text lives in LOAD0 where vaddr == file offset (checked by the caller).
SITES = {
    'pool_b_reset': (0x291351, bytes.fromhex('c7 05 81 9b 5e 00 01 00 00 00'),
                     bytes.fromhex('c7 05 81 9b 5e 00 04 00 00 00')),
    'pool_b_init': (0x2917c6, bytes.fromhex('c7 05 0c 97 5e 00 01 00 00 00'),
                    bytes.fromhex('c7 05 0c 97 5e 00 04 00 00 00')),
    'pool_a_src': (0x291794, bytes.fromhex('8b 89 78 05 00 00'),
                   bytes.fromhex('b9 04 00 00 00 90')),
    # The ring divisor.  The ring capacity word (0x87AF2C) is written by the
    # pool initialiser, but the ring consumer can run before that, so the
    # divisor is 0 -> SIGFPE (FPE_INTDIV at 0x291AC0).  With --init-stub the
    # load is replaced by a call to a stub that initialises the pool if needed
    # and then returns the constant capacity; without it the load is replaced
    # by the constant directly.
    'divisor_a': (0x291aba, bytes.fromhex('8b 35 6c 94 5e 00'),
                  bytes.fromhex('be 04 00 00 00 90')),
    'divisor_b': (0x291b6a, bytes.fromhex('8b 35 bc 93 5e 00'),
                  bytes.fromhex('be 04 00 00 00 90')),
    # The pool initialiser is reached from the translation dispatcher
    # (0x472E10, called at 0x4464D9) only once the per-context counter at
    # ctx+0x794 reaches 8, but the ring consumer is reached as soon as the
    # guest needs a translated block.  Lowering the threshold makes the
    # dispatcher run on every request, which changes the dispatch decision
    # (its return value selects the inline or the ring path) and hangs the
    # game on the King splash.  It is therefore OFF by default and must not
    # be combined with --init-stub.
    'init_threshold': (0x4464ce, bytes.fromhex('83 f9 08'),
                       bytes.fromhex('83 f9 01')),
    # The ring-path test.  "cmp dword [0x67466c], 2" with a sign-extended
    # byte immediate; "jae" is therefore taken when the mode counter is
    # >= 2.  Comparing against -1 (0xff) makes the ring path unreachable,
    # which is what the unmodified donor does on this port (its counter
    # never leaves 1).  One byte, and it also covers the INDIRECT writer at
    # 0x27dd3e that saves the counter's address in a struct field and
    # stores through it -- a per-site patch cannot reach that one.
    'ring_path_test': (0x445d11, bytes.fromhex('02'), bytes.fromhex('ff')),
}

# The translation-mode counter (0x67466C) is raised to 2 by six sites inside
# the obfuscated translator (they all are "lea rax,[0x67466C]; mov dword
# [rax],2" followed by a computed jump).  The counter decides whether a
# translation request is served inline or through the shared contexts ring:
#
#   0x445d0b  cmp dword [0x67466c], 2
#   0x445d12  jae 0x4466de        ; -> ring consumer 0x291a70
#
# The ring only exists after the pool initialiser 0x291550 has run, and the
# initialiser is only reached from the dispatcher 0x472e10, which needs the
# per-context counter at ctx+0x794 to reach 8 (0x4464ce).  So if the counter
# reaches 2 first, the guest thread takes the ring path, the ring does not
# exist yet, and the process spins in the ring-empty wait at 0x291b42
# forever: the game never draws a first frame.
#
# The store instruction is "c7 00 02 00 00 00" at each of these addresses.
MODE_STORES = (0x27ed37, 0x27f70e, 0x27fc00, 0x2bc7a2, 0x2bcc0e, 0x2bcf32)

# --- the guarded-init stub -------------------------------------------------
#
# The ring consumer (0x291A70) needs the pools to exist before it can take a
# pool-B workspace, but the pool initialiser (0x291550) only runs from the
# dispatcher, which is reached every 8th request.  The two waits inside the
# ring consumer therefore deadlock against the initialiser:
#
#   * the ring-empty wait (0x291B42) spins on the contexts ring, which the
#     initialiser creates;
#   * the pool-B wait (0x291C20) spins on the pool-B bitmap, which the
#     initialiser fills.
#
# Calling the initialiser from inside the wait fixes the deadlock but is a
# trap: 0x291550 takes a global mutex, so calling it on every wait iteration
# serialises the whole translator and the game hangs on the splash.  The
# stub below calls it exactly once, guarded by the "pools initialised" flag
# at 0x87AED4, and is reached through the divisor load, which the ring
# consumer executes on every loop iteration.
#
# The stub lives in the padding between the two LOAD segments.  The padding
# is zero-filled in the file and is not part of any segment, so LOAD0's
# p_filesz/p_memsz are grown to cover it -- the new bytes stay inside the
# page LOAD0 already maps, so no new mapping and no alignment change.
#
#   stub:
#       cmp byte [0x87AED4], 0   ; pools initialised?
#       jne .done
#       call 0x291550            ; initialise the pools (once)
#   .done:
#       mov esi, 4               ; the ring capacity
#       ret
STUB_VADDR = 0x63e8d8
STUB_SIZE = 27
LOAD0_FILESZ = 0x63e8d8
LOAD0_NEW_FILESZ = 0x63f000        # still inside LOAD0's last mapped page
PHDR_OFF = 64                      # e_phoff
PHDR_ENTSZ = 56                    # Elf64_Phdr
PHDR_FILESZ_OFF = 32               # p_filesz inside Elf64_Phdr
PHDR_MEMSZ_OFF = 40                # p_memsz inside Elf64_Phdr
INIT_FN = 0x291550
RING_CAPACITY = 4
INITED_FLAG = 0x87aed4             # "the pools are initialised" byte
# the dispatcher's own call to the initialiser: 0x472E41 "call 0x291550".
# It is replaced by a call to the stub, which runs the initialiser at most
# once per process.
DISPATCHER_INIT = 0x472e41
DISPATCHER_INIT_ORIG = bytes.fromhex('e8 0a e7 e1 ff')   # call 0x291550

# --- finding the sites in a donor that is not the one we analysed ----------
#
# Every address above belongs to ONE Intel build. When Intel ships another
# one, all of them move, and a patcher that only knows these addresses
# refuses to patch the new blob. That is safe, but it means the port has to
# be re-analysed for every release -- and a release that only moves the code
# around does not deserve that.
#
# So the sites are found SEMANTICALLY, from the shape of the instruction and
# from the data flow around it, never from an address. Each rule below was
# checked against the donor and is unique on it:
#
#   * the translation-mode counter is the dword that six sites raise to 2.
#     Every one of them is "lea rax,[rip+disp]; mov dword [rax],2", so the
#     counter's address falls out of the displacement: on the donor the six
#     stores resolve to 0x674672 and the counter itself is 0x67466C.
#   * the mode test is the "cmp dword [rip+disp], 2" that reads THAT counter.
#     There are four "cmp dword [rip+disp], 2" in the blob and only one of
#     them reads the counter.
#   * the pool-B workspace count is the dword that TWO sites write with
#     "movl $1, disp(%rip)". Every other dword in the blob that is written
#     that way is written by one site or by four or more (the ring slots),
#     so "written by exactly two sites" picks the pool-B count out.
#
# The rules are used only when the blob does not match a known donor; a
# donor that is in the registry is patched with its recorded addresses.
#
# If a rule cannot prove its site on a new blob, the tool refuses to patch
# and prints what it saw. Adding the new blob to the registry (one JSON
# entry) is then the fix, and the registry keeps the provenance of every
# donor that was ever shipped.
#
# .text lives in the first LOAD segment, whose p_offset and p_vaddr are both
# 0, so a file offset IS the virtual address. check_text_mapping() proves it
# for the blob at hand instead of trusting it.

POOL_B_WRITER_PATTERN = re.compile(b'\xc7\x05(....)\x01\x00\x00\x00', re.S)
MODE_STORE_PATTERN = re.compile(b'\x48\x8d\x05(....)\xc7\x00\x02\x00\x00\x00', re.S)
MODE_TEST_PATTERN = re.compile(b'\x83\x3d(....)\x02', re.S)
CMP_BYTE_FLAG_PATTERN = re.compile(b'\x80\x3d(....)\x00', re.S)


def check_text_mapping(data):
    """Prove that file offset == vaddr for the first LOAD segment.

    Every site below is addressed by its file offset and then used as a
    virtual address, which is only the same thing because the first LOAD
    segment starts at 0 in both. A donor with a different layout would make
    every patch land in the wrong place, so this is checked, not assumed.
    """
    if len(data) < PHDR_OFF + PHDR_ENTSZ:
        die('input is too small to be an ELF64 object')
    p_type = int.from_bytes(data[PHDR_OFF:PHDR_OFF + 4], 'little')
    p_offset = int.from_bytes(data[PHDR_OFF + 8:PHDR_OFF + 16], 'little')
    p_vaddr = int.from_bytes(data[PHDR_OFF + 16:PHDR_OFF + 24], 'little')
    p_filesz = int.from_bytes(data[PHDR_OFF + PHDR_FILESZ_OFF:PHDR_OFF + PHDR_FILESZ_OFF + 8], 'little')
    if p_type != 1:                       # PT_LOAD
        die(f'the first program header is not PT_LOAD (type {p_type}) -- '
            'this is not the layout the site addresses below assume')
    if p_offset != 0 or p_vaddr != 0:
        die(f'first LOAD segment is at offset 0x{p_offset:x} / vaddr 0x{p_vaddr:x}, '
            'expected 0/0 -- the site addresses below are file offsets and '
            'would land in the wrong place')
    return p_filesz


def find_mode_counter(data):
    """(counter address, [addresses of the stores that raise it]).

    The counter is the dword the six translator sites write with
    "mov dword [rax], 2", each preceded by "lea rax,[rip+disp]".
    """
    stores = []
    targets = set()
    for m in MODE_STORE_PATTERN.finditer(data):
        disp = int.from_bytes(m.group(1), 'little', signed=True)
        lea_next = m.start() + 7              # the instruction after the lea
        mov_next = m.start() + 7 + 6          # the instruction after the mov
        target = mov_next + disp              # the counter, as the mov sees it
        stores.append((m.start() + 7, target))
        targets.add(target)
    if not stores:
        die('no "lea rax,[rip+d]; mov dword [rax],2" found: this donor does '
            'not have the shape the mode-pin patch was written for')
    if len(targets) != 1:
        die(f'the mode stores write {len(targets)} different addresses '
            f'({", ".join(hex(t) for t in sorted(targets))}) -- they are not '
            'all writing one counter, refusing to patch')
    # the lea points at the counter, the mov writes it: the counter is the
    # address the lea loads, which is the same word the mov stores into.
    counter = targets.pop()
    # the mov writes [rax], and rax holds the lea result, so the counter is
    # exactly what the lea computed.
    counter = stores[0][1]
    # the mov's operand is [rax] and the lea target is the counter itself;
    # the displacement in the lea is relative to the instruction AFTER the
    # mov, because the lea is 7 bytes and the mov 6.
    first_lea = MODE_STORE_PATTERN.search(data)
    disp = int.from_bytes(first_lea.group(1), 'little', signed=True)
    counter = first_lea.start() + 7 + disp
    return counter, [addr for addr, _ in stores]


def find_mode_test(data, counter):
    """The address of the immediate in "cmp dword [rip+d], 2" that reads the counter."""
    hits = []
    for m in MODE_TEST_PATTERN.finditer(data):
        disp = int.from_bytes(m.group(1), 'little', signed=True)
        target = m.start() + 7 + disp          # the instruction is 7 bytes
        if target == counter:
            hits.append(m.start() + 6)         # the immediate is the last byte
    if len(hits) != 1:
        die(f'{len(hits)} "cmp dword [rip+d], 2" instructions read the mode '
            f'counter at 0x{counter:x} (expected exactly one) -- refusing to patch')
    return hits[0]


def find_pool_b(data):
    """(address of the pool-B count dword, [addresses of the sites that write it]).

    The pool-B workspace count is the dword that exactly TWO sites write with
    "movl $1, disp(%rip)". On the donor that is 0x87AEDC, written from
    0x291351 (the reset path) and 0x2917C6 (the gate function).

    Four dwords in the donor are written by exactly two such sites, so the
    count needs one more constraint. The pool-B count sits directly above the
    "the pools are initialised" flag (donor: 0x87AED4, eight bytes lower),
    and that flag is the only thing in the blob that is read by a
    "cmp byte [rip+d], 0". Of the four candidates only the pool-B count has
    such a flag below it, which picks it out.
    """
    groups = {}
    for m in POOL_B_WRITER_PATTERN.finditer(data):
        disp = int.from_bytes(m.group(1), 'little', signed=True)
        target = m.start() + 10 + disp         # the instruction is 10 bytes
        groups.setdefault(target, []).append(m.start())
    pairs = [(t, sorted(v)) for t, v in groups.items() if len(v) == 2]
    if not pairs:
        die('no dword is written by exactly two "movl $1" sites -- the '
            'donor does not have the shape the pool-B patch was written for')
    if len(pairs) > 1:
        flags = set()
        for m in CMP_BYTE_FLAG_PATTERN.finditer(data):
            disp = int.from_bytes(m.group(1), 'little', signed=True)
            flags.add(m.start() + 7 + disp)    # the instruction is 7 bytes
        with_flag = [(t, v) for t, v in pairs if (t - 8) in flags]
        if len(with_flag) != 1:
            die(f'{len(pairs)} dwords are written by exactly two "movl $1" '
                f'sites ({", ".join(hex(t) for t, _ in pairs)}) and '
                f'{len(with_flag)} of them have the "pools initialised" flag '
                'below them -- the pool-B count is not identifiable, refusing '
                'to patch')
        pairs = with_flag
    return pairs[0]


def locate_sites(data, donor_sha, registry):
    """Resolve every patch site, by registry or by the semantic rules.

    Returns a dict with the addresses the patcher needs. Raises on anything
    it cannot prove.
    """
    known = (registry or {}).get(donor_sha)
    if known:
        print(f'donor {donor_sha[:12]}... is known: {known.get("description", "")}')
        sites = dict(known['sites'])
        sites['mode_stores'] = list(known['mode_stores'])
        return sites

    print(f'donor {donor_sha[:12]}... is not in the registry: '
          'locating the sites by their instruction shape')
    counter, stores = find_mode_counter(data)
    test = find_mode_test(data, counter)
    pool_addr, pool_sites = find_pool_b(data)
    print(f'  mode counter   0x{counter:x}, {len(stores)} stores')
    print(f'  mode test      0x{test:x} (the immediate)')
    print(f'  pool-B count   0x{pool_addr:x}, written from '
          + ', '.join(f'0x{s:x}' for s in pool_sites))
    return {
        'pool_b_reset': pool_sites[0],
        'pool_b_init': pool_sites[1],
        'ring_path_test': test,
        'mode_stores': stores,
        'mode_counter': counter,
        'pool_b_addr': pool_addr,
    }


def load_registry(path):
    if not path:
        return {}
    if not os.path.exists(path):
        return {}
    with open(path) as f:
        return json.load(f)

# --- the ring-empty wait block ----------------------------------------------
#
# 14 bytes at 0x291B42 in the donor:
#
#   291b42  eb 0c              jmp 0x291b50      ; no-yield entry
#   291b44  bf 18 00 00 00     mov $0x18,%edi
#   291b49  e8 02 00 09 00     call 0x321b50     ; sched_yield
#   291b4e  66 90              xchg %ax,%ax
#
# It becomes:
#
#   291b42  e8 <rel32>         call stub         ; init the pools once
#   291b47  b8 18 00 00 00     mov $0x18,%eax
#   291b4c  0f 05              syscall           ; sched_yield
#   291b4e  90 90              nop nop
#
# The two branches that enter the wait block have to be re-pointed at the new
# entry (0x291B42 instead of 0x291B44), otherwise the retry loop's "still
# empty" branch would skip the stub.
WAIT_BLOCK = 0x291b42
WAIT_LEN = 14
WAIT_ORIG = bytes.fromhex('eb 0c bf 18 00 00 00 e8 02 00 09 00 66 90')
WAIT_JUMPS = [
    # (vaddr, expected bytes, new branch target)
    (0x291b7e, bytes.fromhex('74 c4'), 0x291b42),
    (0x291be5, bytes.fromhex('0f 84 59 ff ff ff'), 0x291b42),
]


def build_stub():
    """The guarded-init stub: 27 bytes.

        cmp byte [rip+disp32], 0   ; are the pools initialised?
        jne .done
        push rbx
        mov rbx, rsp
        and rsp, -16             ; align: the caller's alignment is unknown
        call 0x291550            ; initialise them (once per process)
        mov rsp, rbx
        pop rbx
    .done:
        ret

    The alignment handling is deliberate.  The stub adds one more `call` to the
    chain, so the initialiser would be entered with the stack misaligned by 8
    unless the stub compensates.  A fixed `sub rsp,8` only works if the
    caller's call site is known to be 16-byte aligned; this stub aligns the
    stack itself, so it is correct from any call site.  `and rsp,-16` only
    ever lowers rsp (the stack grows down), so it cannot clobber the saved
    rbx or the return address; rsp is restored from rbx afterwards.

    ADDRESSING -- this is the one thing that must not be got wrong.

    libhoudini.so is a PIE: every segment is mapped at `bias + p_vaddr` with a
    single, non-zero bias.  The donor therefore reaches its globals with
    RIP-relative addressing, e.g. at 0x29155f

        80 3d 6e 99 5e 00    cmp byte [rip+0x5e996e], 0   ; -> 0x87AED4

    The displacement is relative to the address of the *next* instruction, so
    it survives the load bias.  The genuinely absolute encoding is the SIB
    form `80 3c 25 <disp32>` (mod=00, rm=100, SIB base=101) -- and an
    absolute address is WRONG here: 0x87AED4 as a plain address is not where
    the flag lives at runtime, it is an unmapped page, and reading it kills
    the process with SIGSEGV.

    That is exactly what the first version of this stub did, and it is why
    the vX blob crash-looped with SIGSEGV while the historical v2 (a bare
    `call`, with no data reference at all) did not crash.  The stub lives in
    the same image as the global, so a RIP-relative displacement is both
    correct and bias-independent.
    """
    out = bytearray()
    # cmp byte [rip+disp32], 0 -- 7 bytes, disp relative to the next insn
    disp = INITED_FLAG - (STUB_VADDR + 7)
    out += b'\x80\x3d' + disp.to_bytes(4, 'little', signed=True) + b'\x00'
    # the guarded body is 17 bytes: push(1)+mov(3)+and(4)+call(5)+mov(3)+pop(1)
    out += b'\x75' + (17).to_bytes(1, 'little')             # jne .done
    out += bytes.fromhex('53')                            # push rbx
    out += bytes.fromhex('48 89 e3')                      # mov rbx, rsp
    out += bytes.fromhex('48 83 e4 f0')                   # and rsp, -16
    call = b'\xe8' + (INIT_FN - (STUB_VADDR + len(out) + 5)).to_bytes(4, 'little', signed=True)
    out += call                                           # call 0x291550
    out += bytes.fromhex('48 89 dc')                      # mov rsp, rbx
    out += bytes.fromhex('5b')                            # pop rbx
    out += b'\xc3'                                        # ret
    assert len(out) == STUB_SIZE, len(out)
    return bytes(out)


def build_wait_block():
    """The 14-byte replacement for the ring consumer's ring-empty wait.

        call stub              ; make sure the pools exist (once, guarded)
        mov  eax, 24           ; sched_yield
        syscall
        nop nop

    `syscall` with rax=24 is sched_yield, which is what the call to 0x321b50
    did (321b50 is a thunk to a raw syscall wrapper).  It is used inline
    because the call form does not fit: the block ends exactly where the
    retry loop starts.
    """
    rel = STUB_VADDR - (WAIT_BLOCK + 5)
    out = b'\xe8' + rel.to_bytes(4, 'little', signed=True)
    out += b'\xb8' + (24).to_bytes(4, 'little')            # mov eax, 24
    out += b'\x0f\x05'                                     # syscall
    out += b'\x90\x90'                                     # nop nop
    assert len(out) == WAIT_LEN, len(out)
    return out



def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--in', dest='src', help='donor libhoudini.so')
    ap.add_argument('--out', dest='dst', help='patched output')
    ap.add_argument('--pool-b', type=int, default=4,
                    help='pool B workspace count (1 = donor, default 4)')
    ap.add_argument('--pool-a', type=int, default=None,
                    help='pool A worker/workspace count (donor: 1)')
    ap.add_argument('--divisor-fix', action='store_true',
                    help='replace the ring-capacity divisor with the constant 4')
    ap.add_argument('--wait-init', dest='wait_init',
                    action='store_true',
                    help='make the ring consumer\'s ring-empty wait call a '
                         'guarded-init stub: the pools then come up before the '
                         'ring consumer can need them, and the initialiser runs '
                         'at most ONCE per process')
    ap.add_argument('--dispatcher-stub', dest='dispatcher_stub',
                    action='store_true',
                    help='also make the translation dispatcher (0x472E10) call '
                         'the stub instead of the initialiser directly, so the '
                         'initialiser stays cheap however often the dispatcher runs')
    ap.add_argument('--init-threshold', dest='init_threshold',
                    action='store_true', default=False,
                    help='lower the dispatcher\'s "run on the 8th request" '
                         'threshold to 1, so the pools come up on the first '
                         'request (OFF by default)')
    ap.add_argument('--no-ring-path', dest='no_ring_path',
                    action='store_true',
                    help='make the shared-ring translation path unreachable '
                         '(the mode test at 0x445d0b compares against -1 '
                         'instead of 2).  One byte; this is what the donor '
                         'does on this port and it also covers the indirect '
                         'writer of the mode counter.')
    ap.add_argument('--mode-pin', dest='mode_pin', type=int, default=None,
                    metavar='N',
                    help='force the translation-mode counter (0x67466C) to N '
                         'instead of 2 at the six translator sites that raise '
                         'it.  N=1 keeps the inline translation path, which '
                         'is what the donor does on this port.')
    ap.add_argument('--registry', dest='registry',
                    default=os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                         'houdini-donors.json'),
                    help='donor registry: known donor sha256 -> site table. '
                         'A donor that is not in it is patched with the '
                         'semantic locators instead.')
    ap.add_argument('--manifest', dest='manifest', default=None,
                    help='write a JSON manifest of the patch: the donor and '
                         'patched digests, the options and the bytes that '
                         'changed. tools/houdini-swap.sh reads it to verify '
                         'what the device actually has mapped.')
    ap.add_argument('--verify', dest='verify', default=None,
                    help='do not patch: check that the given file carries the '
                         'patched bytes recorded in the manifest and exit')
    args = ap.parse_args()

    if not (1 <= args.pool_b <= 31):
        die(f'--pool-b must be 1..31 (the free bitmap is one u32)')
    if args.pool_a is not None and not (1 <= args.pool_a <= 31):
        die(f'--pool-a must be 1..31')
    if args.init_threshold and not args.dispatcher_stub:
        die('--init-threshold alone calls the initialiser on every request, '
            'and the initialiser takes a global mutex -- that is what hangs '
            'the game on the splash. Use --dispatcher-stub instead.')

    registry = load_registry(args.registry)

    if args.verify:
        return verify_blob(args.verify, args.manifest)

    if not args.src or not args.dst:
        die('--in and --out are required unless --verify is used')

    data = bytearray(open(args.src, 'rb').read())
    before = sha256(args.src)
    text_size = check_text_mapping(data)

    # Where the sites are: from the registry when this donor is known, from
    # the instruction shapes when it is not.
    sites = locate_sites(data, before, registry)

    edits = []

    if args.pool_b != 1:
        for key in ('pool_b_reset', 'pool_b_init'):
            va = sites[key]
            old = bytes(data[va:va + 10])
            if old[:2] != b'\xc7\x05' or old[6:] != b'\x01\x00\x00\x00':
                die(f'{key} at 0x{va:x}: expected "movl $1, disp(%rip)", found '
                    f'{old.hex(" ")} -- the donor does not have the shape the '
                    'pool-B patch was written for')
            new = bytearray(old)
            new[6] = args.pool_b          # the immediate
            edits.append((key, va, bytes(old), bytes(new)))
    if args.pool_a is not None and args.pool_a != 1:
        _, _, old = SITES['pool_a_src']
        new = bytearray(old)
        new[1] = args.pool_a              # the immediate of mov $N,%ecx
        edits.append(('pool_a_src', SITES['pool_a_src'][0], bytes(old), bytes(new)))
    if args.divisor_fix:
        for key in ('divisor_a', 'divisor_b'):
            va, old, new = SITES[key]
            edits.append((key, va, old, new))
    if args.wait_init:
        # The ring consumer's ring-empty wait block calls the guarded stub.
        edits.append(('wait_block', WAIT_BLOCK, WAIT_ORIG, build_wait_block()))
        for va, old, target in WAIT_JUMPS:
            if len(old) == 2:                    # je rel8
                new = b'\x74' + (target - (va + 2)).to_bytes(1, 'little', signed=True)
            else:                               # je rel32
                new = b'\x0f\x84' + (target - (va + 6)).to_bytes(4, 'little', signed=True)
            edits.append((f'wait_jump@0x{va:x}', va, old, new))
    if args.dispatcher_stub:
        edits.append(('dispatcher_init', DISPATCHER_INIT,
                      DISPATCHER_INIT_ORIG, call_stub5(DISPATCHER_INIT)))
    if args.init_threshold:
        va, old, new = SITES['init_threshold']
        edits.append(('init_threshold', va, old, new))
    if args.no_ring_path:
        va = sites['ring_path_test']
        old = bytes(data[va:va + 1])
        new = bytes([0xff])              # "cmp dword [counter], -1": never taken
        edits.append(('ring_path_test', va, old, new))
    if args.mode_pin is not None:
        if not (0 <= args.mode_pin <= 0xff):
            die('--mode-pin must be 0..255')
        for va in sites['mode_stores']:
            old = bytes(data[va:va + 6])
            if old != bytes.fromhex('c70002000000'):
                die(f'mode store at 0x{va:x}: expected "mov dword [rax], 2", '
                    f'found {old.hex(" ")} -- the donor does not have the shape '
                    'the mode-pin patch was written for')
            new = bytearray(old)
            new[2] = args.mode_pin      # the immediate of mov dword [rax], imm
            edits.append((f'mode_store@0x{va:x}', va, old, bytes(new)))

    if not edits:
        die('nothing to do: the requested configuration equals the donor')

    print(f'in   {args.src}')
    print(f'     sha256 {before}')
    for key, va, old, new in edits:
        cur = bytes(data[va:va + len(old)])
        if cur != old:
            die(f'{key} at 0x{va:x}: expected {old.hex(" ")}, found {cur.hex(" ")} '
                f'-- the blob is not the donor, refusing to patch')
        if len(old) != len(new):
            die(f'{key}: replacement is not the same length')
        data[va:va + len(new)] = new
        print(f'patch {key:14s} @0x{va:x}: {old.hex(" ")} -> {new.hex(" ")}')

    if args.wait_init or args.dispatcher_stub:
        # the stub goes into the padding between the two LOAD segments
        if bytes(data[STUB_VADDR:STUB_VADDR + STUB_SIZE]) != b'\x00' * STUB_SIZE:
            die(f'the code cave at 0x{STUB_VADDR:x} is not empty -- refusing to patch')
        stub = build_stub()
        data[STUB_VADDR:STUB_VADDR + STUB_SIZE] = stub
        print(f'patch {"stub":14s} @0x{STUB_VADDR:x}: 00... -> {stub.hex(" ")}')

        # grow LOAD0 so the stub is mapped and executable
        ph0 = PHDR_OFF
        filesz = int.from_bytes(data[ph0 + PHDR_FILESZ_OFF:ph0 + PHDR_FILESZ_OFF + 8], 'little')
        memsz = int.from_bytes(data[ph0 + PHDR_MEMSZ_OFF:ph0 + PHDR_MEMSZ_OFF + 8], 'little')
        if filesz != LOAD0_FILESZ:
            die(f'LOAD0 p_filesz is 0x{filesz:x}, expected 0x{LOAD0_FILESZ:x} -- '
                'the input is not the donor blob')
        data[ph0 + PHDR_FILESZ_OFF:ph0 + PHDR_FILESZ_OFF + 8] = \
            LOAD0_NEW_FILESZ.to_bytes(8, 'little')
        data[ph0 + PHDR_MEMSZ_OFF:ph0 + PHDR_MEMSZ_OFF + 8] = \
            LOAD0_NEW_FILESZ.to_bytes(8, 'little')
        print(f'patch {"load0":14s} @0x{ph0:x}: p_filesz 0x{filesz:x} -> '
              f'0x{LOAD0_NEW_FILESZ:x}, p_memsz 0x{memsz:x} -> 0x{LOAD0_NEW_FILESZ:x}')

    open(args.dst, 'wb').write(bytes(data))
    after = sha256(args.dst)
    print(f'out  {args.dst}')
    print(f'     sha256 {after}')
    print(f'pool B = {args.pool_b}'
          + (f', pool A = {args.pool_a}' if args.pool_a else ', pool A = 1 (donor)')
          + (', divisor fixed' if args.divisor_fix else '')
          + (', guarded-init stub in the ring wait' if args.wait_init else '')
          + (', guarded-init stub in the dispatcher' if args.dispatcher_stub else '')
          + (', init threshold 1' if args.init_threshold else '')
          + (f', mode counter pinned to {args.mode_pin}' if args.mode_pin is not None else '')
          + (', ring path disabled' if args.no_ring_path else ''))

    if args.manifest:
        write_manifest(args.manifest, before, after, args, edits)
        print(f'     manifest {args.manifest}')
    return 0


def write_manifest(path, donor_sha, patched_sha, args, edits):
    """Record what the patch did, so the device side can verify it.

    The checks are the bytes that changed and where they are in the file.
    tools/houdini-swap.sh reads them back out of the running zygote's mapping
    of the blob, which is the only way to prove that the patched file is the
    one the games actually run on.
    """
    checks = []
    for name, va, old, new in edits:
        # the changed range, as a file offset and its new bytes
        first = next((i for i in range(len(old)) if old[i] != new[i]), None)
        if first is None:
            continue
        last = max(i for i in range(len(old)) if old[i] != new[i])
        checks.append({
            'name': name,
            'file_offset': va + first,
            'vaddr': va + first,
            'bytes': new[first:last + 1].hex(),
            'was': old[first:last + 1].hex(),
        })
    manifest = {
        'tool': 'patch-houdini-pool.py',
        'donor_sha256': donor_sha,
        'patched_sha256': patched_sha,
        'options': {
            'pool_b': args.pool_b,
            'pool_a': args.pool_a,
            'mode_pin': args.mode_pin,
            'no_ring_path': bool(args.no_ring_path),
            'divisor_fix': bool(args.divisor_fix),
            'wait_init': bool(args.wait_init),
            'dispatcher_stub': bool(args.dispatcher_stub),
            'init_threshold': bool(args.init_threshold),
        },
        'checks': checks,
    }
    with open(path, 'w') as f:
        json.dump(manifest, f, indent=2, sort_keys=True)
        f.write('\n')


def verify_blob(path, manifest_path):
    """Check that a blob carries the patch the manifest describes."""
    if not manifest_path:
        die('--verify needs --manifest')
    if not os.path.exists(manifest_path):
        die(f'manifest not found: {manifest_path}')
    with open(manifest_path) as f:
        manifest = json.load(f)
    data = open(path, 'rb').read()
    got = sha256(path)
    bad = 0
    for check in manifest['checks']:
        off = check['file_offset']
        want = bytes.fromhex(check['bytes'])
        have = data[off:off + len(want)]
        state = 'ok' if have == want else 'MISMATCH'
        if have != want:
            bad += 1
        print(f'  {state:8s} {check["name"]:16s} @0x{off:x}: '
              f'want {want.hex(" ")}, have {have.hex(" ")}')
    print(f'sha256 {got} (manifest: {manifest["patched_sha256"]})')
    if bad:
        die(f'{bad} of {len(manifest["checks"])} checks failed')
    if got != manifest['patched_sha256']:
        die('the bytes are right but the digest differs from the manifest: '
            'the file is not the one the manifest describes')
    print('OK: the blob carries the patch the manifest describes')
    return 0


def die(msg):
    print(f'error: {msg}', file=sys.stderr)
    sys.exit(1)


if __name__ == '__main__':
    sys.exit(main())
