#!/usr/bin/env python3
"""Filter a candidate GL extension list by what the platform loader can answer.

The port advertises a GL extension list that a real Adreno driver would
report.  An advertised extension is a promise: a game that sees the name
looks the extension's entry point up with eglGetProcAddress and calls it.
On Android the platform's own loader owns eglGetProcAddress
(`/system/lib64/libGLESv2.so`, `frameworks/native/opengl/libs/EGL/
egl_platform_entries.cpp`: `findProcAddress()` -> `findBuiltinWrapper()`),
so the name resolves to the loader's own stub -- or to nothing at all.
A name the loader does not know is a NULL pointer, and a call through it
is a jump to address zero.

That is not hypothetical.  Advertising `GL_ARM_shader_framebuffer_fetch`
gave Free Fire Max a NULL pointer and a guest that jumped to `pc 0x4`, in
three runs out of three (2026-11-21; `docs/log.md`, and the drirc's own
comment).

The rule this tool applies, per candidate name:

  * a name that defines NO functions is SAFE -- it cannot produce a NULL
    entry point;
  * a name whose functions are ALL exported by the platform loader is SAFE;
  * a name with at least one function the loader does not export is DROP,
    with the reason `the loader exports no <first missing function>`.

Every standard family (GL_ARB_*, GL_EXT_*, GL_KHR_*, GL_OES_*, GL_ES_*) is
SAFE by the measured fact that the platform loader exports the whole
Khronos registry with its own stubs.  The vendor families are the ones
that need checking, and their entry points are in the table below.

Usage:

    gl-extension-safety.py CANDIDATES SYMBOLS

CANDIDATES is a file with one extension name per line.  Blank lines and
lines starting with `#` are skipped, so the filtered list this tool
produces can be fed back into it.  SYMBOLS is the loader's exported names,
as `llvm-nm -D --defined-only` prints them:

    adb -s 192.168.0.3:33445 pull /system/lib64/libGLESv2.so /tmp/libGLESv2.so
    <ndk>/bin/llvm-nm -D --defined-only /tmp/libGLESv2.so > /tmp/libGLESv2.symbols

The tool prints one line per candidate on stdout, `SAFE <name>` or
`DROP <name> <reason>`, and a summary on stderr.  It never shells out to
adb: it reads the two files it is given.

The table's source is the Khronos registry (`xml/gl.xml`, the `<command>`
entries of each `<extension>`), for the vendor families GL_QCOM_*, GL_ARM_*,
GL_AMD_* and GL_MESA_*, plus the other vendor families the a real mobile device capture
carries (GL_NV_*, GL_OVR_*, GL_IMG_*, GL_ANDROID_*).  A vendor name the
table does not know is DROPed: the tool cannot check an entry point it has
never heard of, and the loader answers no name it does not know either.

SPDX-License-Identifier: Apache-2.0
"""

import argparse
import sys

# The families the platform loader covers with its own stubs: the whole
# Khronos registry is exported by /system/lib64/libGLESv2.so, so a name in
# one of these families cannot resolve to a NULL entry point.
STANDARD_FAMILIES = ("ARB", "EXT", "KHR", "OES", "ES")

