package app.clipforge.core.model.serialization

import app.clipforge.core.model.project.Keyframe
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.jsonPrimitive

/**
 * Enum serializer for the values a project file persists: a name this build does not know (a NEWER
 * app wrote it) decodes as [fallback] instead of failing the whole project — the same
 * forward-compatibility rule `ignoreUnknownKeys` gives to unknown fields.
 */
open class LenientEnumSerializer<T : Enum<T>>(private val fallback: T, values: Collection<T>) :
    KSerializer<T> {
    private val byName = values.associateBy { it.name }

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("clipforge.lenient.enum", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: T) = encoder.encodeString(value.name)

    override fun deserialize(decoder: Decoder): T = byName[decoder.decodeString()] ?: fallback
}

object FitModeSerializer :
    LenientEnumSerializer<app.clipforge.core.model.project.Transform.FitMode>(
        app.clipforge.core.model.project.Transform.FitMode.FIT,
        app.clipforge.core.model.project.Transform.FitMode.entries,
    )

object TextAlignmentSerializer :
    LenientEnumSerializer<app.clipforge.core.model.project.TextStyle.TextAlignment>(
        app.clipforge.core.model.project.TextStyle.TextAlignment.CENTER,
        app.clipforge.core.model.project.TextStyle.TextAlignment.entries,
    )

object AspectRatioSerializer :
    LenientEnumSerializer<app.clipforge.core.model.project.Canvas.AspectRatio>(
        app.clipforge.core.model.project.Canvas.AspectRatio.R16_9,
        app.clipforge.core.model.project.Canvas.AspectRatio.entries,
    )

object InterpolationSerializer :
    LenientEnumSerializer<Keyframe.Interpolation>(
        Keyframe.Interpolation.LINEAR,
        Keyframe.Interpolation.entries,
    )

/**
 * Keyframe list that DROPS entries animated by a property this build doesn't know: a keyframe
 * cannot fall back to another property (it would animate the wrong thing), so it is skipped.
 */
@OptIn(ExperimentalSerializationApi::class)
object LenientKeyframesSerializer :
    JsonTransformingSerializer<List<Keyframe>>(ListSerializer(Keyframe.serializer())) {
    private val knownProperties = Keyframe.KeyframeProperty.entries.map { it.name }.toSet()

    override fun transformDeserialize(element: JsonElement): JsonElement {
        if (element !is JsonArray) return element
        return JsonArray(
            element.filter { kf ->
                val property = (kf as? JsonObject)?.get("property") ?: return@filter false
                property.jsonPrimitive.content in knownProperties
            }
        )
    }
}
