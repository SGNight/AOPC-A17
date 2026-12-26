/*
 * Dump the geometry of the gralloc (minigbm) buffers the game allocates.
 * The video buffer is the interesting one: format, per-plane stride and
 * per-plane offset are what Mesa's DRI frontend turns into the lowered
 * Y/U/V sampler planes.
 *
 * Usage: frida -U -p <pid> -l tools/frida/mesa-gbm-bo-trace.js
 */
'use strict';

function fourccName(f) {
   f = f >>> 0;
   if (f === 0x3231564e) return 'NV12';
   if (f === 0x32315659) return 'YV12';
   if (f === 0x34325258) return 'XR24';
   if (f === 0x34324258) return 'XB24';
   if (f === 0x33424752) return 'RGB8';
   if (f === 0x32315258) return 'R8G8';
   if (f === 0x36314752) return 'RG16';
   return '0x' + f.toString(16);
}

const hooked = new Set();
let boCount = 0;

function hookOne(m, fn, kind) {
   let addr = null;
   try { addr = m.getExportByName(fn); } catch (e) { return; }
   if (!addr) return;
   const key = fn + '@' + addr;
   if (hooked.has(key)) return;
   hooked.add(key);
   console.log('hook ' + fn + ' (' + m.name + ') @ ' + addr);

   if (kind === 'create') {
      Interceptor.attach(addr, {
         onEnter(args) {
            this.w = args[1].toInt32();
            this.h = args[2].toInt32();
            this.fmt = args[3].toInt32();
            this.stride = args[4].toInt32();
         },
         onLeave(ret) {
            if (ret.value.isNull()) return;
            boCount++;
            console.log('gbm_bo_create ' + fourccName(this.fmt) + ' ' + this.w + 'x' + this.h +
                        ' stride=' + this.stride + ' (bo #' + boCount + ')');
         }
      });
      return;
   }

   Interceptor.attach(addr, {
      onEnter(args) { this.args = [args[0], args[1]]; },
      onLeave(ret) {
         if (ret.value.isNull()) return;
         let v;
         try {
            if (kind === 'format') v = fourccName(ret.value.toInt32() >>> 0);
            else v = ret.value.toInt32();
         } catch (e) { return; }
         if (kind === 'format' && v !== 'NV12' && v !== 'YV12') return;
         console.log('  ' + fn + '(bo=' + this.args[0] + ', arg=' + this.args[1] + ') = ' + v);
      }
   });
}

const SPECS = [
   ['gbm_bo_create', 'create'],
   ['gbm_bo_create_withModifiers', 'create'],
   ['gbm_bo_get_plane_offset', 'int'],
   ['gbm_bo_get_offset_for_plane', 'int'],
   ['gbm_bo_get_stride_for_plane', 'int'],
   ['gbm_bo_get_plane_stride', 'int'],
   ['gbm_bo_get_format', 'format'],
   ['gbm_bo_get_stride', 'int'],
   ['gbm_bo_get_offset', 'int'],
   ['gbm_bo_get_num_planes', 'int'],
   ['gbm_bo_get_plane_fd', 'int'],
   ['gbm_bo_get_modifier', 'int'],
];

for (const m of Process.enumerateModules()) {
   if (!/minigbm|gralloc/i.test(m.name)) continue;
   console.log('module: ' + m.name + ' @ ' + m.base);
   for (const [fn, kind] of SPECS) hookOne(m, fn, kind);
}
