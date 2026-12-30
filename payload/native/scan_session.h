#ifndef SCAN_SESSION_H
#define SCAN_SESSION_H
#include <stdint.h>
#include <stddef.h>
#include "maps.h"

// These two calls may race with a scan. Serialize other session operations.
int64_t scan_snapshot(const char *path, int load);
int scan_progress(void);
int scan_cancel(void);
#define SCAN_PATTERN_MAX 4096
int64_t scan_first_bytes(const uint8_t *pat, const uint8_t *mask, int len);
int scan_undo(void);
int64_t scan_first_long(int type, int align, int mode, int64_t v, int64_t high);
int64_t scan_next_long(int mode, int64_t v);
int scan_write_long(uint64_t addr, int type, int64_t value);
int64_t scan_first(int type, int align, int mode, double v1, double v2);
int64_t scan_next(int mode, double value);
size_t scan_count(void);
uint64_t scan_addr(size_t index);
/* 取 [from, from+count) 地址到新分配的数组（调用方 free）。返回数量，-1 表示 OOM。 */
int64_t scan_copy_addrs(int from, int count, uint64_t **out);
uint64_t scan_read(uint64_t addr, int type);
int scan_read_bytes(uint64_t addr, void *buf, size_t len);
int scan_write(uint64_t addr, int type, double value);
void scan_clear(void);
int scan_access(uint64_t addr, size_t len, int writing);
int scan_write_bytes(uint64_t addr, const void *data, size_t len);

/* 探针区间占位：探针运行期间占住 [addr, addr+len)，普通写入与冻结写回拒绝重叠。 */
int scan_probe_begin(uint64_t addr, size_t len);
void scan_probe_end(uint64_t addr, size_t len);
typedef enum { WRITE_NONE, WRITE_CONFLICT, WRITE_PARTIAL, WRITE_UNVERIFIED, WRITE_OK } WriteStatus;
WriteStatus scan_probe_write(uint64_t addr, const void *expected, const void *data, size_t len);
int scan_incomplete(void);

/* 冻结线程每轮解析一次 maps 后复用该快照批量写回。 */
typedef struct {
    const ce2apk_region *regs;
    int count, truncated;
} ScanMapsView;
int scan_write_cached(uint64_t addr, int type, uint64_t bits, const ScanMapsView *maps);
#endif
