package com.example.wearableai.presentation

object AiProtocol {
    const val RequestPath = "/ai/request"
    const val ResponsePath = "/ai/response"
    const val StreamPath = "/ai/stream"
    const val StreamEndPath = "/ai/stream_end"
    const val StatusPath = "/ai/status"
    const val SaveMessagePath = "/ai/save_message"
    const val UnsaveMessagePath = "/ai/unsave_message"
    const val SaveAckPath = "/ai/save_ack"

    fun encode(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): String = String(bytes, Charsets.UTF_8).trim()
}
