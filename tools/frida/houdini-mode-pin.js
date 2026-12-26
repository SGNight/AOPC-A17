// Pin libhoudini's translation-mode counter to a chosen value.
//
//   ~/.venvs/frida/bin/frida -U -p <pid> -l tools/frida/houdini-mode-pin.js
//
// The target value is read from /data/local/tmp/mode-target on the device
// (default 1), so the same script can be used to force the ring path (2)
// or to force the inline path (1).
//
// WHY THIS EXISTS
// ---------------
// libhoudini decides between the inline translation path and the shared
// "contexts ring" path with one global:
//
//   0x445d0b  cmp dword [0x67466c], 2
//   0x445d12  jae 0x4466de        ; -> ring consumer 0x291a70
//
// The ring only exists after the pool initialiser 0x291550 has run, and the
// initialiser is only reached from the dispatcher 0x472e10, which needs the
// per-context counter to reach 8 (0x4464ce).  If the mode counter becomes 2
// first, the guest thread takes the ring path, the ring does not exist, and
// the process spins in the ring-empty wait at 0x291b42 forever: the game
// never draws a first frame.
//
// Measured on the device (donor = unmodified blob):
//
//   donor, mode left alone : inited=1 ringCap=4 mode=1  -> the game draws
//   patched, mode forced 2  : inited=0 ringCap=0 mode=2  -> never draws
//
// This script lets that causal link be tested in BOTH directions on a single
// blob, which is the only way to separate "the mode counter" from "whatever
// else the patch changed".

'use strict';

const TARGET_FILE = '/data/local/tmp/mode-target';

const m = Process.findModuleByName('libhoudini.so');
if (m === null) {
    console.log('FATAL libhoudini.so is not mapped in the target');
} else {
    const base = m.base;
    const MODE = base.add(0x67466c);

    const G = {
        inited:   0x87aed4,
        poolAcnt: 0x87aed8,
        poolBcnt: 0x87aedc,
        ring:     0x87af18,
        ringCap:  0x87af2c,
        poolBmap: 0x87af50,
    };

    function readTarget() {
        const f = new File(TARGET_FILE, 'r');
        if (!f) return 1;
        const s = f.readText().trim();
        f.close();
        const v = parseInt(s, 10);
        return isNaN(v) ? 1 : v;
    }

    let want = readTarget();
    console.log('[pin] target mode = ' + want + ' (mode now ' +
        MODE.readU32() + ')');

    try {
        Memory.protect(MODE, 4, 'rwx');
    } catch (e) {
        console.log('[pin] Memory.protect failed: ' + e);
    }

    setInterval(() => {
        const cur = MODE.readU32();
        if (cur !== want) {
            try {
                MODE.writeU32(want);
            } catch (e) {
                console.log('[pin] write failed: ' + e);
            }
            console.log('[pin] mode ' + cur + ' -> ' + want);
        }
    }, 10);

    setInterval(() => {
        let s = '[state]';
        for (const k in G) {
            s += ' ' + k + '=' + base.add(G[k]).readU32().toString(16);
        }
        console.log(s + ' mode=' + MODE.readU32());
    }, 2000);
}
