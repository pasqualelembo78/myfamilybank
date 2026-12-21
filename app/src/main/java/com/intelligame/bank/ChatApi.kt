package com.intelligame.bank

import android.content.Context
import java.io.File
import org.json.JSONObject

/** Endpoint della chat familiare: tutti autenticati con il token di sessione. */
object ChatApi {
    fun ensure(ctx: Context): ApiClient.ApiResult =
        ApiClient.postJson(ctx, "/chat/conversations/ensure", JSONObject())

    fun conversations(ctx: Context): ApiClient.ApiResult = ApiClient.get(ctx, "/chat/conversations")
    fun contacts(ctx: Context): ApiClient.ApiResult = ApiClient.get(ctx, "/chat/contacts")
    fun unread(ctx: Context): ApiClient.ApiResult = ApiClient.get(ctx, "/chat/unread")

    fun openDirect(ctx: Context, userId: Int): ApiClient.ApiResult =
        ApiClient.postJson(ctx, "/chat/conversations/direct", JSONObject().put("user_id", userId))

    fun createGroup(ctx: Context, name: String, userIds: List<Int>): ApiClient.ApiResult {
        val arr = org.json.JSONArray()
        userIds.forEach { arr.put(it) }
        return ApiClient.postJson(ctx, "/chat/conversations", JSONObject()
            .put("name", name).put("user_ids", arr))
    }

    fun messages(ctx: Context, conversationId: Int, beforeId: Int = 0,
                 afterId: Int = 0, limit: Int = 50): ApiClient.ApiResult {
        val q = mutableListOf("limit=$limit")
        if (beforeId > 0) q.add("before_id=$beforeId")
        if (afterId > 0) q.add("after_id=$afterId")
        return ApiClient.get(ctx, "/chat/conversations/$conversationId/messages?" + q.joinToString("&"))
    }

    fun send(ctx: Context, conversationId: Int, body: String): ApiClient.ApiResult =
        ApiClient.postJson(ctx, "/chat/conversations/$conversationId/messages",
            JSONObject().put("body", body))

    fun upload(ctx: Context, conversationId: Int, body: String, file: File, mime: String): ApiClient.ApiResult =
        ApiClient.postMultipart(ctx, "/chat/conversations/$conversationId/messages/upload",
            mapOf("body" to body), "attachment", file, mime)

    fun markRead(ctx: Context, conversationId: Int, messageId: Int = 0): ApiClient.ApiResult {
        val payload = JSONObject()
        if (messageId > 0) payload.put("message_id", messageId)
        return ApiClient.postJson(ctx, "/chat/conversations/$conversationId/read", payload)
    }

    /** Cursori -1: inizializza senza ricevere la cronologia passata. */
    fun events(ctx: Context, afterMessage: Int, afterReceipt: Int): ApiClient.ApiResult =
        ApiClient.get(ctx, "/chat/events?after_message=$afterMessage&after_receipt=$afterReceipt")

    fun permissions(ctx: Context): ApiClient.ApiResult = ApiClient.get(ctx, "/admin/chat/permissions")

    fun setPermission(ctx: Context, userId: Int, canChat: Boolean?, peerChat: Boolean?): ApiClient.ApiResult {
        val p = JSONObject()
        if (canChat != null) p.put("can_chat", canChat)
        if (peerChat != null) p.put("peer_chat", peerChat)
        return ApiClient.patchJson(ctx, "/admin/chat/permissions/$userId", p)
    }

    fun adminConversations(ctx: Context): ApiClient.ApiResult =
        ApiClient.get(ctx, "/admin/chat/conversations")

    fun addParticipants(ctx: Context, conversationId: Int, userIds: List<Int>): ApiClient.ApiResult {
        val arr = org.json.JSONArray()
        userIds.forEach { arr.put(it) }
        return ApiClient.postJson(ctx, "/chat/conversations/$conversationId/participants",
            JSONObject().put("user_ids", arr))
    }

    fun removeParticipant(ctx: Context, conversationId: Int, userId: Int): ApiClient.ApiResult =
        ApiClient.delete(ctx, "/chat/conversations/$conversationId/participants/$userId")

    fun deleteConversation(ctx: Context, conversationId: Int): ApiClient.ApiResult =
        ApiClient.delete(ctx, "/admin/chat/conversations/$conversationId")

    fun archiveConversation(ctx: Context, conversationId: Int): ApiClient.ApiResult =
        ApiClient.postJson(ctx, "/chat/conversations/$conversationId/archive", JSONObject())
}
