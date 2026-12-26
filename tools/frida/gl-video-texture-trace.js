/*
 * What does the game do with the video texture?
 *
 * Logs the GL calls that matter for a video played through a SurfaceTexture:
 * glEGLImageTargetTexture2DOES (the EGLImage -> external texture step) and
 * any glTexImage2D/glTexSubImage2D that targets GL_TEXTURE_EXTERNAL_OES.
 *
 * Usage: frida -U -p <pid> -l tools/frida/gl-video-texture-trace.js
 */
'use strict';

const GL_TEXTURE_EXTERNAL_OES = 0x8D65;

const hooked = new Set();

function hookGles(name, kind) {
   for (const m of Process.enumerateModules()) {
      if (!/libGLESv2/.test(m.name)) continue;
      let addr = null;
      try { addr = m.getExportByName(name); } catch (e) { continue; }
      if (!addr) continue;
      const key = name + '@' + addr;
      if (hooked.has(key)) continue;
      hooked.add(key);
      console.log('hook ' + key);
      if (kind === 'target') {
         Interceptor.attach(addr, {
            onEnter(args) {
               console.log('glEGLImageTargetTexture2DOES target=0x' + args[0].toInt32().toString(16) +
                           ' texImage=0x' + args[1].toInt32().toString(16));
            }
         });
      } else if (kind === 'teximage') {
         Interceptor.attach(addr, {
            onEnter(args) {
               const target = args[0].toInt32();
               if (target !== GL_TEXTURE_EXTERNAL_OES) return;
               console.log('glTexImage2D(target=EXTERNAL_OES) level=' + args[1].toInt32() +
                           ' w=' + args[3].toInt32() + ' h=' + args[4].toInt32() +
                           ' format=0x' + args[5].toInt32().toString(16) +
                           ' type=0x' + args[6].toInt32().toString(16));
            }
         });
      } else if (kind === 'bind') {
         Interceptor.attach(addr, {
            onEnter(args) {
               const target = args[0].toInt32();
               if (target !== GL_TEXTURE_EXTERNAL_OES && target !== 0x84C0) return;
               console.log('glBindTexture target=0x' + target.toString(16) +
                           ' texture=0x' + args[1].toInt32().toString(16));
            }
         });
      } else if (kind === 'teximage2') {
         Interceptor.attach(addr, {
            onEnter(args) {
               const target = args[0].toInt32();
               if (target !== GL_TEXTURE_EXTERNAL_OES) return;
               console.log('glTexSubImage2D(target=EXTERNAL_OES) w=' + args[3].toInt32() +
                           ' h=' + args[4].toInt32() + ' format=0x' + args[5].toInt32().toString(16));
            }
         });
      }
   }
}

hookGles('glEGLImageTargetTexture2DOES', 'target');
hookGles('glTexImage2D', 'teximage');
hookGles('glTexSubImage2D', 'teximage2');
hookGles('glBindTexture', 'bind');
