package com.intelligame.bank

import org.json.JSONObject

data class CallInfo(
    val id: Int,
    val childId: Int,
    val childName: String,
    val type: String,
    val reason: String,
    val status: String,
    val maxSeconds: Int
) {
    companion object {
        fun from(o: JSONObject) = CallInfo(
            id = o.optInt("id"),
            childId = o.optInt("child_id"),
            childName = o.optString("child_name", ""),
            type = o.optString("type", "audio"),
            reason = o.optString("reason", ""),
            status = o.optString("status", ""),
            maxSeconds = o.optInt("max_seconds", 300)
        )
    }
}
