/*
 * Trace the Vulkan side of the YUV video import.
 *
 * The Intel ICD (vulkan.intel.so) exports only vk_icdGetInstanceProcAddr, and
 * Mesa resolves the device-level functions through the loader, so hooking the
 * loader's exports misses the calls.  We ask the ICD directly for the
 * function pointers and hook those: every call Mesa makes then lands in our
 * interceptor, and we can see whether the video buffer becomes a native
 * multi-planar image with a YcbcrConversion (correct) or a set of single
 * plane R8 images sampled raw (green/magenta).
 *
 * Usage: frida -U -p <pid> -l tools/frida/mesa-yuv-vk-trace.js
 */
'use strict';

const YUV_FORMATS = {
   1000155000: 'G8_B8R8_2PLANE_420_UNORM (NV12)',
   1000155001: 'G8_B8R8_2PLANE_420_UNORM_PACKED',
   1000155002: 'G8_B8R8_2PLANE_422_UNORM (NV16)',
   1000155004: 'G8_B8R8R8_2PLANE_420_UNORM',
   1000155007: 'G16_B16R16_2PLANE_420_UNORM',
   1000156000: 'G8_B8R8_3PLANE_420_UNORM (YV12)',
   1000156001: 'G8_B8R8_3PLANE_422_UNORM',
   1000156002: 'G8_B8R8_3PLANE_444_UNORM',
};
const R8 = 9, R8G8 = 16, R8G8B8 = 23;

function fmtName(f) {
   if (YUV_FORMATS[f]) return YUV_FORMATS[f];
   if (f === R8) return 'R8_UNORM';
   if (f === R8G8) return 'R8G8_UNORM';
   if (f === R8G8B8) return 'R8G8B8_UNORM';
   return null;
}

const hooked = new Set();

function hookCreateImage(addr) {
   Interceptor.attach(addr, {
      onEnter(args) { this.p = args[1]; },
      onLeave(ret) {
         if (!this.p || ret.value !== 0) return;
         const ci = this.p;
         const fname = fmtName(ci.format);
         if (!fname) return;
         const ext = ci.extent;
         console.log('vkCreateImage fmt=' + ci.format + ' (' + fname + ')' +
                     ' extent=' + (ext ? ext.width + 'x' + ext.height : '?') +
                     ' tiling=' + ci.tiling +
                     ' usage=0x' + (ci.usage >>> 0).toString(16) +
                     ' flags=0x' + (ci.flags >>> 0).toString(16));
      }
   });
}

function hookBind(addr) {
   Interceptor.attach(addr, {
      onEnter(args) { this.off = Number(args[3].toString()); },
      onLeave(ret) {
         if (ret.value !== 0) return;
         console.log('vkBindImageMemory offset=' + this.off + ' (0x' + this.off.toString(16) + ')');
      }
   });
}

function hookLayout(addr) {
   Interceptor.attach(addr, {
      onEnter(args) { this.out = args[2]; },
      onLeave(ret) {
         if (ret.value !== 0 || !this.out) return;
         try {
            const l = this.out.readPointer();
            if (l.isNull()) return;
            console.log('vkGetImageSubresourceLayout offset=' + l.add(0).readU64().toString() +
                        ' rowPitch=' + l.add(8).readU64().toString() +
                        ' size=' + l.add(24).readU64().toString());
         } catch (e) { /* ignore */ }
      }
   });
}

function hookYcbcr(addr) {
   Interceptor.attach(addr, {
      onEnter(args) {
         const ci = args[1];
         if (!ci) return;
         const conv = ci.readPointer();
         if (conv.isNull()) { console.log('vkCreateSamplerYcbcrConversion (null conv)'); return; }
         console.log('vkCreateSamplerYcbcrConversion model=' + conv.readU32() +
                     ' range=' + conv.add(4).readU32() +
                     ' chromaFilter=' + conv.add(8).readU32());
      }
   });
}

function hookSampler(addr) {
   Interceptor.attach(addr, {
      onEnter(args) {
         const ci = args[1];
         if (!ci) return;
         const conv = ci.readPointer();
         if (conv.isNull()) return;
         console.log('vkCreateSampler ycbcrConversion=' + conv +
                     ' magFilter=' + ci.add(20).readU32() +
                     ' minFilter=' + ci.add(24).readU32() +
                     ' addressModeU=' + ci.add(28).readU32() +
                     ' addressModeV=' + ci.add(32).readU32());
      }
   });
}

const HOOKERS = {
   vkCreateImage: hookCreateImage,
   vkBindImageMemory: hookBind,
   vkGetImageSubresourceLayout: hookLayout,
   vkCreateSamplerYcbcrConversion: hookYcbcr,
   vkCreateSampler: hookSampler,
};

/* find the ICD's real function addresses */
let icd = null;
for (const m of Process.enumerateModules()) {
   if (/vulkan\.intel\.so|libvulkan_intel/.test(m.name)) { icd = m; break; }
}
if (!icd) {
   console.log('no intel ICD module found');
} else {
   console.log('ICD: ' + icd.name + ' @ ' + icd.base);
   let getProc = null;
   try { getProc = icd.getExportByName('vk_icdGetInstanceProcAddr'); } catch (e) { }
   if (!getProc) {
      console.log('no vk_icdGetInstanceProcAddr export');
   } else {
      const icdGet = new NativeFunction(getProc, 'pointer', ['pointer', 'pointer', 'pointer']);
      for (const name of Object.keys(HOOKERS)) {
         const nm = Memory.allocUtf8String(name);
         const out = Memory.alloc(Process.pointerSize);
         out.writePointer(ptr(0));
         let res = 0;
         try {
            res = icdGet(ptr(0), nm, out);
         } catch (e) {
            console.log('icd lookup ' + name + ' threw: ' + e);
            continue;
         }
         const fn = out.readPointer();
         if (fn.isNull()) {
            console.log('icd lookup ' + name + ' -> null (res ' + res + ')');
            continue;
         }
         const key = name + '@' + fn;
         if (hooked.has(key)) continue;
         hooked.add(key);
         console.log('hook ' + key);
         try { HOOKERS[name](fn); } catch (e) { console.log('  hook failed: ' + e); }
      }
   }
}
