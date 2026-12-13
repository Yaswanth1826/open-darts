package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import platform.Foundation.NSUserDefaults

/** UserDefaults suite called [name], the iOS twin of an Android SharedPreferences file of the same name. */
class IosKeyValueStore(private val name: String) : KeyValueStore {
    private val defaults = NSUserDefaults(suiteName = name)

    override fun getString(key: String): String? = defaults.stringForKey(key)
    override fun putString(key: String, value: String) = defaults.setObject(value, forKey = key)

    override fun getBoolean(key: String, default: Boolean) = if (defaults.objectForKey(key) == null) default else defaults.boolForKey(key)
    override fun putBoolean(key: String, value: Boolean) = defaults.setBool(value, forKey = key)

    override fun getInt(key: String, default: Int) = if (defaults.objectForKey(key) == null) default else defaults.integerForKey(key).toInt()
    override fun putInt(key: String, value: Int) = defaults.setInteger(value.toLong(), forKey = key)

    override fun getLong(key: String, default: Long) = if (defaults.objectForKey(key) == null) default else defaults.integerForKey(key)
    override fun putLong(key: String, value: Long) = defaults.setInteger(value, forKey = key)

    override fun getFloat(key: String, default: Float) = if (defaults.objectForKey(key) == null) default else defaults.floatForKey(key)
    override fun putFloat(key: String, value: Float) = defaults.setFloat(value, forKey = key)

    override fun remove(key: String) = defaults.removeObjectForKey(key)
    override fun clear() = defaults.removePersistentDomainForName(name)
}
