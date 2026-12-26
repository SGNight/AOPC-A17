/*
 * eglprobe -- ask the GPU what it says it is, from outside any app.
 *
 * The port's per-game identity lives in Mesa's `drirc`, and the drirc is
 * matched against the process: `xmlconfig.c` compares the name patch 0009
 * reads out of /proc/self/cmdline with the `executable=` of an
 * <application> entry. So the same binary answers different things depending
 * on what it is called: copy it to "com.rovio.baba" and it is the Angry Birds
 * 2 process as far as Mesa is concerned, and it is told it is an Adreno. Call
 * it anything else and it keeps the driver's own strings. One binary, two
 * answers, and the difference is the drirc.
 *
 * It prints what the driver answered, and nothing else it can be asked:
 *
 *   process name           what /proc/self/cmdline says, which is what the
 *                          drirc matches against
 *   EGL_VENDOR             the vendor EGL reports to the application
 *   EGL_VENDOR (driver)    the vendor the EGL driver itself reports, which is
 *                          what EGL_ANDROID_query_string gives out
 *   EGL_VERSION            the EGL version
 *   EGL_CLIENT_APIS        the APIs the display supports
 *   GL_VENDOR              the vendor GL reports
 *   GL_RENDERER            the renderer GL reports
 *   GL_VERSION             the whole version string, the one that used to end
 *                          in "Mesa <version> (git-<sha>)"
 *   GL_SHADING_LANGUAGE_VERSION
 *   GL_EXTENSIONS          the extension string
 *   indexed extensions     the list glGetStringi(GL_EXTENSIONS, i) walks
 *   glStartTilingQCOM      whether eglGetProcAddress answers a function of an
 *                          advertised extension
 *
 * Two EGL vendor lines, and they are not the same question:
 *
 *   eglQueryString(dpy, EGL_VENDOR) is answered by the platform's own loader
 *   (/system/lib64/libEGL.so), which answers "Android" for every Android
 *   device and every driver -- that is the real string on a real phone too.
 *   The driver's own answer is only visible through EGL_ANDROID_query_string
 *   (eglQueryStringImplementationANDROID), and that is the one the drirc
 *   moves.
 *
 * Build (the NDK is already in the tree for the Mesa build):
 *
 *   TC=out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64
 *   $TC/bin/clang --target=x86_64-linux-android31 --sysroot=$TC/sysroot \
 *       -O2 -o /tmp/eglprobe tools/eglprobe.c -lEGL -lGLESv2
 *   adb push /tmp/eglprobe /data/local/tmp/com.rovio.baba
 *   adb shell chmod 755 /data/local/tmp/com.rovio.baba
 *   adb shell /data/local/tmp/com.rovio.baba
 *
 * The name matters: the drirc entry names a package, and the process has to
 * answer to it. A shell-started program keeps the path it was called with in
 * argv[0], so the probe re-executes itself with the bare name -- which is what
 * the zygote does for every app it starts.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <dlfcn.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

/* The platform's libEGL exports eglQueryStringImplementationANDROID, but the
 * NDK's headers declare it not at all (it is an llndk symbol with no entry in
 * eglext.h) and the NDK's stub library does not carry it, so it cannot be
 * linked. The platform's own eglGetProcAddress does answer it: the loader
 * keeps a table of its own entry points, and that one is in it. */
typedef const char *(*PFNEGLQUERYSTRINGIMPLEMENTATIONANDROIDPROC)(EGLDisplay dpy,
                                                                  EGLint name);

static void
print_line(const char *name, const char *value)
{
   printf("%-26s %s\n", name, value ? value : "(null)");
}

/**
 * Re-execute this program with argv[0] reduced to its basename.
 *
 * The zygote gives every app it starts an argv[0] of the bare package name,
 * and Mesa reads the name out of /proc/self/cmdline, so a program started
 * from a shell -- whose argv[0] is the path it was called with -- never
 * matches an <application executable="..."> entry in the drirc. This makes
 * the probe's name the same one the drirc names.
 */
