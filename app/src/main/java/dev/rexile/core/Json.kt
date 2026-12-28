package dev.rexile.core

import kotlinx.serialization.json.*

/** Lenient on purpose: newer servers add fields, and the protocol says to ignore them. */
val RexJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): JsonArray = this[key] as? JsonArray ?: JsonArray(emptyList())
fun JsonArray.objects(): List<JsonObject> = filterIsInstance<JsonObject>()
fun JsonElement.double(): Double = (this as? JsonPrimitive)?.doubleOrNull ?: 0.0
