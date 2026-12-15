package cz.jonas.bakaplus

import android.content.SharedPreferences
import org.json.JSONArray

object NotificationPrefs {

    private fun parseDisabledIds(prefs: SharedPreferences): Set<String> {
        val raw = prefs.getString("disabledAccountNotifs", "[]") ?: "[]"
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return emptySet()

        val result = HashSet<String>()
        try {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim().lowercase()
                if (item.isNotEmpty()) {
                    result.add(item)
                }
            }
            return result
        } catch (_: Exception) {
            trimmed.removeSurrounding("[", "]")
                .split(',')
                .map { it.trim().trim('"').trim('\'').lowercase() }
                .filter { it.isNotEmpty() }
                .forEach { result.add(it) }
        }
        return result
    }

    fun isAccountDisabled(prefs: SharedPreferences, vararg candidateIds: String?): Boolean {
        val disabled = parseDisabledIds(prefs)
        if (disabled.isEmpty()) return false
        return candidateIds.any { rawId ->
            val normalized = rawId?.trim()?.lowercase() ?: ""
            normalized.isNotEmpty() && disabled.contains(normalized)
        }
    }

    fun isActiveAccountDisabled(prefs: SharedPreferences): Boolean {
        val activeAccountId = prefs.getString("activeAccountId", "") ?: ""
        return isAccountDisabled(prefs, activeAccountId)
    }
}
