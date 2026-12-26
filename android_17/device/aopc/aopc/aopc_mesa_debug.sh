#!/system/bin/sh
#
# Mesa debug knobs, set and unset as Android system properties.
#
#     aopc_mesa_debug.sh on [glsl-mode]    glsl-mode: dump_on_error (default),
#                                          dump, log, source, off
#     aopc_mesa_debug.sh off
#     aopc_mesa_debug.sh status
#
# Mesa on Android reads these from properties, not from the environment.
# src/util/os_misc.c:os_get_android_option() takes the option name, lowercases
# it, turns every '_' into '.', prefixes "mesa." unless the name already
# starts with "MESA_", and then searches, in this order:
#
#     debug.<key>   vendor.<key>   <key>
#
# So MESA_DEBUG becomes debug.mesa.debug, MESA_GLSL becomes debug.mesa.glsl,
# and NVK_DEBUG (no MESA_ prefix) becomes debug.mesa.nvk.debug.
#
# The properties are GLOBAL. There is no per-app scoping: the next process
# that creates a GL context picks them up, so turn them off when the run is
# over or every app pays for the logging.
#
# What each knob actually does in Mesa 26.2.6:
#
#   debug.mesa.debug          MESA_DEBUG. In a RELEASE build (which is what
#                             ships -- meson.build sets b_ndebug=if-release,
#                             so -DNDEBUG is on) src/util/log.c:205 turns
#                             mesa_log_if_debug() on for ANY value that does
#                             not contain the string "silent". This is the
#                             switch that makes the logcat tag "Mesa" say
#                             anything at all.
#   debug.mesa.glsl           MESA_GLSL. src/mesa/main/shaderapi.c:129 reads
#                             it: "dump_on_error" dumps the shader that
#                             failed to compile, "dump" dumps EVERY shader
#                             (very loud), "log" writes shaders to files in
#                             the process's CWD -- on Android that is "/", so
#                             it is useless -- and "source" dumps the GLSL
#                             source instead of the NIR.
#   debug.mesa.log.level      MESA_LOG_LEVEL. One of error, warning, info,
#                             debug (src/util/log.c:92 level_from_str).
#                             The release default is info.
#   debug.mesa.nvk.debug      NVK_DEBUG, for the NVIDIA Vulkan driver.
#   debug.mesa.zink.debug     ZINK_DEBUG, for the zink GL-on-Vulkan driver.
#   debug.mesa.nir.debug      NIR_DEBUG, for the NIR compiler.
#
# THE ONE THING THIS CANNOT DO: MESA_GLSL=errors (and the _mesa_debug() text
# behind it) is compiled out of a release build. src/mesa/main/errors.c:312
# puts _mesa_debug() itself behind #ifndef NDEBUG, so there is nothing left
# to print. The property route above still dumps the shader that failed, but
# not Mesa's own error text. For that, build Mesa with MESA_DEBUG_BUILD=1
# (tools/build-mesa.sh) and push the result onto the device by hand.
#
# Reading the output:
#
#     adb logcat -s Mesa
#
# The tag is the literal string "Mesa" (src/util/log.c:225), not "mesa" and
# not the app's own tag. Shader dumps go to stdout, which Android redirects
# into logcat under the tag "stdout", so read both.

TAG=AOPCMesa

# The properties this script owns. debug.mesa.shader.cache.* belongs to
# aopc_seed.sh and is NOT touched here -- clearing the shader cache path would
# silently disable the on-disk cache.
#
# debug.mesa.drirc.configdir is a leftover from the old two-config setup, when
# a copy of the GL-spoofing config lived in /data/aopc/dric and Mesa was
# pointed at it. Nothing sets it any more. A non-empty value is dangerous:
# xmlconfig.c REPLACES SYSCONFDIR instead of merging it, so Mesa would read
# that directory instead of /system/etc/drirc and every game would be silently
# unspoofed. It is therefore cleared here and reported in the status output.
MESA_PROPS="debug.mesa.debug debug.mesa.glsl debug.mesa.log.level \
debug.mesa.nvk.debug debug.mesa.zink.debug debug.mesa.nir.debug \
debug.mesa.nak.debug debug.mesa.log debug.mesa.log.file \
debug.mesa.shader.capture.path"

status() {
    for p in $MESA_PROPS; do
        echo "$p = [$(getprop $p)]"
    done
    dric=$(getprop debug.mesa.drirc.configdir)
    echo "debug.mesa.drirc.configdir = [$dric]"
    if [ -n "$dric" ]; then
        echo "  WARNING: Mesa is pointed at $dric, NOT /system/etc/drirc."
        echo "  xmlconfig.c replaces SYSCONFDIR instead of merging it, so every"
        echo "  game is silently unspoofed. Clear it: setprop debug.mesa.drirc.configdir \"\""
    fi

    # The config that is in force, in the order Mesa reads it.
    echo "--- the drirc ---"
    echo "/system/etc/drirc (the port's defaults):"
    ls -l /system/etc/drirc 2>/dev/null || echo "  (not there)"
    echo "/storage/emulated/0/aopc (the person's own copy):"
    ls -l /storage/emulated/0/aopc 2>/dev/null || echo "  (not there)"
    echo "/data/aopc/dric (the copy Mesa parses):"
    ls -l /data/aopc/dric 2>/dev/null || echo "  (not there)"
}

case "${1:-status}" in
on)
    # dump_on_error is the useful default: silent until a shader fails, then
    # the shader that failed is in the log. "dump" spams every shader in the
    # system and is only for a bisect.
    glsl="${2:-dump_on_error}"
    case "$glsl" in
    dump_on_error|dump|log|source) ;;
    off) glsl="" ;;
    *) echo "unknown glsl mode: $glsl" >&2; exit 1 ;;
    esac

    setprop debug.mesa.debug 1
    setprop debug.mesa.log.level debug
    if [ -n "$glsl" ]; then
        setprop debug.mesa.glsl "$glsl"
    else
        setprop debug.mesa.glsl ""
    fi
    log -t "$TAG" "mesa debug on (glsl=$glsl)"
    ;;
off)
    # An empty value is NOT a delete here: init's PropertySet()
    # (system/core/init/property_service.cpp:378) calls
    # __system_property_update(pi, "", 0), so the property still exists, it
    # just holds an empty string. That is enough for Mesa, because
    # os_get_android_option() reads it with __system_property_get() and
    # treats a zero-length return as "not set" (src/util/os_misc.c). An empty
    # value is also legal -- IsLegalPropertyValue() (system/core/init/util.cpp:406)
    # only rejects values that are too long or not UTF-8.
    for p in $MESA_PROPS; do
        setprop "$p" ""
    done
    # Leftover from the old two-config setup; see the comment above. Clearing it
    # puts /system/etc/drirc back in charge.
    setprop debug.mesa.drirc.configdir ""
    log -t "$TAG" "mesa debug off"
    ;;
status)
    status
    ;;
*)
    echo "usage: $0 on [dump_on_error|dump|log|source|off] | off | status" >&2
    exit 1
    ;;
esac