# The vendor families, and the entry points each extension makes reachable.
# The empty tuple means the extension defines no function at all, which is
# why it is safe.
#
# The two GL_ARM_shader_framebuffer_fetch* names were the port's measured
# exception: the Khronos registry lists no command for either (they are a
# GLSL feature), but a game that sees the name resolves the family's entry
# point and calls it -- and the loader exported no ARM entry point at all,
# so that call was a NULL (measured 2026-11-21, Free Fire Max, three runs
# out of three, the guest jumped to pc 0x4).
#
# They are SAFE now, and the table says so: the loader exports
# glShaderFramebufferFetchARM and glShaderFramebufferFetchDepthStencilARM
# (patch 0034 -- the declarations, with the default visibility, that put the
# names in the library's export table; measured 2026-12-03, 850 exported
# names where there were 846).  The same goes for the two GL_OVR_multiview
# names, whose "named" entry points the loader did not export either.
#
# The table is the check and the snapshot is the truth: a name whose
# functions the loader does not export is DROPed, and the loader's exported
# names come from docs/games-debugging/data/loader-exports.txt.  Re-run the
# filter after a change to the loader's exports -- the Mali profiles carry
# exactly these four names.
VENDOR_EXTENSIONS = {
    "GL_AMD_blend_minmax_factor": (),
    "GL_AMD_compressed_3DC_texture": (),
    "GL_AMD_compressed_ATC_texture": (),
    "GL_AMD_conservative_depth": (),
    "GL_AMD_debug_output": ("glDebugMessageEnableAMD", "glDebugMessageInsertAMD", "glDebugMessageCallbackAMD", "glGetDebugMessageLogAMD"),
    "GL_AMD_depth_clamp_separate": (),
    "GL_AMD_draw_buffers_blend": ("glBlendFuncIndexedAMD", "glBlendFuncSeparateIndexedAMD", "glBlendEquationIndexedAMD", "glBlendEquationSeparateIndexedAMD"),
    "GL_AMD_framebuffer_multisample_advanced": ("glRenderbufferStorageMultisampleAdvancedAMD", "glNamedRenderbufferStorageMultisampleAdvancedAMD"),
    "GL_AMD_framebuffer_sample_positions": ("glFramebufferSamplePositionsfvAMD", "glNamedFramebufferSamplePositionsfvAMD", "glGetFramebufferParameterfvAMD", "glGetNamedFramebufferParameterfvAMD"),
    "GL_AMD_gcn_shader": (),
    "GL_AMD_gpu_shader_half_float": (),
    "GL_AMD_gpu_shader_int16": (),
    "GL_AMD_gpu_shader_int64": ("glUniform1i64NV", "glUniform2i64NV", "glUniform3i64NV", "glUniform4i64NV", "glUniform1i64vNV", "glUniform2i64vNV", "glUniform3i64vNV", "glUniform4i64vNV", "glUniform1ui64NV", "glUniform2ui64NV", "glUniform3ui64NV", "glUniform4ui64NV", "glUniform1ui64vNV", "glUniform2ui64vNV", "glUniform3ui64vNV", "glUniform4ui64vNV", "glGetUniformi64vNV", "glGetUniformui64vNV", "glProgramUniform1i64NV", "glProgramUniform2i64NV", "glProgramUniform3i64NV", "glProgramUniform4i64NV", "glProgramUniform1i64vNV", "glProgramUniform2i64vNV", "glProgramUniform3i64vNV", "glProgramUniform4i64vNV", "glProgramUniform1ui64NV", "glProgramUniform2ui64NV", "glProgramUniform3ui64NV", "glProgramUniform4ui64NV", "glProgramUniform1ui64vNV", "glProgramUniform2ui64vNV", "glProgramUniform3ui64vNV", "glProgramUniform4ui64vNV"),
    "GL_AMD_interleaved_elements": ("glVertexAttribParameteriAMD",),
    "GL_AMD_multi_draw_indirect": ("glMultiDrawArraysIndirectAMD", "glMultiDrawElementsIndirectAMD"),
    "GL_AMD_name_gen_delete": ("glGenNamesAMD", "glDeleteNamesAMD", "glIsNameAMD"),
    "GL_AMD_occlusion_query_event": ("glQueryObjectParameteruiAMD",),
    "GL_AMD_performance_monitor": ("glGetPerfMonitorGroupsAMD", "glGetPerfMonitorCountersAMD", "glGetPerfMonitorGroupStringAMD", "glGetPerfMonitorCounterStringAMD", "glGetPerfMonitorCounterInfoAMD", "glGenPerfMonitorsAMD", "glDeletePerfMonitorsAMD", "glSelectPerfMonitorCountersAMD", "glBeginPerfMonitorAMD", "glEndPerfMonitorAMD", "glGetPerfMonitorCounterDataAMD"),
    "GL_AMD_pinned_memory": (),
    "GL_AMD_program_binary_Z400": (),
    "GL_AMD_query_buffer_object": (),
    "GL_AMD_sample_positions": ("glSetMultisamplefvAMD",),
    "GL_AMD_seamless_cubemap_per_texture": (),
    "GL_AMD_shader_atomic_counter_ops": (),
    "GL_AMD_shader_ballot": (),
    "GL_AMD_shader_explicit_vertex_parameter": (),
    "GL_AMD_shader_gpu_shader_half_float_fetch": (),
    "GL_AMD_shader_image_load_store_lod": (),
    "GL_AMD_shader_stencil_export": (),
    "GL_AMD_shader_trinary_minmax": (),
    "GL_AMD_sparse_texture": ("glTexStorageSparseAMD", "glTextureStorageSparseAMD"),
    "GL_AMD_stencil_operation_extended": ("glStencilOpValueAMD",),
    "GL_AMD_texture_gather_bias_lod": (),
    "GL_AMD_texture_texture4": (),
    "GL_AMD_transform_feedback3_lines_triangles": (),
    "GL_AMD_transform_feedback4": (),
    "GL_AMD_vertex_shader_layer": (),
    "GL_AMD_vertex_shader_tessellator": ("glTessellationFactorAMD", "glTessellationModeAMD"),
    "GL_AMD_vertex_shader_viewport_index": (),
    "GL_ANDROID_extension_pack_es31a": (),
    "GL_ARM_mali_program_binary": (),
    "GL_ARM_mali_shader_binary": (),
    "GL_ARM_rgba8": (),
    "GL_ARM_shader_core_properties": ("glMaxActiveShaderCoresARM",),
    "GL_ARM_shader_framebuffer_fetch": ("glShaderFramebufferFetchARM",),
    "GL_ARM_shader_framebuffer_fetch_depth_stencil": ("glShaderFramebufferFetchDepthStencilARM",),
    "GL_ARM_texture_unnormalized_coordinates": (),
    "GL_IMG_texture_filter_cubic": (),
    "GL_MESA_bgra": (),
    "GL_MESA_framebuffer_flip_x": (),
    "GL_MESA_framebuffer_flip_y": ("glFramebufferParameteriMESA", "glGetFramebufferParameterivMESA"),
    "GL_MESA_framebuffer_swap_xy": (),
    "GL_MESA_map_buffer_client_pointer": ("glAddClientPointerRangeMESA", "glReleaseClientPointerRangeMESA"),
    "GL_MESA_pack_invert": (),
    "GL_MESA_program_binary_formats": (),
    "GL_MESA_resize_buffers": ("glResizeBuffersMESA",),
    "GL_MESA_sampler_objects": ("glGenSamplers", "glDeleteSamplers", "glIsSampler", "glBindSampler", "glSamplerParameteri", "glSamplerParameteriv", "glSamplerParameterf", "glSamplerParameterfv", "glGetSamplerParameteriv", "glGetSamplerParameterfv"),
    "GL_MESA_shader_integer_functions": (),
    "GL_MESA_texture_const_bandwidth": (),
    "GL_MESA_tile_raster_order": (),
    "GL_MESA_window_pos": ("glWindowPos2dMESA", "glWindowPos2dvMESA", "glWindowPos2fMESA", "glWindowPos2fvMESA", "glWindowPos2iMESA", "glWindowPos2ivMESA", "glWindowPos2sMESA", "glWindowPos2svMESA", "glWindowPos3dMESA", "glWindowPos3dvMESA", "glWindowPos3fMESA", "glWindowPos3fvMESA", "glWindowPos3iMESA", "glWindowPos3ivMESA", "glWindowPos3sMESA", "glWindowPos3svMESA", "glWindowPos4dMESA", "glWindowPos4dvMESA", "glWindowPos4fMESA", "glWindowPos4fvMESA", "glWindowPos4iMESA", "glWindowPos4ivMESA", "glWindowPos4sMESA", "glWindowPos4svMESA"),
    "GL_MESA_ycbcr_texture": (),
    "GL_NV_shader_noperspective_interpolation": (),
    "GL_OVR_multiview": ("glFramebufferTextureMultiviewOVR", "glNamedFramebufferTextureMultiviewOVR"),
    "GL_OVR_multiview2": (),
    "GL_OVR_multiview_multisampled_render_to_texture": ("glFramebufferTextureMultisampleMultiviewOVR", "glNamedFramebufferTextureMultisampleMultiviewOVR"),
    "GL_QCOM_YUV_texture_gather": (),
    "GL_QCOM_alpha_test": ("glAlphaFuncQCOM",),
    "GL_QCOM_binning_control": (),
    "GL_QCOM_driver_control": ("glGetDriverControlsQCOM", "glGetDriverControlStringQCOM", "glEnableDriverControlQCOM", "glDisableDriverControlQCOM"),
    "GL_QCOM_extended_get": ("glExtGetTexturesQCOM", "glExtGetBuffersQCOM", "glExtGetRenderbuffersQCOM", "glExtGetFramebuffersQCOM", "glExtGetTexLevelParameterivQCOM", "glExtTexObjectStateOverrideiQCOM", "glExtGetTexSubImageQCOM", "glExtGetBufferPointervQCOM"),
    "GL_QCOM_extended_get2": ("glExtGetShadersQCOM", "glExtGetProgramsQCOM", "glExtIsProgramBinaryQCOM", "glExtGetProgramBinarySourceQCOM"),
    "GL_QCOM_frame_extrapolation": ("glExtrapolateTex2DQCOM",),
    "GL_QCOM_framebuffer_foveated": ("glFramebufferFoveationConfigQCOM", "glFramebufferFoveationParametersQCOM"),
    "GL_QCOM_motion_estimation": ("glTexEstimateMotionQCOM", "glTexEstimateMotionRegionsQCOM"),
    "GL_QCOM_perfmon_global_mode": (),
    "GL_QCOM_render_sRGB_R8_RG8": (),
    "GL_QCOM_render_shared_exponent": (),
    "GL_QCOM_shader_framebuffer_fetch_noncoherent": ("glFramebufferFetchBarrierQCOM",),
    "GL_QCOM_shader_framebuffer_fetch_rate": (),
    "GL_QCOM_shading_rate": ("glShadingRateQCOM",),
    "GL_QCOM_texture_foveated": ("glTextureFoveationParametersQCOM",),
    "GL_QCOM_texture_foveated2": (),
    "GL_QCOM_texture_foveated_subsampled_layout": (),
    "GL_QCOM_texture_lod_bias": (),
    "GL_QCOM_tiled_rendering": ("glStartTilingQCOM", "glEndTilingQCOM"),
    "GL_QCOM_writeonly_rendering": (),
    "GL_QCOM_ycbcr_degamma": (),
}

