#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <stdio.h>
#include <stdlib.h>

// ?????????? /proc/self/mem?untrusted_app ? SELinux ??
static int unprotect(void* addr, size_t len) {
    uintptr_t page = (uintptr_t)addr & ~(uintptr_t)(getpagesize() - 1);
    size_t span = ((uintptr_t)addr + len) - page;
    return mprotect((void*)page, span, PROT_READ | PROT_WRITE | PROT_EXEC);
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_ldxm666_cellularpro_Nat_read(JNIEnv* env, jclass c, jlong addr, jint len) {
    jbyteArray out = (*env)->NewByteArray(env, len);
    if (!out) return NULL;
    (*env)->SetByteArrayRegion(env, out, 0, len, (const jbyte*)(uintptr_t)addr);
    return out;
}

JNIEXPORT jboolean JNICALL
Java_io_github_ldxm666_cellularpro_Nat_write(JNIEnv* env, jclass c, jlong addr, jbyteArray data) {
    jsize len = (*env)->GetArrayLength(env, data);
    if (unprotect((void*)(uintptr_t)addr, (size_t)len) != 0) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, data, 0, len, (jbyte*)(uintptr_t)addr);
    __builtin___clear_cache((char*)(uintptr_t)addr, (char*)(uintptr_t)(addr + len));
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_io_github_ldxm666_cellularpro_Nat_base(JNIEnv* env, jclass c, jstring name) {
    const char* want = (*env)->GetStringUTFChars(env, name, NULL);
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) { (*env)->ReleaseStringUTFChars(env, name, want); return 0; }
    char line[512]; jlong base = 0;
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, want)) continue;
        base = (jlong)strtoull(line, NULL, 16);
        break;
    }
    fclose(f);
    (*env)->ReleaseStringUTFChars(env, name, want);
    return base;
}

