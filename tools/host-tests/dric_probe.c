/*
 * Mesa's own drirc parser, run on the host.
 *
 * Why: the app writes a drirc, and the question that matters is not "is the XML well
 * formed" but "is this what Mesa will read". The only honest way to answer that is to
 * let Mesa read it. This program is Mesa's parser -- src/util/xmlconfig.c, compiled from
 * the tree -- with the same shape as Mesa's own test (src/util/tests/xmlconfig.cpp):
 * driInjectExecName() for the process, driParseOptionInfo() for the option list and
 * driParseConfigFiles() for the files.
 *
 * It prints what Mesa ended up with, one "name=value" per line, so a test can compare it
 * with what the app meant to write.
 *
 *   usage: dric_probe <config-dir> <exec-name>
 *
 * The directory is the one Mesa reads: every "*.conf" in it, in alphabetical order. Mesa's
 * warnings ("illegal option value") go to stderr, which is where a test looks for them.
 */

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <driconf.h>

#include "util/xmlconfig.h"
#include "util/os_misc.h"

#define ARRAY_SIZE(a) (sizeof(a) / sizeof((a)[0]))

int
main(int argc, char **argv)
{
   const char *dir;
   const char *exec;
   driOptionDescription driconf[] = {
      DRI_CONF_SECTION_MISCELLANEOUS
      DRI_CONF_OPT_S_NODEF(force_gl_vendor, "The vendor string the application is told")
      DRI_CONF_OPT_S_NODEF(force_gl_renderer, "The renderer string the application is told")
      DRI_CONF_FORCE_GL_VERSION_SUFFIX()
      DRI_CONF_OPT_I(force_gles_version, 0, 0, 99, "The OpenGL ES version the application is told")
      DRI_CONF_OPT_I(force_glsl_version, 0, 0, 999, "The GLSL version used for a shader with no #version")
      DRI_CONF_OPT_S_NODEF(mesa_extension_override, "The extensions the application is given")
      /* The port's own options (Mesa patch 0020 and 0021).  A parser that does
       * not know an option drops it, so a probe that did not declare these
       * could not see what the port's Mesa reads: the file under test would
       * come back with the option missing, and a test would blame the file
       * (measured 2026-11-29: the shipped drirc's force_gl_extensions came
       * back empty, and the test still asserted on mesa_extension_override).
       */
      DRI_CONF_FORCE_GL_EXTENSIONS()
      DRI_CONF_FORCE_EGL_VERSION()
   };
   driOptionCache info;
   driOptionCache cache;
   driOptionCache cache_nofilter;
   driConfigFileParseParams params = { .driverName = "dri2" };

   if (argc < 3) {
      fprintf(stderr, "usage: %s <config-dir> <exec-name>\n", argv[0]);
      return 2;
   }
   dir = argv[1];
   exec = argv[2];

   /* The process Mesa is pretending to be. */
   driInjectExecName(exec);

   /* The options the port's driver knows, with the ranges the driver declares. */
   driParseOptionInfo(&info, driconf, ARRAY_SIZE(driconf));

   /* The files. Mesa reads the ones in the directory, in alphabetical order, and the
    * later one wins for the option it names.
    */
   setenv("DRIRC_CONFIGDIR", dir, 1);
   driParseConfigFiles(&cache, &info, &params);

   printf("force_gl_vendor=%s\n", driQueryOptionstr(&cache, "force_gl_vendor"));
   printf("force_gl_renderer=%s\n", driQueryOptionstr(&cache, "force_gl_renderer"));
   printf("force_gl_version_suffix=%s\n",
          driQueryOptionstr(&cache, "force_gl_version_suffix"));
   printf("force_gles_version=%d\n", driQueryOptioni(&cache, "force_gles_version"));
   printf("force_glsl_version=%d\n", driQueryOptioni(&cache, "force_glsl_version"));
   printf("mesa_extension_override=%s\n",
          driQueryOptionstr(&cache, "mesa_extension_override"));
   printf("force_gl_extensions=%s\n",
          driQueryOptionstr(&cache, "force_gl_extensions"));
   printf("force_egl_version=%s\n",
          driQueryOptionstr(&cache, "force_egl_version"));

   /* The same files, read the way libEGL reads them.
    *
    * libEGL has no driver name, no kernel driver name, no device name and no screen
    * number to give, so its parse reads every <device> section, whatever it names.
    * This second parse is that one, and the options it ends up with are printed with
    * a "filters_off_" prefix so a test can compare the two sides: they must agree on
    * a conf that names no driver, and the EGL side must read a conf the GL side
    * filtered out.
    */
   {
      driConfigFileParseParams nop = { .driverName = "dri2", .ignoreDeviceFilters = true };
      driParseConfigFiles(&cache_nofilter, &info, &nop);
      printf("filters_off_force_gl_vendor=%s\n",
             driQueryOptionstr(&cache_nofilter, "force_gl_vendor"));
      printf("filters_off_force_gl_renderer=%s\n",
             driQueryOptionstr(&cache_nofilter, "force_gl_renderer"));
      printf("filters_off_mesa_extension_override=%s\n",
             driQueryOptionstr(&cache_nofilter, "mesa_extension_override"));
      driDestroyOptionCache(&cache_nofilter);
   }

   driDestroyOptionCache(&cache);
   driDestroyOptionInfo(&info);
   return 0;
}
