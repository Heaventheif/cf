package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.core.model.animation.TextAnimation
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R

/**
 * Text animation tab: entrance, exit and continuous motion of the selected text clip. Every
 * change lands as one undoable SetTextAnimationCommand (the preview samples it live).
 */
@Composable
internal fun TextAnimationSection(
    settings: TextAnimation.Settings?,
    onChange: (TextAnimation.Settings?) -> Unit,
) {
    val current = settings ?: TextAnimation.Settings()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioDropdown(
            label = stringResource(R.string.text_animation_entrance),
            options = TextAnimation.Entrance.entries.map { it to entranceLabel(it) },
            selected = current.entrance,
            onSelect = { onChange(current.copy(entrance = it).normalized()) },
        )
        if (current.entrance != TextAnimation.Entrance.NONE) {
            var inSeconds by remember(current.inDurationUs) {
                mutableFloatStateOf(current.inDurationUs / 1_000_000f)
            }
            StudioSliderRow(
                label = stringResource(R.string.text_animation_in_duration),
                value = inSeconds,
                onValueChange = { inSeconds = it },
                onValueChangeFinished = { onChange(current.copy(inDurationUs = (inSeconds * 1_000_000).toLong())) },
                valueRange = 0.1f..3f,
                defaultValue = 0.6f,
                formatValue = { "%.2f s".format(it) },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0.1f..3f)
            }
        }
        StudioDropdown(
            label = stringResource(R.string.text_animation_exit),
            options = TextAnimation.Exit.entries.map { it to exitLabel(it) },
            selected = current.exit,
            onSelect = { onChange(current.copy(exit = it).normalized()) },
        )
        if (current.exit != TextAnimation.Exit.NONE) {
            var outSeconds by remember(current.outDurationUs) {
                mutableFloatStateOf(current.outDurationUs / 1_000_000f)
            }
            StudioSliderRow(
                label = stringResource(R.string.text_animation_out_duration),
                value = outSeconds,
                onValueChange = { outSeconds = it },
                onValueChangeFinished = { onChange(current.copy(outDurationUs = (outSeconds * 1_000_000).toLong())) },
                valueRange = 0.1f..3f,
                defaultValue = 0.6f,
                formatValue = { "%.2f s".format(it) },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0.1f..3f)
            }
        }
        StudioDropdown(
            label = stringResource(R.string.text_animation_loop),
            options = TextAnimation.Loop.entries.map { it to loopLabel(it) },
            selected = current.loop,
            onSelect = { onChange(current.copy(loop = it).normalized()) },
        )
        if (current.loop != TextAnimation.Loop.NONE) {
            var speed by remember(current.loopSpeed) { mutableFloatStateOf(current.loopSpeed.toFloat()) }
            StudioSliderRow(
                label = stringResource(R.string.text_animation_speed),
                value = speed,
                onValueChange = { speed = it },
                onValueChangeFinished = { onChange(current.copy(loopSpeed = speed.toDouble())) },
                valueRange = 0.25f..4f,
                defaultValue = 1f,
                formatValue = { "%.2f×".format(it) },
            ) { v, onChange, onFinish ->
                ThinSlider(
                    value = v, onValueChange = onChange, onValueChangeFinished = onFinish,
                    valueRange = 0.25f..4f,
                )
            }
        }
    }
}

/** Settings with nothing active become null: the clip carries no animation entry at all. */
private fun TextAnimation.Settings.normalized(): TextAnimation.Settings? =
    if (TextAnimation.isActive(this)) this else null

@Composable
private fun entranceLabel(kind: TextAnimation.Entrance): String = when (kind) {
    TextAnimation.Entrance.NONE -> stringResource(R.string.anim_none)
    TextAnimation.Entrance.FADE -> stringResource(R.string.anim_fade)
    TextAnimation.Entrance.SLIDE -> stringResource(R.string.anim_slide)
    TextAnimation.Entrance.ZOOM -> stringResource(R.string.anim_zoom)
    TextAnimation.Entrance.POP -> stringResource(R.string.anim_pop)
    TextAnimation.Entrance.BOUNCE -> stringResource(R.string.anim_bounce)
    TextAnimation.Entrance.ROTATE -> stringResource(R.string.anim_rotate)
    TextAnimation.Entrance.FLIP -> stringResource(R.string.anim_flip)
    TextAnimation.Entrance.TYPEWRITER -> stringResource(R.string.anim_typewriter)
    TextAnimation.Entrance.BLUR -> stringResource(R.string.anim_blur)
    TextAnimation.Entrance.TRACKING -> stringResource(R.string.anim_tracking)
}

@Composable
private fun exitLabel(kind: TextAnimation.Exit): String = when (kind) {
    TextAnimation.Exit.NONE -> stringResource(R.string.anim_none)
    TextAnimation.Exit.FADE -> stringResource(R.string.anim_fade)
    TextAnimation.Exit.SLIDE -> stringResource(R.string.anim_slide)
    TextAnimation.Exit.ZOOM -> stringResource(R.string.anim_zoom)
    TextAnimation.Exit.POP -> stringResource(R.string.anim_pop)
    TextAnimation.Exit.BOUNCE -> stringResource(R.string.anim_bounce)
    TextAnimation.Exit.ROTATE -> stringResource(R.string.anim_rotate)
    TextAnimation.Exit.FLIP -> stringResource(R.string.anim_flip)
    TextAnimation.Exit.TYPEWRITER -> stringResource(R.string.anim_typewriter)
    TextAnimation.Exit.BLUR -> stringResource(R.string.anim_blur)
}

@Composable
private fun loopLabel(kind: TextAnimation.Loop): String = when (kind) {
    TextAnimation.Loop.NONE -> stringResource(R.string.anim_none)
    TextAnimation.Loop.FLOAT -> stringResource(R.string.loop_float)
    TextAnimation.Loop.WAVE -> stringResource(R.string.loop_wave)
    TextAnimation.Loop.PULSE -> stringResource(R.string.loop_pulse)
    TextAnimation.Loop.SWING -> stringResource(R.string.loop_swing)
    TextAnimation.Loop.WOBBLE -> stringResource(R.string.loop_wobble)
    TextAnimation.Loop.SHAKE -> stringResource(R.string.loop_shake)
    TextAnimation.Loop.BREATHING -> stringResource(R.string.loop_breathing)
    TextAnimation.Loop.FLICKER -> stringResource(R.string.loop_flicker)
    TextAnimation.Loop.GLITCH -> stringResource(R.string.loop_glitch)
    TextAnimation.Loop.BOUNCE -> stringResource(R.string.loop_bounce)
    TextAnimation.Loop.ROTATE -> stringResource(R.string.loop_rotate)
}
