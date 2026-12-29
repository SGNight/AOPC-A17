/*
 * nb_dispatch.S -- the translator's syscall dispatcher, replaced.
 *
 * WHAT THIS IS
 *
 * libhoudini.so issues every syscall it makes -- the host's and the guest's
 * -- through a family of small bodies in the middle of its text.  There is
 * ONE BODY PER ARGUMENT COUNT, not one per syscall:
 *
 *   0x321bc0  push %rax; mov %rdi,%rax;              syscall   (0 args)
 *   0x321bd0  ... mov %rsi,%rdi                      syscall   (1 arg)
 *   0x321be0  ... mov %rdx,%rsi                      syscall   (2 args)
 *   0x321bf0  ... mov %rcx,%rdx                      syscall   (3 args)
 *   0x321c10  ... mov %r8,%r10                       syscall   (4 args)
 *   0x321c50  ... mov 0x10(%rsp),%r9                 syscall   (6 args)
 *
 * and the syscall NUMBER is the first argument, in %rdi, set by the caller.
 * The guest's own file opens arrive here and go straight to the kernel, so
 * they never reach libc and a libc hook cannot see them.
 *
 * The four bodies that matter are replaced with a trampoline to the shim's
 * own dispatcher, which asks the module -- if the module registered a
 * filter for this app -- before and after the syscall:
 *
 *   the four-argument body  the OPEN of the maps comes through it
 *   the three-argument body the READ of the maps comes through it, and
 *                          that is where the content is rewritten
 *   the two-argument body   access() and stat() come through it, and a
 *                          detector that asks whether a file exists
 *                          asks it that way
 *   the six-argument body   the guest's process_vm_readv() comes through it,
 *                          and that is the call the anti-cheat's own
 *                          emulator probe (the rule ss_c_a_e) makes to
 *                          read eight bytes of its own process
 *
 * ONE COPY OF THE BODY
 *
 * The four bodies are the same body with a different number of arguments,
 * so there is ONE copy of it here and the four are made from it.
 *
 * There were four copies before (2026-12-23), and they had already drifted:
 * the stack offsets in the comments of two of them did not match the code
 * they described, and one of them put back the registers the original body
 * leaves alone while the others did not.  A copy that has to be kept in
 * step by hand is a copy that will not be.
 *
 * WHAT THE BODY MUST LOOK LIKE FROM OUTSIDE
 *
 * The original body leaves:
 *
 *   rax = the result of the syscall
 *   rcx = whatever rax held on entry
 *   rdi..r10 = the arguments, as the body moved them
 *
 * (the `push %rax` / `pop %rcx` pair is what puts the old rax into rcx, and
 * the body is reached by a `jmp` from the entry thunk, so the return address
 * on the stack is the caller's).  This replacement reproduces all of it --
 * in BOTH paths: the one where the syscall was made and the one where the
 * filter answered without it.
 *
 * THE CALLER'S RETURN ADDRESS
 *
 * The body is reached by a `jmp` from the entry thunk, and the thunk is
 * reached by a `call` from the call site, so the return address of that
 * `call` is on the stack when the body starts -- and it says WHICH call
 * site made the syscall.  That is the only thing that tells the GUEST's
 * open of /proc/self/maps apart from the TRANSLATOR's own open of
 * /proc/<pid>/maps: both arrive here, through the same body, and the
 * translator's own read breaks the translator when it is answered with a
 * filtered file (measured: the translator spins in its own maps parser and
 * the game hangs at the splash).
 *
 * So the return address is handed to the filter as a sixth argument.
 * That needs %r9, which the original body leaves alone, so %r9 is pushed
 * and restored here.
 *
 * THE ORIGINAL FILE
 *
 * This file is the module's src/houdini.S, moved here (2026-12-05).  The
 * original file is MIT (aopc-spoof); this one stays under the same terms,
 * and the shim is Apache-2.0, which is compatible with it.
 */

    .text

/* The prologue, the same for every body.
 *
 * The stack, from %rsp, after these ten pushes:
 *
 *    0 %r11   8 %r10   16 %r9   24 %r8   32 %r15   40 %r14
 *   48 %r13  56 %r12  64 %rbx  72 flags  80 the caller's %rax
 *   88 the caller's return address   96 argument 6 (six-argument body)
 *
 * The caller's %rax is at 80 because the trampoline pushed it before it
 * jumped here, and the return address is at 88 because the entry thunk was
 * reached by a `call`.
 *
 * Ten pushes is an even number, so %rsp is 16-byte aligned here, and the
 * ABI wants it that way at the `call` below: no extra adjustment is needed.
 *
 * %rbx and %r12 to %r15 are saved because the original body does not touch
 * them: the translator's caller has them, and it expects them back. */
.macro NB_PROLOGUE
    pushfq
    pushq %rbx
    pushq %r12
    pushq %r13
    pushq %r14
    pushq %r15
    pushq %r8
    pushq %r9
    pushq %r10
    pushq %r11

    movq %rdi, %r12           /* the syscall number */
    movq %rsi, %r13           /* argument 1 */
    movq %rdx, %r14           /* argument 2 */
    movq %rcx, %r15           /* argument 3 */
    movq 88(%rsp), %rbx       /* the caller's return address */
.endm

