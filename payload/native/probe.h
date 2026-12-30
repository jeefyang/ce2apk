#pragma once
#include <stdint.h>
#include <stddef.h>

int probe_start(uint64_t addr, int type, int duration);
int probe_cancel(void);
int probe_running(void);
int probe_result(char *buf, size_t capacity);
