package com.abusegpt.cellularpro.unlock

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Reflection helpers that stay useful against an obfuscated target: classes and
 * members are looked up by a list of candidate names and, where a name is not
 * stable, by shape (return type + arity) instead of an exact signature.
 */
object ReflectX {

    /** First class in [names] that the target class loader can resolve. */
    fun loadClass(cl: ClassLoader, names: List<String>): Class<*>? {
        for (n in names) {
            try {
                return Class.forName(n, false, cl)
            } catch (_: Throwable) {
                // try next candidate
            }
        }
        return null
    }

    /**
     * Resolve one method. [paramCount] and [returnType] narrow the match when the
     * class carries overloads; both are optional.
     */
    fun findMethod(
        cls: Class<*>,
        name: String,
        paramCount: Int? = null,
        returnType: Class<*>? = null,
    ): Method? = collect(cls, name, paramCount, returnType).firstOrNull()

    fun collect(
        cls: Class<*>,
        name: String,
        paramCount: Int? = null,
        returnType: Class<*>? = null,
    ): List<Method> {
        val out = ArrayList<Method>()
        var c: Class<*>? = cls
        val seen = HashSet<String>()
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) {
                if (m.name != name) continue
                if (paramCount != null && m.parameterCount != paramCount) continue
                if (returnType != null && m.returnType != returnType) continue
                val sig = m.name + m.parameterTypes.joinToString(",") { it.name }
                if (seen.add(sig)) out.add(m)
            }
            c = c.superclass
        }
        return out
    }

    /** Every declared method whose name contains [fragment] (obfuscation-tolerant). */
    fun collectContaining(cls: Class<*>, fragment: String): List<Method> {
        val out = ArrayList<Method>()
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) {
                if (m.name.contains(fragment, ignoreCase = true)) out.add(m)
            }
            c = c.superclass
        }
        return out
    }

    fun describe(m: Method): String =
        "${m.declaringClass.name}#${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }}):${m.returnType.simpleName}"

    fun isConcrete(m: Method): Boolean = !Modifier.isAbstract(m.modifiers)
}
