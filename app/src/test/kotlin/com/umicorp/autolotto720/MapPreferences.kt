package com.umicorp.autolotto720

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.umicorp.autolotto720.data.SecureStore
import java.lang.reflect.Proxy

/** [disk] 맵 위에 [SecureStore]를 연다. 같은 맵으로 다시 열면 앱 재시작과 같다. */
fun mapStore(disk: MutableMap<String, Any?>, commitOk: () -> Boolean = { true }): SecureStore = SecureStore(
    object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun deleteSharedPreferences(name: String): Boolean = true
    },
    mapPreferences(disk, commitOk),
)

/** 맵 기반 SharedPreferences. [commitOk]가 false면 그 commit은 아무것도 쓰지 않고 false를 돌려준다. */
private fun mapPreferences(map: MutableMap<String, Any?>, commitOk: () -> Boolean = { true }): SharedPreferences = proxy { _, method, args ->
    when (method) {
        "contains" -> map.containsKey(args[0])
        "getString" -> map[args[0]] as String? ?: args[1]
        "edit" -> {
            val puts = HashMap<String, Any?>()
            val removes = HashSet<String>()
            var clear = false
            proxy<SharedPreferences.Editor> { editor, op, values ->
                when (op) {
                    "putString", "putBoolean" -> editor.also { puts[values[0] as String] = values[1]; removes.remove(values[0]) }
                    "remove" -> editor.also { removes += values[0] as String; puts.remove(values[0]) }
                    "clear" -> editor.also { clear = true }
                    "commit" -> commitOk() && run {
                        if (clear) map.clear()
                        removes.forEach(map::remove)
                        map.putAll(puts)
                        true
                    }
                    else -> error(op)
                }
            }
        }
        else -> error(method)
    }
}

@Suppress("UNCHECKED_CAST")
private inline fun <reified T> proxy(crossinline handler: (Any, String, Array<Any?>) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, m, a ->
        handler(self, m.name, a ?: emptyArray())
    } as T
