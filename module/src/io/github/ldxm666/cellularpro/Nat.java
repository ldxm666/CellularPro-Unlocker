package io.github.ldxm666.cellularpro;

/** 进程内内存读写：由 libcpmem.so 提供，绕开 /proc/self/mem 的 SELinux 限制。 */
public final class Nat {
    public static native byte[] read(long addr, int len);
    public static native boolean write(long addr, byte[] data);
    public static native long base(String name);
}
