package com.xerauq.xerauqterminal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest


internal object CommandProductivityStore {
    private const val PREFS = "com.xerauq.xerauqterminal.commands.v1"
    private fun key(project: String) = MessageDigest.getInstance("SHA-256").digest(project.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun read(context: Context, project: String): CommandProfile {
        val raw =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(project), null)
                ?: return CommandProfile()
        require(raw.length <= 3_000_000) { "Saved command data is too large." }
        val json = JSONObject(raw)
        require(json.getInt("version") == 1) { "Unsupported command data version." }
        val history = json.getJSONArray("history");
        val entries = json.getJSONArray("entries")
        require(history.length() <= CommandProductivity.HISTORY_LIMIT && entries.length() <= CommandProductivity.ENTRY_LIMIT) { "Invalid saved command data." }
        return CommandProfile(
            json.getBoolean("historyEnabled"),
            (0 until history.length()).map { history.getString(it) }.filter(CommandProductivity::historyEligible),
            (0 until entries.length()).map { i ->
                entries.getJSONObject(i).let {
                    SavedCommand(
                        SavedCommandKind.valueOf(it.getString("kind")),
                        it.getString("name"),
                        it.getString("body")
                    )
                }
            })
    }

    private fun write(context: Context, project: String, profile: CommandProfile) {
        val json = JSONObject().put("version", 1).put("historyEnabled", profile.historyEnabled)
            .put("history", JSONArray(profile.history)).put("entries", JSONArray().apply {
                profile.entries.forEach {
                    put(
                        JSONObject().put("kind", it.kind.name).put("name", it.name).put("body", it.body)
                    )
                }
            })
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key(project), json.toString()).apply()
    }

    @Synchronized
    fun profile(context: Context, project: String): CommandProfile = read(context, project)
    @Synchronized
    fun remember(context: Context, project: String, command: String) {
        val old = read(context, project)
        if (!old.historyEnabled) return
        val updated = CommandProductivity.addHistory(old.history, command)
        if (updated != old.history) write(context, project, old.copy(history = updated))
    }

    @Synchronized
    fun setHistory(context: Context, project: String, enabled: Boolean): CommandProfile {
        val old = read(context, project)
        val updated = old.copy(historyEnabled = enabled)
        write(context, project, updated); return updated
    }

    @Synchronized
    fun clearHistory(context: Context, project: String): CommandProfile {
        val updated = read(context, project).copy(history = emptyList())
        write(context, project, updated); return updated
    }

    @Synchronized
    fun save(context: Context, project: String, entry: SavedCommand, original: SavedCommand?): CommandProfile {
        val validated = CommandProductivity.validate(entry)
        val old = read(context, project)
        require(original == null || original in old.entries) { "This entry changed. Reopen the command library." }
        val entries = old.entries.toMutableList()
        val index = original?.let { entries.indexOf(it) } ?: -1
        require(
            entries.withIndex()
                .none { (i, item) -> i != index && item.kind == validated.kind && item.name == validated.name }) { "An entry with this name already exists." }
        if (index >= 0) entries[index] = validated else {
            require(entries.size < CommandProductivity.ENTRY_LIMIT) { "Command library is full (100 entries)." }; entries.add(
                validated
            )
        }
        val updated = old.copy(entries = entries.toList()); write(context, project, updated); return updated
    }

    @Synchronized
    fun remove(context: Context, project: String, entry: SavedCommand): CommandProfile {
        val old = read(context, project)
        require(entry in old.entries) { "This entry changed. Reopen the command library." }
        val updated = old.copy(entries = old.entries - entry); write(context, project, updated); return updated
    }
}