static void
present_as_bare_name(char **argv)
{
   const char *slash = strrchr(argv[0], '/');
   char self[PATH_MAX];
   ssize_t n;

   if (slash == NULL)
      return; /* already a bare name */

   n = readlink("/proc/self/exe", self, sizeof(self) - 1);
   if (n <= 0) {
      fprintf(stderr, "probe: cannot read /proc/self/exe\n");
      return;
   }
   self[n] = '\0';

   /* The port's own kernel answers /proc/self/exe with the PROCESS NAME, not
    * with a path: the name is the bare basename, so execv() would look for
    * it in the working directory and the linker would then be unable to
    * stat it (measured 2026-12-25: "unable to stat either \"/proc/self/exe\"
    * or \"com.rovio.baba\""). So a name without a slash in it gets the
    * working directory in front of it, and the exec is made with the path
    * that is really there. */
   if (strchr(self, '/') == NULL) {
      char cwd[PATH_MAX];
      if (getcwd(cwd, sizeof(cwd)) == NULL) {
         fprintf(stderr, "probe: cannot read the working directory\n");
         return;
      }
      char joined[PATH_MAX];
      if (snprintf(joined, sizeof(joined), "%s/%s", cwd, self) >= (int)sizeof(joined)) {
         fprintf(stderr, "probe: the path is too long\n");
         return;
      }
      memcpy(self, joined, strlen(joined) + 1);
   }

   argv[0] = (char *)(slash + 1);
   execv(self, argv);
   /* execv only returns on failure; the original name still works, it just
    * does not match the drirc. */
   fprintf(stderr, "probe: execv(%s) failed, staying %s\n", self, argv[0]);
}

/* What Mesa's own name lookup sees: the first NUL-terminated word of
 * /proc/self/cmdline. */
static void
print_process_name(void)
{
   char buf[256] = {0};
   ssize_t n;
   int fd = open("/proc/self/cmdline", O_RDONLY);

   if (fd < 0) {
      print_line("process name", "(cannot read /proc/self/cmdline)");
      return;
   }
   n = read(fd, buf, sizeof(buf) - 1);
   close(fd);
   if (n <= 0) {
      print_line("process name", "(empty)");
      return;
   }
   buf[n] = '\0';
   print_line("process name", buf);
}

/**
 * The driver's own EGL version, asked straight of the driver.
 *
 * dri_aopc_egl_version is the symbol Mesa patch 0021 added, so the answer is
 * the driver's own and not the platform loader's cache of it.  It is asked
 * twice -- once before the EGL is initialised and once after -- because a
 * difference between the two says the driver changed its mind while the loader
 * was setting the display up.
 *
 * Returns the driver's string, or a short note of why there is none.
 */
static const char *
driver_egl_version(void)
{
   typedef const char *(*answer_fn)(void);
   void *handle = dlopen("/vendor/lib64/libgallium_dri.so", RTLD_NOW);
   answer_fn direct = handle
      ? (answer_fn) dlsym(handle, "dri_aopc_egl_version")
      : NULL;
   const char *value;

   if (!direct)
      return "(no symbol)";
   value = direct();
   return value ? value : "(null)";
}

