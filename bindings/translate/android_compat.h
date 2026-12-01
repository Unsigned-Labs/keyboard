// Force-included into CTranslate2 on Android: bionic has no pthread_setaffinity_np, which
// CTranslate2's thread pool references for optional CPU pinning. The app never requests
// pinning (inter_threads 1, no affinity); this maps the call onto sched_setaffinity.
#pragma once
#if defined(__ANDROID__) && defined(__cplusplus)
#include <pthread.h>
#include <errno.h>
#include <sched.h>
static inline int pthread_setaffinity_np(pthread_t thread, size_t size, const cpu_set_t* set) {
    return sched_setaffinity(pthread_gettid_np(thread), size, set) == 0 ? 0 : errno;
}
#endif
