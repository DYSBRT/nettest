/* What bionic's <sys/system_properties.h> gives the Shannon helper, for its tests on the computer: no properties. */
#pragma once
#define PROP_VALUE_MAX 92
static inline int __system_property_get(const char *name, char *value) { (void)name; value[0] = 0; return 0; }
static inline int __system_property_set(const char *name, const char *value) { (void)name; (void)value; return -1; }