# A vendor name the table has never heard of.  The tool cannot check an
# entry point it does not know, and the loader answers no name it does not
# know either, so the name is dropped rather than advertised blind.
UNKNOWN_REASON = "the loader exports no entry point the tool knows to check"


def read_candidates(path):
    """The candidate names, in the order the file lists them."""
    names = []
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            names.append(line)
    return names


def read_exports(path):
    """The exported names of the loader, from `llvm-nm -D --defined-only`.

    Comment lines are skipped, exactly as the candidate list's are.  They
    have to be: the parser takes the LAST field of a line, so a header
    that ends a sentence with a symbol name would put that name into the
    export set -- and the filter would then say SAFE for an extension
    whose entry point the loader does not have, which is the one thing it
    exists to prevent.
    """
    exports = set()
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            fields = line.split()
            if not fields:
                continue
            name = fields[-1]
            # A versioned symbol prints as `name@@VERSION`.
            name = name.split("@")[0]
            if name:
                exports.add(name)
    return exports


def family(name):
    """The vendor family of an extension name, or None for a standard one."""
    parts = name.split("_")
    if len(parts) < 2:
        return None
    if parts[1] in STANDARD_FAMILIES:
        return None
    return parts[1]


def verdict(name, exports):
    """(SAFE, None) or (DROP, reason) for one candidate name."""
    fam = family(name)
    if fam is None:
        # A standard family: the loader exports the whole Khronos registry
        # with its own stubs, so the name cannot resolve to a NULL.
        return ("SAFE", None)
    if name not in VENDOR_EXTENSIONS:
        return ("DROP", UNKNOWN_REASON)
    functions = VENDOR_EXTENSIONS[name]
    if not functions:
        # No function at all: there is no entry point that could be NULL.
        return ("SAFE", None)
    for function in functions:
        if function not in exports:
            return ("DROP", "the loader exports no %s" % function)
    return ("SAFE", None)


def main(argv):
    parser = argparse.ArgumentParser(
        description="Filter a candidate GL extension list by the platform "
                    "loader's exported entry points.")
    parser.add_argument("candidates",
                        help="file with one extension name per line")
    parser.add_argument("symbols",
                        help="the loader's exported names, as llvm-nm prints them")
    args = parser.parse_args(argv)

    try:
        candidates = read_candidates(args.candidates)
        exports = read_exports(args.symbols)
    except OSError as err:
        print("gl-extension-safety: %s" % err, file=sys.stderr)
        return 2

    safe = 0
    dropped = 0
    for name in candidates:
        state, reason = verdict(name, exports)
        if state == "SAFE":
            safe += 1
            print("SAFE %s" % name)
        else:
            dropped += 1
            print("DROP %s %s" % (name, reason))

    print("gl-extension-safety: %d candidates, %d SAFE, %d DROP"
          % (len(candidates), safe, dropped), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
