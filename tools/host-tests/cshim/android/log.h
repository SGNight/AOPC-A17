/*
 * A stand-in for Android's <android/log.h>, for the host build.
 *
 * The identity reader logs through async_safe_format_log; the levels are the
 * only thing the reader uses from this header.
 */
#ifndef AOPC_SHIM_ANDROID_LOG_H
#define AOPC_SHIM_ANDROID_LOG_H

#define ANDROID_LOG_VERBOSE 2
#define ANDROID_LOG_DEBUG   3
#define ANDROID_LOG_INFO    4
#define ANDROID_LOG_WARN    5
#define ANDROID_LOG_ERROR   6

#endif /* AOPC_SHIM_ANDROID_LOG_H */
