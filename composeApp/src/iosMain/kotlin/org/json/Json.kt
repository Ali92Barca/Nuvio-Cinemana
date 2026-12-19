package org.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Minimal org.json-compatible surface for iOS, backed by
 * kotlinx.serialization. It covers exactly the API the Cinemana/CEE
 * providers use on Android (opt accessors, put, has, length, Null,
 * toString), so the
 * provider sources can be shared verbatim between platforms.
 * Semantics follow org.json: opt* never throws, missing/null values
 * yield the fallback, numbers coerce from strings, and JSONObject.Null
 * serializes as JSON null. It is named Null, not org.json's NULL,
 * because Kotlin/Native exports it into the generated ObjC header
 * where NULL is a C macro and breaks header parsing (run 50478629454).
 */
class JSONObject {
    internal val map = LinkedHashMap<String, Any?>()

    constructor()

    constructor(json: String) {
        val parsed = Json.parseToJsonElement(json) as? JsonObject
            ?: throw IllegalArgumentException("Value cannot be converted to JSONObject")
        parsed.forEach { (key, value) -> map[key] = fromElement(value) }
    }

    internal constructor(source: Map<String, Any?>) {
        map.putAll(source)
    }

    companion object {
        val Null: Any = object {
            override fun toString(): String = "null"
        }
    }

    fun put(name: String, value: Any?): JSONObject {
        map[name] = value ?: Null
        return this
    }

    fun has(name: String): Boolean = map.containsKey(name)

    fun isNull(name: String): Boolean {
        val value = map[name]
        return value == null || value === Null
    }

    fun length(): Int = map.size

    fun keys(): Iterator<String> = map.keys.iterator()

    fun names(): JSONArray? = if (map.isEmpty()) null else JSONArray(map.keys.toList())

    fun remove(name: String): Any? = map.remove(name)

    fun opt(name: String): Any? = map[name]?.takeUnless { it === Null }

    fun optString(name: String): String = optString(name, "")

    fun optString(name: String, fallback: String): String =
        when (val value = map[name]) {
            null, Null -> fallback
            is String -> value
            else -> value.toString()
        }

    fun getString(name: String): String =
        optString(name).also {
            if (!has(name) || isNull(name)) throw IllegalArgumentException("No value for $name")
        }

    fun optInt(name: String): Int = optInt(name, 0)

    fun optInt(name: String, fallback: Int): Int = toIntOrNull(map[name]) ?: fallback

    fun optLong(name: String): Long = optLong(name, 0L)

    fun optLong(name: String, fallback: Long): Long = toLongOrNull(map[name]) ?: fallback

    fun optDouble(name: String): Double = optDouble(name, Double.NaN)

    fun optDouble(name: String, fallback: Double): Double = toDoubleOrNull(map[name]) ?: fallback

    fun optBoolean(name: String): Boolean = optBoolean(name, false)

    fun optBoolean(name: String, fallback: Boolean): Boolean =
        when (val value = map[name]) {
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull() ?: fallback
            else -> fallback
        }

    fun optJSONObject(name: String): JSONObject? = map[name] as? JSONObject

    fun optJSONArray(name: String): JSONArray? = map[name] as? JSONArray

    override fun toString(): String = toElement(this).toString()
}

class JSONArray {
    internal val list = mutableListOf<Any?>()

    constructor()

    constructor(json: String) {
        val parsed = Json.parseToJsonElement(json) as? JsonArray
            ?: throw IllegalArgumentException("Value cannot be converted to JSONArray")
        parsed.forEach { list.add(fromElement(it)) }
    }

    constructor(collection: Collection<*>) {
        collection.forEach { list.add(it ?: JSONObject.Null) }
    }

    constructor(array: Array<*>) {
        array.forEach { list.add(it ?: JSONObject.Null) }
    }

    fun put(value: Any?): JSONArray {
        list.add(value ?: JSONObject.Null)
        return this
    }

