#include <jni.h>
#include <limits.h>
#include <linux/futex.h>
#include <stdatomic.h>
#include <stdint.h>
#include <sys/syscall.h>
#include <unistd.h>

JNIEXPORT void JNICALL
Java_com_winlator_cmod_inputcontrols_FakeInputWriter_nativeStoreFence(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    atomic_thread_fence(memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_winlator_cmod_inputcontrols_FakeInputWriter_nativeWake(JNIEnv *env, jclass clazz, jobject buffer, jint offset) {
    (void)clazz;
    if (!buffer || offset < 0) return;
    uint8_t *base = (uint8_t *)(*env)->GetDirectBufferAddress(env, buffer);
    if (base) {
        syscall(SYS_futex, base + offset, FUTEX_WAKE, INT_MAX, NULL, NULL, 0);
    }
}
