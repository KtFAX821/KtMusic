package com.neomusic.qq.data.qq

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** QQ 音乐接口的字段名与类型不统一，统一用容错读取，缺字段一律返回 null。 */
internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject

internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray

internal fun JsonObject.str(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.content
}

internal fun JsonObject.long(key: String): Long? = str(key)?.trim()?.toLongOrNull()

internal fun JsonObject.int(key: String): Int? = str(key)?.trim()?.toIntOrNull()

internal fun JsonObject.double(key: String): Double? = str(key)?.trim()?.toDoubleOrNull()

internal fun JsonObject.obj(key: String): JsonObject? = this[key].obj()

internal fun JsonObject.arr(key: String): JsonArray? = this[key].arr()

internal fun JsonObject.strList(key: String): List<String> =
    arr(key)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()

internal fun JsonArray.objects(): List<JsonObject> = mapNotNull { it.obj() }
