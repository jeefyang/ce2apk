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

#define SCAN_SCOPE_ALL       0
#define SCAN_SCOPE_ANON_HEAP 1
#define SCAN_SCOPE_RANGE     2
#define SCAN_SCOPE_EMU_SMALL 3
#define SCAN_SCOPE_EMU_MED   4
#define SCAN_SCOPE_EMU_LARGE 5

#define SCAN_ERR_NONE        0
#define SCAN_ERR_BUSY        1
#define SCAN_ERR_HIT_LIMIT   2
#define SCAN_ERR_CANCELLED   3
#define SCAN_ERR_INVALID     4
#define SCAN_ERR_OOM         5
#define SCAN_ERR_EMPTY_RANGE 6

int scan_set_scope(int scope, uint64_t start, uint64_t end);
int scan_last_error(void);
int scan_region_for_addr(uint64_t addr, char *buf, size_t cap);

/* v0.8.6 Wave 3: 大端序开关 + 多层撤销深度 + 首/上值批量查询 */
void scan_set_big_endian(int enabled);
int scan_is_big_endian(void);
int scan_undo_depth(void);
int64_t scan_copy_prev_raws(int from, int count, uint64_t **out);
int64_t scan_copy_first_raws(int from, int count, uint64_t **out);

int scan_xor_active(void);
int64_t scan_xor_plain(void);
int scan_xor_round(void);
uint64_t scan_xor_key_at(size_t index);
uint64_t scan_xor_key_for_addr(uint64_t addr);
int64_t scan_first_bytes(const uint8_t *pat, const uint8_t *mask, int len);
int scan_undo(void);
int64_t scan_first_long(int type, int align, int mode, int64_t v, int64_t high);
int64_t scan_next_long(int mode, int64_t v);
int scan_write_long(uint64_t addr, int type, int64_t value);
int64_t scan_first(int type, int align, int mode, double v1, double v2);
int64_t scan_next(int mode, double value);
int64_t scan_next_between(double low, double high);
size_t scan_count(void);
uint64_t scan_addr(size_t index);
/* 取 [from, from+count) 地址到新分配的数组（调用方 free）。返回数量，-1 表示 OOM。 */
int64_t scan_copy_addrs(int from, int count, uint64_t **out);
int scan_result_type_at(size_t index);
int64_t scan_copy_types(int from, int count, uint8_t **out);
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
int scan_read_cached(uint64_t addr, int type, uint64_t *raw_out, const ScanMapsView *maps);
int scan_can_write(uint64_t addr, int type);

/* v0.8.6: 邻域指纹验证/搬家重定位 + 1 级指针扫描 */
#define SCAN_ANCHOR_MAX_CTX 64
#define SCAN_PTR_MAX_OFFSET 65536u
#define SCAN_PTR_MAX_RESULTS 128u

int scan_verify_anchor(uint64_t addr, int elem_size,
                       const uint8_t *pre, size_t pre_len,
                       const uint8_t *post, size_t post_len);

uint64_t scan_relocate_anchor(uint64_t old_addr, int elem_size,
                              const uint8_t *pre, size_t pre_len,
                              const uint8_t *post, size_t post_len,
                              uint64_t expected_raw, int has_expected,
                              uint64_t search_start, uint64_t search_end);

size_t scan_pointers_to(uint64_t target_addr, uint64_t max_offset,
                        uint64_t *out_pairs, size_t max_results);
#endif
