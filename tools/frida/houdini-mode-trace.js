// Trace houdini's translation-mode switch and the pool initialiser.
//
//   ~/.venvs/frida/bin/frida -U -n com.king.candycrushsaga -l tools/frida/houdini-mode-trace.js
//
// WHY
// ---
// libhoudini has one global that decides whether a translation request is
// served inline or through the shared "contexts ring":
//
//   0x445d0b  cmp dword [0x67466c], 2
//   0x445d12  jae 0x4466de        ; -> ring consumer (0x291a70)
//
// The ring consumer needs the ring, and the ring is created by the pool
// initialiser 0x291550 -- which is only called from the dispatcher 0x472e10,
// and the dispatcher is only reached after the per-context counter reaches 8
// (0x4464ce).  So if the mode counter reaches 2 BEFORE the initialiser has
// run, the guest thread takes the ring path, the ring does not exist yet,
// and the process spins in the ring-empty wait forever: no first frame, ever.
//
// Measured on the live device (docs/libhoudini/06-pool-b-deadlock.md):
//
//   donor blob        app: inited=1 poolBcnt=1 ringCap=4 mode=1  -> draws
//   patched blob      app: inited=0 poolBcnt=0 ringCap=0 mode=2  -> never draws
//
// The mode counter is written from six places, all inside obfuscated code
// (computed jumps), so they are located at runtime with Memory.scan() rather
// than hard-coded: the store is
//
//   48 8d 05 <disp32>   lea rax, [rip+disp32]     ; &mode_counter
//   c7 00 02 00 00 00   mov dword [rax], 2
//
// The pool-B count writers are found the same way:
//
//   c7 05 <disp32> 01 00 00 00   mov dword [rip+disp32], 1
//
// so that a patched blob can be verified to have the patched immediates
// live in the process, and so that the writer which actually executes can
// be told apart from the one that does not.

'use strict';

const m = Process.findModuleByName('libhoudini.so');
if (m === null) {
    console.log('FATAL libhoudini.so is not mapped in the target');
} else {
    const base = m.base;

    const G = {
        inited:   0x87aed4,
        poolAcnt: 0x87aed8,
        poolBcnt: 0x87aedc,
        gate:     0x87aee4,
        ring:     0x87af18,
        ringRd:   0x87af20,
        ringWr:   0x87af24,
        ringCap:  0x87af2c,
        poolBtab: 0x87af48,
        poolBmap: 0x87af50,
        mode:     0x67466c,
    };

    const u32 = (off) => base.add(off).readU32();

    function dump(tag) {
        let s = '[' + tag + ']';
        for (const k in G) {
            s += ' ' + k + '=' + u32(G[k]).toString(16);
        }
        console.log(s);
    }

    function backtrace(tag, ctx) {
        const frames = Thread.backtrace(ctx, Backtracer.ACCURATE)
            .map(DebugSymbol.fromAddress).join('\n    ');
        console.log('  <' + tag + '>\n    ' + frames);
    }

    // ---- the mode-2 writers, located with Memory.scan -------------------
    const modeStores = [];
    Memory.scan(base, m.size, '48 8d 05 ?? ?? ?? ?? c7 00 02 00 00 00', {
        onMatch(address) {
            const store = address.add(7);
            modeStores.push(store);
            console.log('[scan] mode-2 store at ' + store + ' (offset 0x' +
                store.sub(base).toString(16) + ')');
            Interceptor.attach(store, {
                onEnter() {
                    console.log('[hit] mode counter <- 2');
                    backtrace('mode2', this.context);
                },
            });
        },
        onError(reason) { console.log('[scan] mode stores error: ' + reason); },
        onComplete() { console.log('[scan] mode stores complete: ' + modeStores.length + ' site(s)'); },
    });

    // ---- the pool-B count writers (fixed offsets, no scan needed) --------
    for (const off of [0x291351, 0x2917c6]) {
        const addr = base.add(off);
        const imm = addr.add(7).readU32();
        console.log('[patch] pool-count store @0x' + off.toString(16) +
            ' immediate=' + imm);
        Interceptor.attach(addr, {
            onEnter() {
                console.log('[hit] pool count <- ' + imm + ' at 0x' +
                    off.toString(16));
                backtrace('poolcount@0x' + off.toString(16), this.context);
            },
        });
    }

    // ---- the interesting call sites -------------------------------------
    const HOOKS = [
        [0x291550, 'pool-init'],
        [0x472e10, 'dispatcher'],
        [0x291a70, 'ring-consumer'],
        [0x445d0b, 'mode-check'],
        [0x2917c6, 'poolB-count-gate'],
        [0x291351, 'poolB-count-reset'],
    ];
    const seen = {};
    for (const [off, name] of HOOKS) {
        Interceptor.attach(base.add(off), {
            onEnter() {
                console.log('[hit] ' + name + ' @0x' + off.toString(16) +
                    ' mode=' + u32(G.mode).toString(16) +
                    ' inited=' + u32(G.inited).toString(16));
                seen[name] = (seen[name] || 0) + 1;
                if (seen[name] <= 3 &&
                    (name === 'pool-init' || name === 'poolB-count-gate' ||
                     name === 'ring-consumer' || name === 'dispatcher')) {
                    backtrace(name + '#' + seen[name], this.context);
                }
            },
            onLeave() {
                if (name === 'pool-init') {
                    console.log('[leave] pool-init');
                    dump('after-init');
                }
            },
        });
    }

    setInterval(() => dump('tick'), 2000);
    dump('start');
}
