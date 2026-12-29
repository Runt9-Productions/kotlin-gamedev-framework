package com.runt9.kgdf.testsupport

import java.lang.reflect.Proxy

/** Every method does nothing and returns 0, false or null, except for what [onCall] sees. */
inline fun <reified T> stub(crossinline onCall: (method: String, args: Array<Any?>) -> Unit = { _, _ -> }): T {
    val proxy = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        onCall(method.name, args ?: emptyArray())
        when (method.returnType) {
            Int::class.java -> 0
            Float::class.java -> 0f
            Boolean::class.java -> false
            else -> null
        }
    }
    return proxy as T
}
