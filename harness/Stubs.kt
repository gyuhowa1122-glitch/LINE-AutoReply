package android.content

/** JVMハーネス用の最小スタブ（実機では本物が使われる） */
open class Context {
    open val applicationContext: Context get() = this
    private val stores = mutableMapOf<String, FakePrefs>()
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        stores.getOrPut(name) { FakePrefs() }
    fun fakePrefs(name: String): FakePrefs? = stores[name]
    companion object { const val MODE_PRIVATE = 0 }
}

interface SharedPreferences {
    fun getString(key: String, defValue: String?): String?
    fun getLong(key: String, defValue: Long): Long
    fun contains(key: String): Boolean
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putLong(key: String, value: Long): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
    }
}

class FakePrefs : SharedPreferences {
    val map = mutableMapOf<String, Any?>()
    override fun getString(key: String, defValue: String?): String? =
        map[key] as? String ?: defValue
    override fun getLong(key: String, defValue: Long): Long =
        (map[key] as? Long) ?: defValue
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            this.apply { map[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            this.apply { map[key] = value }
        override fun remove(key: String): SharedPreferences.Editor =
            this.apply { map.remove(key) }
        override fun clear(): SharedPreferences.Editor =
            this.apply { map.clear() }
        override fun apply() {}
    }
}