    fun put(index: Int, value: Any?): JSONArray {
        while (list.size <= index) list.add(JSONObject.Null)
        list[index] = value ?: JSONObject.Null
        return this
    }

    fun length(): Int = list.size

    fun isNull(index: Int): Boolean {
        val value = list.getOrNull(index)
        return value == null || value === JSONObject.Null
    }

    fun opt(index: Int): Any? = list.getOrNull(index)?.takeUnless { it === JSONObject.Null }

    fun optString(index: Int): String = optString(index, "")

    fun optString(index: Int, fallback: String): String =
        when (val value = list.getOrNull(index)) {
            null, JSONObject.Null -> fallback
            is String -> value
            else -> value.toString()
        }

    fun getString(index: Int): String =
        optString(index).also {
            if (index !in list.indices || isNull(index)) {
                throw IllegalArgumentException("No value at $index")
            }
        }

    fun optInt(index: Int): Int = optInt(index, 0)

    fun optInt(index: Int, fallback: Int): Int = toIntOrNull(list.getOrNull(index)) ?: fallback

    fun optLong(index: Int): Long = optLong(index, 0L)

    fun optLong(index: Int, fallback: Long): Long = toLongOrNull(list.getOrNull(index)) ?: fallback

    fun optDouble(index: Int): Double = optDouble(index, Double.NaN)

    fun optDouble(index: Int, fallback: Double): Double =
        toDoubleOrNull(list.getOrNull(index)) ?: fallback

    fun optBoolean(index: Int): Boolean = optBoolean(index, false)

    fun optBoolean(index: Int, fallback: Boolean): Boolean =
        when (val value = list.getOrNull(index)) {
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull() ?: fallback
            else -> fallback
        }

    fun optJSONObject(index: Int): JSONObject? = list.getOrNull(index) as? JSONObject

    fun optJSONArray(index: Int): JSONArray? = list.getOrNull(index) as? JSONArray

    fun remove(index: Int): Any? =
        if (index in list.indices) list.removeAt(index) else null

    override fun toString(): String = toElement(this).toString()
}

internal fun fromElement(element: JsonElement): Any? = when (element) {
    is JsonNull -> JSONObject.Null
    is JsonObject -> JSONObject(element.mapValues { (_, value) -> fromElement(value) })
    is JsonArray -> JSONArray().also { array ->
        element.forEach { array.list.add(fromElement(it)) }
    }
    is JsonPrimitive -> when {
        element.isString -> element.content
        element.booleanOrNull != null -> element.booleanOrNull
        element.longOrNull != null -> element.longOrNull
        element.doubleOrNull != null -> element.doubleOrNull
        else -> element.contentOrNull ?: JSONObject.Null
    }
}

internal fun toElement(value: Any?): JsonElement = when (value) {
    null, JSONObject.Null -> JsonNull
    is JSONObject -> JsonObject(value.map.mapValues { (_, entry) -> toElement(entry) })
    is JSONArray -> JsonArray(value.list.map(::toElement))
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Int -> JsonPrimitive(value)
    is Long -> JsonPrimitive(value)
    is Double -> JsonPrimitive(value)
    is Float -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value.toDouble())
    is Collection<*> -> JsonArray(value.map(::toElement))
    is Array<*> -> JsonArray(value.map(::toElement))
    is Map<*, *> -> JsonObject(
        value.entries.associate { (key, entry) -> key.toString() to toElement(entry) },
    )
    else -> JsonPrimitive(value.toString())
}

internal fun toIntOrNull(value: Any?): Int? = when (value) {
    is Number -> value.toInt()
    is String -> value.toIntOrNull() ?: value.toDoubleOrNull()?.toInt()
    else -> null
}

internal fun toLongOrNull(value: Any?): Long? = when (value) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong()
    else -> null
}

internal fun toDoubleOrNull(value: Any?): Double? = when (value) {
    is Number -> value.toDouble()
    is String -> value.toDoubleOrNull()
    else -> null
}
