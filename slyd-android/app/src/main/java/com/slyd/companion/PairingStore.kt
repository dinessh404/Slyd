package com.slyd.companion

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PairedPc(
    val id: String,
    val name: String,
    val token: String,
    val btAddress: String?,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val pin: String? = null
)

class PairingStore(context: Context) {
    private val prefs = context.getSharedPreferences("slyd_pairing_prefs", Context.MODE_PRIVATE)

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("local_device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val generated = "slyd-and-" + UUID.randomUUID().toString().replace("-", "").take(12)
        prefs.edit().putString("local_device_id", generated).apply()
        return generated
    }

    fun getLocalDeviceName(): String {
        val custom = prefs.getString("custom_device_name", null)?.trim()
        if (!custom.isNullOrEmpty()) return custom
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) model else "Android Device"
    }

    fun setLocalDeviceName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove("custom_device_name").apply()
        } else {
            prefs.edit().putString("custom_device_name", clean).apply()
        }
    }

    fun isProgressRingAnimationEnabled(): Boolean = prefs.getBoolean("progress_ring_animation", true)

    fun setProgressRingAnimationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("progress_ring_animation", enabled).apply()
    }

    fun unpairAll() {
        prefs.edit()
            .remove("paired_pcs_json")
            .remove("active_pc_id")
            .apply()
    }

    fun isNotificationSyncEnabled(): Boolean = prefs.getBoolean("notif_sync_enabled", true)

    fun setNotificationSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("notif_sync_enabled", enabled).apply()
    }

    fun getBlockedNotificationApps(): Set<String> {
        return prefs.getStringSet("notif_blocked_apps", emptySet()) ?: emptySet()
    }

    fun setBlockedNotificationApps(apps: Set<String>) {
        prefs.edit().putStringSet("notif_blocked_apps", apps).apply()
    }

    fun isBatteryPromptDismissed(): Boolean = prefs.getBoolean("battery_prompt_dismissed", false)

    fun setBatteryPromptDismissed(dismissed: Boolean) {
        prefs.edit().putBoolean("battery_prompt_dismissed", dismissed).apply()
    }

    fun getThemeMode(): String = prefs.getString("theme_mode", "system") ?: "system"

    fun setThemeMode(mode: String) {
        prefs.edit().putString("theme_mode", mode).apply()
    }

    fun isAutoConnectEnabled(): Boolean = prefs.getBoolean("auto_connect", true)

    fun setAutoConnectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_connect", enabled).apply()
    }

    fun isGentleHeartbeatEnabled(): Boolean = prefs.getBoolean("gentle_heartbeat", true)

    fun setGentleHeartbeatEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("gentle_heartbeat", enabled).apply()
    }

    fun isKeepScreenOnEnabled(): Boolean = prefs.getBoolean("keep_screen_on", true)

    fun setKeepScreenOnEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("keep_screen_on", enabled).apply()
    }

    fun isAutoCatchClipboardEnabled(): Boolean = prefs.getBoolean("auto_catch_clipboard", false)

    fun setAutoCatchClipboardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_catch_clipboard", enabled).apply()
    }

    fun isAutoSendOnReconnectEnabled(): Boolean = prefs.getBoolean("auto_send_reconnect", true)

    fun setAutoSendOnReconnectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_send_reconnect", enabled).apply()
    }

    fun isHapticFeedbackEnabled(): Boolean = prefs.getBoolean("haptic_feedback", true)

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("haptic_feedback", enabled).apply()
    }

    fun isIntroAnimationEnabled(): Boolean = prefs.getBoolean("intro_animation_enabled", true)

    fun setIntroAnimationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("intro_animation_enabled", enabled).apply()
    }

    fun getPairedPcs(): List<PairedPc> {
        val raw = prefs.getString("paired_pcs_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        PairedPc(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            token = obj.getString("token"),
                            btAddress = obj.optString("btAddress").takeIf { it.isNotBlank() },
                            lastSeenMs = obj.optLong("lastSeenMs", System.currentTimeMillis()),
                            pin = obj.optString("pin").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun getActivePcId(): String? {
        val list = getPairedPcs()
        if (list.isEmpty()) return null
        val saved = prefs.getString("active_pc_id", null)
        return if (saved != null && list.any { it.id == saved }) saved else list.first().id
    }

    fun setActivePcId(id: String) {
        prefs.edit().putString("active_pc_id", id).apply()
    }

    fun getPairedPc(): PairedPc? {
        val list = getPairedPcs()
        if (list.isEmpty()) return null
        val activeId = getActivePcId()
        return list.firstOrNull { it.id == activeId } ?: list.first()
    }

    fun savePairedPc(pc: PairedPc) {
        val current = getPairedPcs().filterNot { it.id == pc.id }.toMutableList()
        current.add(0, pc)
        persistList(current)
        prefs.edit().putString("active_pc_id", pc.id).apply()
    }

    fun removePairedPc(id: String) {
        val next = getPairedPcs().filterNot { it.id == id }
        persistList(next)
        if (prefs.getString("active_pc_id", null) == id) {
            prefs.edit().putString("active_pc_id", next.firstOrNull()?.id).apply()
        }
    }

    private fun persistList(list: List<PairedPc>) {
        val arr = JSONArray()
        for (pc in list) {
            arr.put(
                JSONObject().apply {
                    put("id", pc.id)
                    put("name", pc.name)
                    put("token", pc.token)
                    put("btAddress", pc.btAddress ?: "")
                    put("lastSeenMs", pc.lastSeenMs)
                    if (!pc.pin.isNullOrBlank()) put("pin", pc.pin)
                }
            )
        }
        prefs.edit().putString("paired_pcs_json", arr.toString()).apply()
    }
}
