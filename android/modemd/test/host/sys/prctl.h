/* For building efira-diagd.c on a computer (tests only): what it uses of Linux's <sys/prctl.h>. */
#pragma once
#define PR_SET_PDEATHSIG 1
#define PR_SET_NAME 15
static inline int prctl(int option, ...) { (void)option; return 0; }
