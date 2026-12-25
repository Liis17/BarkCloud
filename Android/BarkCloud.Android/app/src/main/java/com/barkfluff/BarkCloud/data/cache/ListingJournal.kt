package com.barkfluff.BarkCloud.data.cache

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class ListingChangeOutcome { CONFIRMED, NOT_APPLIED, UNKNOWN }

/**
 * Журнал изменений для [CloudListingCache]: номера операций, на которых сброшены группы страниц и скрыты
 * удалённые ID. Намерение записывается до вызова сервера, поэтому прерванное изменение после перезапуска
 * считается выполненным. Не потокобезопасен.
 */
internal class ListingJournal(private val file: File, private val now: () -> Long) {
    /** Номер последней операции; страница помнит номер на момент своего запроса. */
    var operation = 0L
        private set
    private val resets = HashMap<String, Long>()
    private val hidden = HashMap<String, Long>()
    private val unsavedUntil = HashMap<String, Long>()
    private val pending = LinkedHashMap<Long, ListingChange>()

    /** false — журнала нет или он повреждён, сохранённые страницы нужно удалить. */
    fun load(): Boolean {
        val loaded = try {
            decode(JSONObject(file.readText()))
            true
        } catch (_: Exception) {
            resets.clear()
            hidden.clear()
            unsavedUntil.clear()
            pending.clear()
            // Больше любого прежнего номера: старая страница недействительна, даже если её не удалось удалить.
            operation = now()
            false
        }
        if (!loaded) resetAll()
        else if (pending.isNotEmpty()) pending.keys.toList().forEach { finish(it, ListingChangeOutcome.UNKNOWN) }
        return loaded
    }

    fun begin(change: ListingChange): Long {
        val id = ++operation
        pending[id] = change
        save()
        return id
    }

    fun finish(id: Long, outcome: ListingChangeOutcome) {
        val change = pending.remove(id) ?: return
        if (outcome != ListingChangeOutcome.NOT_APPLIED) {
            val current = ++operation
            change.resets.forEach { tag ->
                resets.keys.removeAll { it.startsWith("$tag:") }
                resets[tag] = current
            }
            change.hides.forEach { hidden[it] = current }
            hidden.keys -= change.reveals
        }
        if (outcome == ListingChangeOutcome.UNKNOWN) {
            // Сервер может применить изменение уже после ответа на следующий запрос списка.
            val affected = if (change.hides.isEmpty()) change.resets else change.resets + ListingChange.FILE_GROUPS
            unsavedUntil.values.removeAll { !isActive(it) }
            affected.forEach { unsavedUntil[it] = now() + UNSAVED_MILLIS }
        }
        if (hidden.size > MAX_ENTRIES || resets.size > MAX_ENTRIES) resetAll() else save()
    }

    fun resetAll() {
        resets.clear()
        hidden.clear()
        resets[ALL] = ++operation
        save()
    }

    /** Страница с метками [tags], запрошенная на операции [pageOperation], не сброшена. */
    fun isCurrent(tags: List<String>, pageOperation: Long): Boolean =
        pageOperation <= operation && (tags + ALL).all { (resets[it] ?: 0L) <= pageOperation }

    fun canSave(tags: List<String>): Boolean = tags.none { tag -> unsavedUntil[tag]?.let(::isActive) == true }

    fun hiddenSince(pageOperation: Long): Set<String> = hidden.filterValues { it > pageOperation }.keys

    /** Перевод часов назад не должен запрещать сохранение дольше [UNSAVED_MILLIS]. */
    private fun isActive(until: Long): Boolean = until - now() in 1..UNSAVED_MILLIS

    private fun save() {
        val json = JSONObject()
            .put("operation", operation)
            .put("resets", JSONObject(resets as Map<*, *>))
            .put("hidden", JSONObject(hidden as Map<*, *>))
            .put("unsavedUntil", JSONObject(unsavedUntil as Map<*, *>))
            .put("pending", JSONArray(pending.map { (id, change) ->
                JSONObject()
                    .put("id", id)
                    .put("resets", JSONArray(change.resets))
                    .put("hides", JSONArray(change.hides))
                    .put("reveals", JSONArray(change.reveals))
            }))
        try {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(temp).use {
                it.write(json.toString().toByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            // Без записи следующий запуск не узнает об изменении: отсутствие журнала очистит кеш.
            file.delete()
        }
    }

    private fun decode(json: JSONObject) {
        operation = json.getLong("operation")
        fun numbers(name: String, target: MutableMap<String, Long>) =
            json.getJSONObject(name).let { values -> values.keys().forEach { target[it] = values.getLong(it) } }
        numbers("resets", resets)
        numbers("hidden", hidden)
        numbers("unsavedUntil", unsavedUntil)
        val changes = json.getJSONArray("pending")
        for (index in 0 until changes.length()) {
            val change = changes.getJSONObject(index)
            fun ids(name: String) = change.getJSONArray(name).let { ids -> (0 until ids.length()).map(ids::getString).toSet() }
            pending[change.getLong("id")] = ListingChange(ids("resets"), ids("hides"), ids("reveals"))
        }
    }

    private companion object {
        const val ALL = "*"
        const val MAX_ENTRIES = 1000
        const val UNSAVED_MILLIS = 60_000L
    }
}
