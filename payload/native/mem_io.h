#ifndef CE2APK_MEM_IO_H
#define CE2APK_MEM_IO_H
#include <stdint.h>
#include <stddef.h>

/* Reads require full transfer. Writes return the actual byte count.
 * EPERM/ENOSYS permanently disable only the affected direction. */
int ce2_vm_read_disabled(void);
int ce2_guarded_read(void *dst, const void *src, size_t len);
int ce2_vm_read(uint64_t addr, void *buf, size_t len);
size_t ce2_vm_write(uint64_t addr, const void *buf, size_t len);
int ce2_vm_degraded(void);

#endif


