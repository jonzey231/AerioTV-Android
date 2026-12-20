package com.aeriotv.android.core.sync

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Calls the sync managers' own private steps (build a payload, apply a pulled one) from a test, so a
 * test drives the exact code that runs in the app without standing up a whole network session.
 */
internal object PrivateCalls {
    private val boxes = mapOf<Class<*>, Class<*>>(
        java.lang.Long.TYPE to java.lang.Long::class.java,
        Integer.TYPE to Integer::class.java,
        java.lang.Boolean.TYPE to java.lang.Boolean::class.java,
    )

    private fun fits(types: Array<Class<*>>, args: Array<out Any?>): Boolean =
        types.size == args.size && types.indices.all { i ->
            val a = args[i] ?: return@all !types[i].isPrimitive
            (boxes[types[i]] ?: types[i]).isInstance(a)
        }

    private fun method(target: Any, name: String, args: Array<out Any?>, suspending: Boolean): Method {
        val all = generateSequence<Class<*>>(target.javaClass) { it.superclass }.flatMap { it.declaredMethods.asSequence() }
        return all.filter { it.name == name }.firstOrNull { m ->
            val types = m.parameterTypes
            if (suspending) types.isNotEmpty() && types.last() == Continuation::class.java && fits(types.copyOfRange(0, types.size - 1), args)
            else fits(types, args)
        }?.also { it.isAccessible = true } ?: error("no ${target.javaClass.simpleName}.$name for ${args.map { it?.javaClass?.simpleName }}")
    }

    /** Calls the private suspend function [name] on [target] and returns what it returns. */
    suspend fun call(target: Any, name: String, vararg args: Any?): Any? {
        val m = method(target, name, args, suspending = true)
        return suspendCoroutineUninterceptedOrReturn { cont ->
            try {
                m.invoke(target, *args, cont)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    /** Calls the private plain function [name] on [target]. */
    fun callPlain(target: Any, name: String, vararg args: Any?): Any? = try {
        method(target, name, args, suspending = false).invoke(target, *args)
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }

    /** Reads the property [name] of [target] through its getter. */
    fun get(target: Any, name: String): Any? {
        val getter = "get" + name.replaceFirstChar { it.uppercase() }
        return generateSequence<Class<*>>(target.javaClass) { it.superclass }.flatMap { it.declaredMethods.asSequence() }
            .first { it.name == getter && it.parameterCount == 0 }
            .also { it.isAccessible = true }
            .invoke(target)
    }
}
