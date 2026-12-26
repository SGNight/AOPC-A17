/* The JNI bridge: the model's API as the Kotlin side sees it.
 *
 * This is the only file that knows what a JNIEnv is. Everything it does is a call into
 * aopc_model.c, which is plain C and can be built and run on the host.
 *
 * The names are the ones the JVM looks for: Java_com_aopc_keymapper_NativeModel_<method>. The
 * Kotlin object is com.aopc.keymapper.NativeModel, and its external functions are static, so
 * the symbol is the plain one.
 *
 * It is C and not C++ because an app's library on this tree cannot use the C++ runtime: the
 * NDK sysroot Soong generates carries a stub of it, and an app's linker namespace cannot see
 * the platform's own libc++.so. A library that needs nothing but libc loads everywhere.
 */

#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "aopc_model.h"

/* The model text, as a C string. */
static char* model_text(JNIEnv* env, jstring model, size_t* out_len) {
    const char* chars;
    char* copy;
    size_t len;
    if (model == NULL) {
        *out_len = 0;
        return NULL;
    }
    chars = (*env)->GetStringUTFChars(env, model, NULL);
    if (chars == NULL) {
        *out_len = 0;
        return NULL;
    }
    /* The length in BYTES, and measured from the buffer itself.
     *
     * The JNI specification says GetStringUTFLength is the length of the string in the
     * encoding GetStringUTFChars hands back, and on this tree's ART it is: both numbers
     * come out of the same expression in runtime/jni/jni_internal.cc. So the unit count
     * used as a byte count was not truncating the text -- this is not a bug fix, it is
     * the removal of an assumption.
     *
     * The assumption is worth removing. ART emits standard UTF-8 with four-byte
     * sequences for the characters outside the basic plane, which is against the JNI
     * specification, and the specification asks for the MODIFIED UTF-8 length instead.
     * The two rules give different numbers for the same string -- six bytes and four --
     * so a runtime that followed the specification on one call and not on the other
     * would hand this a length that is longer than the buffer it gave out, and the
     * copy would read past the end of it. Measuring the buffer cannot read past the end
     * of the buffer.
     *
     * The text is numbers, spaces and newlines, so it holds no NUL and the length is
     * exact: modified UTF-8 encodes a NUL as two bytes, so a text that had one would
     * still measure correctly. */
    len = strlen(chars);
    copy = (char*)malloc(len + 1);
    if (copy == NULL) {
        (*env)->ReleaseStringUTFChars(env, model, chars);
        *out_len = 0;
        return NULL;
    }
    memcpy(copy, chars, len);
    copy[len] = '\0';
    (*env)->ReleaseStringUTFChars(env, model, chars);
    *out_len = len;
    return copy;
}

