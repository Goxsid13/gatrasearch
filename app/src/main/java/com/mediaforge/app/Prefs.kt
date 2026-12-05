package com.mediaforge.app

import android.content.Context

class Prefs(c: Context, name: String = "mediaforge") {
    private val p = c.getSharedPreferences(name, Context.MODE_PRIVATE)

    var adBlock: Boolean
        get() = p.getBoolean("ad", true)
        set(v) { p.edit().putBoolean("ad", v).apply() }

    fun bool(k: String, d: Boolean) = p.getBoolean(k, d)
    fun setBool(k: String, v: Boolean) { p.edit().putBoolean(k, v).apply() }
    fun str(k: String) = p.getString(k, "") ?: ""
    fun setStr(k: String, v: String) { p.edit().putString(k, v).apply() }
    fun list(k: String): List<String> = p.getString(k, "")!!.split("\n").filter { it.isNotBlank() }
    fun setList(k: String, l: List<String>) { p.edit().putString(k, l.joinToString("\n")).apply() }
    fun push(k: String, v: String, max: Int = 100) = setList(k, (listOf(v) + list(k).filter { it != v }).take(max))
}
