package com.aopc.systemui.settings

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import android.util.Log

/**
 * The settings tables a tweak can live in.
 *
 * The table is not a detail: the provider *rejects* a private setting written into the
 * wrong one (`SettingsProvider` throws "You cannot change private secure settings"),
 * and `pointer_speed`, `show_touches` and `pointer_location` are all private settings
 * that belong in [SYSTEM].
 */
enum class TweakTable {
    SECURE,
    GLOBAL,
    SYSTEM;

    private fun uri(key: String): String =
        when (this) {
            SECURE -> Settings.Secure.getUriFor(key).toString()
            GLOBAL -> Settings.Global.getUriFor(key).toString()
            SYSTEM -> Settings.System.getUriFor(key).toString()
        }
}

/**
 * A typed façade over the three settings tables, for the tweaks panel.
 *
 * The shell runs inside SystemUI, which holds `WRITE_SECURE_SETTINGS`, so the Global and
 * Secure tables are writable from here and the System table is writable through the app-ops
 * path `WRITE_SETTINGS` grants. Every read and write is defensive: a setting that is not
 * there reads as the default, and a write that is refused is logged rather than thrown, so a
 * missing key can never take the panel down with it.
 */
object Tweaks {

    private const val TAG = "Tweaks"

    /** The provider for the shell's own context. */
    fun resolver(context: Context): ContentResolver = context.contentResolver

    /** Read an integer, or [default] when the key is absent or unreadable. */
    fun readInt(context: Context, table: TweakTable, key: String, default: Int): Int =
        try {
            when (table) {
                TweakTable.SECURE ->
                    Settings.Secure.getInt(context.contentResolver, key, default)
                TweakTable.GLOBAL ->
                    Settings.Global.getInt(context.contentResolver, key, default)
                TweakTable.SYSTEM ->
                    Settings.System.getInt(context.contentResolver, key, default)
            }
        } catch (e: Settings.SettingNotFoundException) {
            default
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not read $key", e)
            default
        }

    /** Write an integer. Returns false when the provider refused it. */
    fun writeInt(context: Context, table: TweakTable, key: String, value: Int): Boolean =
        try {
            val ok =
                when (table) {
                    TweakTable.SECURE ->
                        Settings.Secure.putInt(context.contentResolver, key, value)
                    TweakTable.GLOBAL ->
                        Settings.Global.putInt(context.contentResolver, key, value)
                    TweakTable.SYSTEM ->
                        Settings.System.putInt(context.contentResolver, key, value)
                }
            if (!ok) Log.w(TAG, "the provider refused $key")
            ok
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not write $key", e)
            false
        }

    /** Read a float, or [default] when the key is absent or unreadable. */
    fun readFloat(context: Context, table: TweakTable, key: String, default: Float): Float =
        try {
            when (table) {
                TweakTable.SECURE ->
                    Settings.Secure.getFloat(context.contentResolver, key, default)
                TweakTable.GLOBAL ->
                    Settings.Global.getFloat(context.contentResolver, key, default)
                TweakTable.SYSTEM ->
                    Settings.System.getFloat(context.contentResolver, key, default)
            }
        } catch (e: Settings.SettingNotFoundException) {
            default
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not read $key", e)
            default
        }

    /** Write a float. Returns false when the provider refused it. */
    fun writeFloat(context: Context, table: TweakTable, key: String, value: Float): Boolean =
        try {
            val ok =
                when (table) {
                    TweakTable.SECURE ->
                        Settings.Secure.putFloat(context.contentResolver, key, value)
                    TweakTable.GLOBAL ->
                        Settings.Global.putFloat(context.contentResolver, key, value)
                    TweakTable.SYSTEM ->
                        Settings.System.putFloat(context.contentResolver, key, value)
                }
            if (!ok) Log.w(TAG, "the provider refused $key")
            ok
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not write $key", e)
            false
        }

    /** Read a string, or [default] when the key is absent or unreadable. */
    fun readString(context: Context, table: TweakTable, key: String, default: String): String =
        try {
            when (table) {
                TweakTable.SECURE ->
                    Settings.Secure.getString(context.contentResolver, key) ?: default
                TweakTable.GLOBAL ->
                    Settings.Global.getString(context.contentResolver, key) ?: default
                TweakTable.SYSTEM ->
                    Settings.System.getString(context.contentResolver, key) ?: default
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not read $key", e)
            default
        }

    /** Write a string. Returns false when the provider refused it. */
    fun writeString(context: Context, table: TweakTable, key: String, value: String): Boolean =
        try {
            val ok =
                when (table) {
                    TweakTable.SECURE ->
                        Settings.Secure.putString(context.contentResolver, key, value)
                    TweakTable.GLOBAL ->
                        Settings.Global.putString(context.contentResolver, key, value)
                    TweakTable.SYSTEM ->
                        Settings.System.putString(context.contentResolver, key, value)
                }
            if (!ok) Log.w(TAG, "the provider refused $key")
            ok
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not write $key", e)
            false
        }
}
