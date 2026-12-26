/*
 * A stand-in for bionic's <async_safe/log.h>, for the host build.
 *
 * The reader's warnings go through async_safe_format_log; the test implements
 * it and keeps every line, so the test can ask whether a warning was said.
 */
#ifndef AOPC_SHIM_ASYNC_SAFE_LOG_H
#define AOPC_SHIM_ASYNC_SAFE_LOG_H

int async_safe_format_log(int priority, const char* tag, const char* fmt, ...);

#endif /* AOPC_SHIM_ASYNC_SAFE_LOG_H */
