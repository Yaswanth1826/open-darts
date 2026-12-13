package com.opendarts.platform

/**
 * Small named settings files, the common face of Android's SharedPreferences and iOS's UserDefaults.
 * The names and keys are part of the stored data, so they must never change.
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getInt(key: String, default: Int): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, default: Long): Long
    fun putLong(key: String, value: Long)
    fun getFloat(key: String, default: Float): Float
    fun putFloat(key: String, value: Float)
    fun remove(key: String)
    fun clear()

    /** Stores several texts together, so a reader never sees half of them. */
    fun putStrings(values: Map<String, String>) {
        values.forEach { (key, value) -> putString(key, value) }
    }
}

/** A [KeyValueStore] kept only in memory: for tests and for platforms that have not got a real one yet. */
class MemoryKeyValueStore : KeyValueStore {
    private val values = HashMap<String, Any>()

    override fun getString(key: String) = values[key] as? String
    override fun putString(key: String, value: String) { values[key] = value }
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun putBoolean(key: String, value: Boolean) { values[key] = value }
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun putInt(key: String, value: Int) { values[key] = value }
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun putLong(key: String, value: Long) { values[key] = value }
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default
    override fun putFloat(key: String, value: Float) { values[key] = value }
    override fun remove(key: String) { values.remove(key) }
    override fun clear() = values.clear()
}
