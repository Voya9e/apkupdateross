package com.apkupdateross.util

import android.content.Context
import android.os.Build
import com.apkupdateross.data.ui.*
import com.apkupdateross.repository.UpdatesRepository
import com.google.gson.Gson

/** Persist metadata only. Never serialize confirmation intents, headers or executable callbacks. */
class InstallJournal(private val context: Context, private val repository: UpdatesRepository) {
    private val store = context.getSharedPreferences("install_queue_v1", Context.MODE_PRIVATE)
    private val gson = Gson()
    data class Entry(val id: Int, val method: InstallMethod, val update: CachedUpdateEntry, val queuedAt: Long = System.currentTimeMillis())

    fun remember(update: AppUpdate, method: InstallMethod) {
        val entry = Entry(update.id, method, update.toCachedEntry())
        store.edit().putString("task_${update.id}", gson.toJson(entry)).apply()
    }

    fun interrupted(): List<Entry> = store.all.filterKeys { it.startsWith("task_") }.values.mapNotNull {
        runCatching { gson.fromJson(it as String, Entry::class.java) }.getOrNull()
    }.sortedBy { it.queuedAt }

    fun restore(entry: Entry) = entry.update.toAppUpdate(repository::resolveUptodown, repository::refreshSource)
        .copy(id = entry.id)

    fun installed(entry: Entry): Boolean = runCatching {
        val pkg = context.packageManager.getPackageInfo(entry.update.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else pkg.versionCode.toLong()
        if (entry.update.versionCode > 0) code >= entry.update.versionCode
        else pkg.versionName == entry.update.version
    }.getOrDefault(false)

    fun forget(id: Int) { store.edit().remove("task_$id").apply() }
}
