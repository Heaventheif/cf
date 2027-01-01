package app.clipforge.core.model.serialization

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `EditorProject.extras` round-trip. */
internal object ExtrasRoundTrip {

    /** True when [descriptor] describes a @Serializable class with an `extras` field. */
    private fun SerialDescriptor.hasExtrasField(): Boolean {
        for (i in 0 until elementsCount) {
            if (getElementName(i) == "extras") return true
        }
        return false
    }

    /** Decode side: move every unknown key into the `extras` bucket. */
    fun collectUnknownKeys(element: JsonElement, descriptor: SerialDescriptor): JsonElement =
        walk(element, descriptor, decode = true)

    /** Encode side: merge `extras` back; known fields win. */
    fun flattenExtras(element: JsonElement, descriptor: SerialDescriptor): JsonElement =
        walk(element, descriptor, decode = false)

    private fun walk(element: JsonElement, descriptor: SerialDescriptor, decode: Boolean): JsonElement {
        when (element) {
            is JsonPrimitive, is JsonNull -> return element
            is JsonArray -> {
                if (descriptor.kind == StructureKind.LIST) {
                    val inner = descriptor.getElementDescriptor(0)
                    return JsonArray(element.map { walk(it, inner, decode) })
                }
                return element
            }
            is JsonObject -> when (descriptor.kind) {
                StructureKind.MAP -> {
                    val valueDesc = descriptor.getElementDescriptor(1)
                    return JsonObject(element.mapValues { walk(it.value, valueDesc, decode) })
                }
                StructureKind.CLASS, StructureKind.OBJECT -> {
                    val knownIndex = HashMap<String, Int>(descriptor.elementsCount)
                    for (i in 0 until descriptor.elementsCount) knownIndex[descriptor.getElementName(i)] = i
                    val fields =
                        if (descriptor.hasExtrasField()) transformObject(element, knownIndex, decode)
                        else element.toMap()
                    // Recurse into known fields only; unknown/extras content is
                    // passed through VERBATIM (it belongs to a newer schema).
                    return JsonObject(fields.mapValues { (name, value) ->
                        val index = knownIndex[name]
                        if (index != null) walk(value, descriptor.getElementDescriptor(index), decode)
                        else value
                    })
                }
                else -> return element
            }
        }
    }

    /** Applies the extras bookkeeping for one object at an extras-capable position. */
    private fun transformObject(
        element: JsonObject,
        knownIndex: Map<String, Int>,
        decode: Boolean,
    ): Map<String, JsonElement> {
        if (decode) {
            // Split incoming keys: known stay, unknown move into `extras`
            // (merged with an explicitly present `extras` object, if any).
            val unknown = LinkedHashMap<String, JsonElement>()
            val out = LinkedHashMap<String, JsonElement>()
            for ((k, v) in element) {
                if (k in knownIndex) out[k] = v else unknown[k] = v
            }
            if (unknown.isEmpty()) return out
            val existing = out["extras"] as? JsonObject
            val mergedExtras = LinkedHashMap<String, JsonElement>()
            if (existing != null) mergedExtras.putAll(existing)
            mergedExtras.putAll(unknown)
            out["extras"] = JsonObject(mergedExtras)
            return out
        } else {
            // Flatten: extras content goes in first (known keys overwrite on collision — real fields
            // always win), the "extras" key is dropped (empty extras disappear entirely from the output).
            val extrasField = element["extras"] as? JsonObject
            val merged = LinkedHashMap<String, JsonElement>()
            if (extrasField != null && extrasField.isNotEmpty()) merged.putAll(extrasField)
            for ((k, v) in element) {
                if (k != "extras") merged[k] = v
            }
            return merged
        }
    }
}
