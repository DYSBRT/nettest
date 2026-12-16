/* For building efira-diagd.c on a computer (tests only): what it uses of bionic's <android/dlext.h>. */
#pragma once
#define ANDROID_DLEXT_USE_NAMESPACE 0x200
typedef struct { unsigned long flags; void *library_namespace; } android_dlextinfo;
static inline void *android_dlopen_ext(const char *file, int flags, const android_dlextinfo *info) {
    (void)file; (void)flags; (void)info;
    return 0;
}