/* The filter, before the syscall.
 *
 * The filter takes (nr, a1, a2, a3, a4, retaddr): %rdi, %rsi, %rdx, %rcx,
 * %r8, %r9.  %r8 already holds argument 4 -- the prologue pushed it, and a
 * push does not change the register -- and %r9 is the return address.
 *
 * A body with fewer than four arguments has no argument 4, so the fifth
 * slot of the filter is whatever the caller had in %r8: the position is
 * right and the value is meaningless, which is what the contract says. */
.macro NB_FILTER tag
    movq %r15, %rcx           /* argument 3 */
    movq %rbx, %r9            /* the sixth argument: the return address */
    call *nb_guest_filter_slot(%rip)

    cmpq $-1, %rax
    je .Lplain_\tag

    /* The filter answered: %rax is the value to return.
     *
     * A refused call is a NEGATED ERRNO -- -2 for ENOENT, -101 for
     * ENETUNREACH -- and the guest's libc turns it back into the errno it
     * knows.  There is no special value for a refusal: the one value that
     * is not an errno is -1, and -1 means "not handled -- make the syscall
     * plainly". */
    jmp .Lout_\tag
.endm

/* The syscall, exactly as the original body made it.
 *
 * The original body moves the arguments into the kernel's registers:
 *
 *   %rax = the syscall number
 *   %rdi, %rsi, %rdx, %r10, %r8, %r9 = arguments 1 to 6
 *
 * and the arguments it takes are the translator's own: %rdi is the number,
 * %rsi %rdx %rcx %r8 %r9 are arguments 1 to 5, and argument 6 is on the
 * stack. */
.macro NB_SYSCALL nargs
    movq %r12, %rax           /* the syscall number */
    movq %r13, %rdi           /* argument 1 */
    movq %r14, %rsi           /* argument 2 */
.if \nargs >= 3
    movq %r15, %rdx           /* argument 3 */
.endif
.if \nargs >= 4
    movq 24(%rsp), %r10       /* argument 4 (the caller's %r8) */
.endif
.if \nargs == 6
    movq 16(%rsp), %r8        /* argument 5 (the caller's %r9) */
    movq 96(%rsp), %r9        /* argument 6 (the caller's stack) */
.endif
    syscall
.endm

/* The after-hook, after the syscall.
 *
 * It sees the RESULT of the syscall, which is what the maps rewrite needs
 * (the byte count).  It may change the result. */
.macro NB_AFTER
    movq %rax, %r11           /* the result */
    movq %r12, %rdi           /* the syscall number */
    movq %r13, %rsi           /* argument 1 */
    movq %r14, %rdx           /* argument 2 */
    movq %r15, %rcx           /* argument 3 */
    movq %rbx, %r8            /* the caller's return address */
    movq %r11, %r9            /* the result */
    call *nb_guest_after_slot(%rip)
    movq %rax, %r11           /* the new result */
    movq %r11, %rax
.endm

/* The registers the original body leaves, put back.
 *
 * The original body leaves %rdi to %r10 holding the arguments as it moved
 * them, and %rcx holding the caller's %rax.  The C calls in here clobber
 * every one of them, so they are put back here -- in BOTH paths: the one
 * where the syscall was made and the one where the filter answered
 * without it. */
.macro NB_LEAVES nargs
    movq %r13, %rdi           /* argument 1 */
    movq %r14, %rsi           /* argument 2 */
.if \nargs >= 3
    movq %r15, %rdx           /* argument 3 */
.else
    movq %r14, %rdx           /* the two-argument body does not move %rdx */
.endif
.if \nargs >= 4
    movq 24(%rsp), %r10       /* argument 4 */
.else
    movq 8(%rsp), %r10        /* the body leaves %r10 alone */
.endif
.if \nargs == 6
    movq 16(%rsp), %r8        /* argument 5 */
    movq 96(%rsp), %r9        /* argument 6 */
.else
    movq 24(%rsp), %r8        /* the body leaves %r8 alone */
    movq 16(%rsp), %r9        /* the body leaves %r9 alone */
.endif
    movq 80(%rsp), %rcx       /* %rcx = the %rax of the caller */
.endm

/* The epilogue: the ten pushes, undone, and the return. */
.macro NB_EPILOGUE
    addq $8, %rsp             /* %r11 */
    addq $8, %rsp             /* %r10 */
    addq $8, %rsp             /* %r9 */
    addq $8, %rsp             /* %r8 */
    popq %r15
    popq %r14
    popq %r13
    popq %r12
    popq %rbx
    popfq                       /* the flags */
    addq $8, %rsp             /* the caller's %rax, which the original
                                  * popped into %rcx */
    ret
.endm

/* One body.  `name` is the symbol, `nargs` how many arguments it takes
 * (2, 3, 4 or 6), and `tag` makes this body's labels its own: a label
 * cannot be defined twice, so four bodies need four names. */
.macro NB_DISPATCH_BODY name, nargs, tag
    .text
    .globl \name
    .hidden \name
    .type \name, @function
    .p2align 4
\name:
    NB_PROLOGUE
    NB_FILTER \tag
.Lplain_\tag:
    NB_SYSCALL \nargs
    NB_AFTER
.Lout_\tag:
    NB_LEAVES \nargs
    NB_EPILOGUE
    .size \name, .-\name
.endm

    NB_DISPATCH_BODY nb_dispatch2, 2, d2
    NB_DISPATCH_BODY nb_dispatch3, 3, d3
    NB_DISPATCH_BODY nb_dispatch4, 4, d4
    NB_DISPATCH_BODY nb_dispatch6, 6, d6

    .section .note.GNU-stack,"",@progbits