int
main(int argc, char **argv)
{
   EGLDisplay dpy = EGL_NO_DISPLAY;
   EGLContext ctx = EGL_NO_CONTEXT;
   EGLConfig config;
   EGLint num_config = 0;
   EGLint major = 0, minor = 0;
   EGLint attribs[] = {
      EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
      EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
      EGL_RED_SIZE, 8,
      EGL_GREEN_SIZE, 8,
      EGL_BLUE_SIZE, 8,
      EGL_NONE
   };

   (void) argc;
   present_as_bare_name(argv);

   print_process_name();

   /* The driver asked BEFORE the EGL is initialised, so a difference
    * between this and the answer after the init says the driver changed its
    * mind while the platform loader was setting the display up. */
   print_line("EGL_VERSION (driver, before init)", driver_egl_version());

   /* The surfaceless platform first: a native program has no window, and the
    * device platform wants one. */
   {
      PFNEGLGETPLATFORMDISPLAYEXTPROC get_platform_display =
         (PFNEGLGETPLATFORMDISPLAYEXTPROC) eglGetProcAddress(
            "eglGetPlatformDisplayEXT");
      if (get_platform_display) {
         dpy = get_platform_display(EGL_PLATFORM_SURFACELESS_MESA,
                                    EGL_DEFAULT_DISPLAY, NULL);
      }
      if (dpy == EGL_NO_DISPLAY) {
         dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
      }
   }
   if (dpy == EGL_NO_DISPLAY) {
      printf("FAIL                 no EGL display\n");
      return 1;
   }
   if (!eglInitialize(dpy, &major, &minor)) {
      printf("FAIL                 eglInitialize: 0x%x\n", eglGetError());
      return 1;
   }

   printf("== EGL ==\n");
   print_line("EGL_VENDOR", eglQueryString(dpy, EGL_VENDOR));
   {
      /* How many copies of the driver and of the vendor EGL are mapped?
       * Two copies of the driver means two parses, and two parses can
       * disagree. */
      FILE* maps = fopen("/proc/self/maps", "r");
      char line[1024];
      int drivers = 0, vendors = 0, vk = 0;
      if (maps) {
         while (fgets(line, sizeof(line), maps)) {
            if (strstr(line, "libgallium_dri.so")) drivers++;
            if (strstr(line, "libEGL_mesa.so")) vendors++;
            /* The Vulkan HAL in this process. It is what says whether the
             * driver is zink or the card's own: zink IS Vulkan, so a zink
             * process pulls the HAL in (the port ships ANV under the name
             * vulkan.adreno.so), and iris does not touch Vulkan at all. */
            if (strstr(line, "vulkan.") && strstr(line, ".so")) vk++;
         }
         fclose(maps);
      }
      printf("%-28s %d mapping(s)\n", "libgallium_dri.so", drivers);
      printf("%-28s %d mapping(s)\n", "libEGL_mesa.so", vendors);
      printf("%-28s %d mapping(s)\n", "the Vulkan HAL", vk);
   }
   {
      /* The driver's own vendor, which is what the drirc moves. The core
       * entry point above is the platform loader's, and it answers "Android"
       * for every Android device. */
      PFNEGLQUERYSTRINGIMPLEMENTATIONANDROIDPROC query_android =
         (PFNEGLQUERYSTRINGIMPLEMENTATIONANDROIDPROC) eglGetProcAddress(
            "eglQueryStringImplementationANDROID");
      print_line("EGL_VENDOR (driver)",
                 query_android ? query_android(dpy, EGL_VENDOR)
                               : "(EGL_ANDROID_query_string is missing)");
   }
   {
      char version[64];
      snprintf(version, sizeof(version), "%d.%d", major, minor);
      print_line("EGL_VERSION", version);
   }
   {
      /* The loader's own EGL_VERSION string, and the driver's.
       *
       * They are two different questions: eglQueryString() is the platform
       * loader's answer ("1.5 Android META-EGL", built from the numbers
       * eglInitialize returned, egl_display.cpp), and
       * EGL_ANDROID_query_string() is the driver's own string, cached by the
       * loader at init.  A drirc option can only move the second one -- the
       * first is the loader's, and it is the same on every Android device.
       *
       * The third line is the driver asked DIRECTLY, so a disagreement
       * between it and the cached one says the driver's answer changed
       * after the loader had already cached it. */
      PFNEGLQUERYSTRINGIMPLEMENTATIONANDROIDPROC query_android =
         (PFNEGLQUERYSTRINGIMPLEMENTATIONANDROIDPROC) eglGetProcAddress(
            "eglQueryStringImplementationANDROID");
      print_line("EGL_VERSION (loader)", eglQueryString(dpy, EGL_VERSION));
      print_line("EGL_VERSION (driver)",
                 query_android ? query_android(dpy, EGL_VERSION)
                               : "(EGL_ANDROID_query_string is missing)");
      print_line("EGL_VERSION (driver, direct)", driver_egl_version());
   }
   print_line("EGL_CLIENT_APIS", eglQueryString(dpy, EGL_CLIENT_APIS));

   if (!eglBindAPI(EGL_OPENGL_ES_API)) {
      printf("FAIL                 eglBindAPI(EGL_OPENGL_ES_API)\n");
      return 1;
   }
   if (!eglChooseConfig(dpy, attribs, &config, 1, &num_config) ||
       num_config < 1) {
      printf("FAIL                 eglChooseConfig: %d configs\n", num_config);
      return 1;
   }
   {
      EGLint ctx_attribs[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
      ctx = eglCreateContext(dpy, config, EGL_NO_CONTEXT, ctx_attribs);
      if (ctx == EGL_NO_CONTEXT) {
         printf("FAIL                 eglCreateContext: 0x%x\n", eglGetError());
         return 1;
      }
   }
   /* Surfaceless: there is no surface to draw on and the strings do not need
    * one. */
   if (!eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, ctx)) {
      printf("FAIL                 eglMakeCurrent: 0x%x\n", eglGetError());
      return 1;
   }

   printf("== GL ==\n");
   print_line("GL_VENDOR", (const char *) glGetString(GL_VENDOR));
   print_line("GL_RENDERER", (const char *) glGetString(GL_RENDERER));
   print_line("GL_VERSION", (const char *) glGetString(GL_VERSION));
   print_line("GL_SHADING_LANGUAGE_VERSION",
              (const char *) glGetString(GL_SHADING_LANGUAGE_VERSION));

   {
      const char *ext = (const char *) glGetString(GL_EXTENSIONS);
      GLint count = 0;
      GLint i;
      int qcom = 0;
      /* glGetStringi is a GLES 3 entry point, so it is fetched rather than
       * linked: the stub library the program is built against carries only
       * GLES 2. */
      PFNGLGETSTRINGIPROC get_stringi =
         (PFNGLGETSTRINGIPROC) eglGetProcAddress("glGetStringi");

      print_line("GL_EXTENSIONS", ext);
      if (get_stringi) {
         glGetIntegerv(GL_NUM_EXTENSIONS, &count);
         for (i = 0; i < count; i++) {
            const char *name = (const char *) get_stringi(GL_EXTENSIONS, (GLuint) i);
            if (name && strstr(name, "GL_QCOM_")) {
               qcom++;
            }
         }
      }
      printf("%-26s %d of %d carry GL_QCOM_\n", "indexed extensions", qcom, count);
   }

   {
      /* A function of an advertised extension. Before the patch this was NULL
       * and a game that trusted the string jumped to address zero. */
      void *fn = (void *) eglGetProcAddress("glStartTilingQCOM");
      printf("%-26s %s\n", "glStartTilingQCOM", fn ? "answered" : "NULL");
      if (fn) {
         /* And what it raises when it is called. Mesa's own answer for a
          * function it does not implement is the dispatch table's no-op, and
          * that raises GL_INVALID_OPERATION -- a phone that really has the
          * extension raises nothing at all. */
         typedef void (*PFNGLSTARTTILINGQCOMPROC)(GLuint x, GLuint y, GLuint width,
                                                   GLuint height, GLbitfield preserveMask);
         GLenum err;

         glGetError(); /* clear anything already queued */
         ((PFNGLSTARTTILINGQCOMPROC) fn)(0, 0, 0, 0, 0);
         err = glGetError();
         printf("%-26s %s\n", "glStartTilingQCOM error",
                err == GL_NO_ERROR ? "none" : "raised");
      }
   }

   {
      /* The control: a name no drirc advertises. It must stay NULL, so
       * pointer-based feature detection keeps working -- a stub for every
       * unknown name would say "supported" for everything. */
      void *fn = (void *) eglGetProcAddress("glNotAnExtensionQCOM");
      printf("%-26s %s\n", "glNotAnExtensionQCOM", fn ? "answered" : "NULL");
   }

   eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
   eglDestroyContext(dpy, ctx);
   eglTerminate(dpy);
   return 0;
}