JNIEXPORT jstring JNICALL
Java_com_aopc_keymapper_NativeModel_spec(JNIEnv* env, jclass cls, jstring model) {
    /* The records and the points are both malloc'd and neither is on the stack: a layout
     * of a thousand controls may hold ten points each, and the two arrays are then a
     * hundred and fifteen thousand bytes and a hundred and twenty thousand -- together a
     * quarter of the JNI thread's own stack. */
    aopc_record* records = (aopc_record*)malloc(sizeof(aopc_record) * AOPC_MAX_RECORDS);
    aopc_point* points = (aopc_point*)malloc(sizeof(aopc_point) * AOPC_MAX_POINTS);
    size_t len = 0;
    size_t count;
    size_t point_count = 0;
    size_t needed;
    int truncated = 0;
    char* text;
    char* spec;
    jstring out;
    (void)cls;
    if (records == NULL || points == NULL) {
        free(records);
        free(points);
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/RuntimeException"),
                         "out of memory");
        return NULL;
    }
    text = model_text(env, model, &len);
    if (text == NULL) {
        free(records);
        free(points);
        return (*env)->NewStringUTF(env, "");
    }
    count = aopc_parse_model(text, len, records, AOPC_MAX_RECORDS, points, AOPC_MAX_POINTS,
                             &point_count, &truncated);
    free(text);
    if (truncated) {
        /* The layout does not fit: the engine would read a truncated one, and the player
         * would get a layout they did not write. A loud failure beats that. A layout of
         * exactly AOPC_MAX_RECORDS does fit, and is not refused. */
        free(records);
        free(points);
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/RuntimeException"),
                         "the layout has more controls than the mapper can carry");
        return NULL;
    }
    needed = aopc_write_spec(records, count, points, point_count, NULL, 0);
    spec = (char*)malloc(needed);
    if (spec == NULL) {
        free(records);
        free(points);
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/RuntimeException"),
                         "out of memory");
        return NULL;
    }
    aopc_write_spec(records, count, points, point_count, spec, needed);
    out = (*env)->NewStringUTF(env, spec);
    free(spec);
    free(records);
    free(points);
    return out;
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_sensitivityValue(JNIEnv* env, jclass cls, jint position) {
    (void)env;
    (void)cls;
    return aopc_sensitivity_value(position);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_sensitivityPosition(JNIEnv* env, jclass cls, jdouble value) {
    (void)env;
    (void)cls;
    return aopc_sensitivity_position(value);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_systemValue(JNIEnv* env, jclass cls, jint position) {
    (void)env;
    (void)cls;
    return aopc_system_value(position);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_systemPosition(JNIEnv* env, jclass cls, jdouble value) {
    (void)env;
    (void)cls;
    return aopc_system_position(value);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_systemSteps(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_system_steps();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_pandaSystemMultiplier(JNIEnv* env, jclass cls,
                                                           jdouble offset) {
    (void)env;
    (void)cls;
    return aopc_panda_system_multiplier(offset);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_intervalPosition(JNIEnv* env, jclass cls, jint ms) {
    (void)env;
    (void)cls;
    return aopc_interval_position(ms);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_intervalValue(JNIEnv* env, jclass cls, jint position) {
    (void)env;
    (void)cls;
    return aopc_interval_value(position);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_intervalMin(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_interval_min();
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_intervalSteps(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_interval_steps();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_sensMin(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_sens_min();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_sensMax(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_sens_max();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_systemMin(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_system_min();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_systemMax(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_system_max();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_panMin(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_pan_min();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_panMax(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_pan_max();
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_panSteps(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    return aopc_pan_steps();
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_physicalSensitivity(JNIEnv* env, jclass cls, jdouble screenDpi,
                                                        jint mouseDpi) {
    (void)env;
    (void)cls;
    return aopc_physical(screenDpi, mouseDpi);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_clamp(JNIEnv* env, jclass cls, jdouble value, jdouble low,
                                           jdouble high) {
    (void)env;
    (void)cls;
    return aopc_clamp(value, low, high);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_panRoomXArea(JNIEnv* env, jclass cls, jdouble x, jdouble w) {
    (void)env;
    (void)cls;
    return aopc_pan_room_x_area(x, w);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_panRoomYArea(JNIEnv* env, jclass cls, jdouble y, jdouble h) {
    (void)env;
    (void)cls;
    return aopc_pan_room_y_area(y, h);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_panWPosition(JNIEnv* env, jclass cls, jdouble w) {
    (void)env;
    (void)cls;
    return aopc_pan_w_position(w);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_panWValue(JNIEnv* env, jclass cls, jint position) {
    (void)env;
    (void)cls;
    return aopc_pan_w_value(position);
}

JNIEXPORT jint JNICALL
Java_com_aopc_keymapper_NativeModel_panHPosition(JNIEnv* env, jclass cls, jdouble h) {
    (void)env;
    (void)cls;
    return aopc_pan_h_position(h);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_panHValue(JNIEnv* env, jclass cls, jint position) {
    (void)env;
    (void)cls;
    return aopc_pan_h_value(position);
}

JNIEXPORT jdouble JNICALL
Java_com_aopc_keymapper_NativeModel_radiusFor(JNIEnv* env, jclass cls, jdouble sizeDp, jdouble density,
                                               jdouble screenSpan) {
    (void)env;
    (void)cls;
    return aopc_radius_for(sizeDp, density, screenSpan);
}
