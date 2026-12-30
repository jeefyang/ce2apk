#ifndef CE2APK_LIFECYCLE_H
#define CE2APK_LIFECYCLE_H

/* JNI_OnUnload 时调用：停止后台线程、清探针、释放会话表。 */
void freeze_shutdown(void);
void probe_shutdown(void);
void scan_release(void);

#endif
