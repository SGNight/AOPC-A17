/*
 * Dump what Mesa is told about the video buffer.
 *
 * The EGL/DRI frontend asks the gralloc HAL for the dma-buf layout of every
 * imported buffer: DRM fourcc, modifier, plane count, fds, plane offsets and
 * plane strides.  Those numbers decide how the YUV planes are sampled, so
 * this is where a green/magenta video comes from.
 *
 * u_gralloc_get_buffer_basic_info / _color_info live in the Android gralloc
 * HAL (libgralloc*.so) and are resolved by Mesa with dlsym, so hooking the
 * exported symbols catches the real calls.
 *
 * Usage: frida -U -p <pid> -l tools/frida/mesa-gralloc-import-trace.js
 */
'use strict';

const FOURCC = {
   0x3231564e: 'NV12', 0x3231564e: 'NV12',
   0x32315659: 'YV12', 0x36324459: 'YV12',
   0x32315259: 'YUY2', 0x59565932: 'YVYU',
   0x34325258: 'XR24', 0x34324258: 'XB24',
   0x32315258: 'R8G8', 0x36314752: 'RG16',
   0x33424752: 'RGB8',
};

function fourccName(f) {
   if (FOURCC[f]) return FOURCC[f];
   const s = String.fromCharCode(f & 0xff, (f >> 8) & 0xff, (f >> 16) & 0xff, (f >> 24) & 0xff);
   return '0x' + f.toString(16) + ' (' + s.replace(/[^\x20-\x7e]/g, '.') + ')';
}

const hooked = new Set();

function hookBasicInfo(addr, tag) {
   const key = 'basic@' + addr;
   if (hooked.has(key)) return;
   hooked.add(key);
   console.log('hook u_gralloc_get_buffer_basic_info ' + tag + ' @ ' + addr);
   Interceptor.attach(addr, {
      onEnter(args) { this.out = args[2]; },
      onLeave(ret) {
         if (ret.value !== 0 || !this.out) return;
         try {
            const p = this.out;
            const fourcc = p.readU32();
            const modifier = p.add(8).readU64().toString();
            const numPlanes = p.add(16).readS32();
            const fds = [], offsets = [], strides = [];
            for (let i = 0; i < 4; i++) {
               fds.push(p.add(20 + 4 * i).readS32());
               offsets.push(p.add(36 + 4 * i).readS32());
               strides.push(p.add(52 + 4 * i).readS32());
            }
            console.log('  basic: fourcc=' + fourccName(fourcc) +
                        ' modifier=' + modifier +
                        ' num_planes=' + numPlanes +
                        ' fds=[' + fds.join(',') + ']' +
                        ' offsets=[' + offsets.join(',') + ']' +
                        ' strides=[' + strides.join(',') + ']');
         } catch (e) { console.log('  read failed: ' + e); }
      }
   });
}

function hookColorInfo(addr, tag) {
   const key = 'color@' + addr;
   if (hooked.has(key)) return;
   hooked.add(key);
   console.log('hook u_gralloc_get_buffer_color_info ' + tag + ' @ ' + addr);
   Interceptor.attach(addr, {
      onEnter(args) { this.out = args[2]; },
      onLeave(ret) {
         if (ret.value !== 0 || !this.out) return;
         try {
            const p = this.out;
            console.log('  color: yuv_color_space=' + p.readS32() +
                        ' sample_range=' + p.add(4).readS32() +
                        ' h_siting=' + p.add(8).readS32() +
                        ' v_siting=' + p.add(12).readS32());
         } catch (e) { console.log('  read failed: ' + e); }
      }
   });
}

let found = 0;
for (const m of Process.enumerateModules()) {
   if (!/gralloc/i.test(m.name)) continue;
   found++;
   console.log('module: ' + m.name + ' @ ' + m.base);
   for (const fn of ['u_gralloc_get_buffer_basic_info', 'u_gralloc_get_buffer_color_info']) {
      let addr = null;
      try { addr = m.getExportByName(fn); } catch (e) { continue; }
      if (!addr) { console.log('  no export ' + fn); continue; }
      if (fn.indexOf('basic') >= 0) hookBasicInfo(addr, m.name);
      else hookColorInfo(addr, m.name);
   }
}
if (!found) console.log('no gralloc module loaded');
