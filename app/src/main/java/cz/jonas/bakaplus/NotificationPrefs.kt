package cz.jonas.bakaplus

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class AccountNotifConfig(
    val enabled: Boolean = true,
    val notifMarks: Boolean = true,
    val notifTasks: Boolean = true,
    val notifMessages: Boolean = true,
    val notifNextLesson: Boolean = false,
    val notifNextLessonMinutes: Int = 10,
    val notifWeightThreshold: Float = 1f,
    val notifQuietHours: Boolean = false
)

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
            if (normalized.isEmpty()) {
                false
            } else {
                disabled.contains(normalized) ||
                    (normalized.contains("::") && disabled.contains(normalized.substringBefore("::")))
            }
        }
    }

    fun isActiveAccountDisabled(prefs: SharedPreferences): Boolean {
        val activeUserId = prefs.getString("activeUserId", "") ?: ""
        val activeAccountId = prefs.getString("activeAccountId", "") ?: ""
        return isAccountDisabled(prefs, activeUserId, activeAccountId)
    }

    private fun parseAccountNotifMap(prefs: SharedPreferences): Map<String, JSONObject> {
        val raw = prefs.getString("accountNotifPrefs", "{}")?.trim().orEmpty()
        if (raw.isEmpty() || raw == "{}") return emptyMap()
        return try {
            val root = JSONObject(raw)
            val map = HashMap<String, JSONObject>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k)
                val nk = k.trim().lowercase()
                if (nk.isNotEmpty() && obj != null) {
                    map[nk] = obj
                }
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun fromJson(obj: JSONObject): AccountNotifConfig {
        val weight = obj.optDouble("notifWeightThreshold", 1.0).toFloat()
        return AccountNotifConfig(
            enabled = obj.optBoolean("enabled", true),
            notifMarks = obj.optBoolean("notifMarks", true),
            notifTasks = obj.optBoolean("notifTasks", true),
            notifMessages = obj.optBoolean("notifMessages", true),
            notifNextLesson = obj.optBoolean("notifNextLesson", false),
            notifNextLessonMinutes = obj.optInt("notifNextLessonMinutes", 10).coerceIn(1, 60),
            notifWeightThreshold = if (weight.isFinite() && weight >= 1f) weight else 1f,
            notifQuietHours = obj.optBoolean("notifQuietHours", false)
        )
    }

    fun getForAccount(prefs: SharedPreferences, vararg candidateIds: String?): AccountNotifConfig {
        if (isAccountDisabled(prefs, *candidateIds)) {
            return AccountNotifConfig(enabled = false)
        }

        val map = parseAccountNotifMap(prefs)
        if (map.isNotEmpty()) {
            for (rawId in candidateIds) {
                val normalized = rawId?.trim()?.lowercase().orEmpty()
                if (normalized.isEmpty()) continue
                val direct = map[normalized]
                if (direct != null) return fromJson(direct)
                if (normalized.contains("::")) {
                    val userPart = normalized.substringBefore("::")
                    val byUser = map[userPart]
                    if (byUser != null) return fromJson(byUser)
                }
            }
            // Account map is already synced for other accounts; return clean defaults for this account.
            return AccountNotifConfig()
        }

        // Legacy fallback only before the first web sync populates accountNotifPrefs.
        val weight = prefs.getFloat("notifWeightThreshold", 1f)
        return AccountNotifConfig(
            enabled = prefs.getBoolean("notifEnabled", true),
            notifMarks = prefs.getBoolean("notifMarks", true),
            notifTasks = prefs.getBoolean("notifTasks", true),
            notifMessages = prefs.getBoolean("notifMessages", true),
            notifNextLesson = prefs.getBoolean("notifNextLesson", false),
            notifNextLessonMinutes = prefs.getInt("notifNextLessonMinutes", 10).coerceIn(1, 60),
            notifWeightThreshold = if (weight.isFinite() && weight >= 1f) weight else 1f,
            notifQuietHours = prefs.getBoolean("notifQuietHours", false)
        )
    }

    fun getForActiveAccount(prefs: SharedPreferences): AccountNotifConfig {
        val activeUserId = prefs.getString("activeUserId", "") ?: ""
        val activeAccountId = prefs.getString("activeAccountId", "") ?: ""
        return getForAccount(prefs, activeUserId, activeAccountId)
    }
}
