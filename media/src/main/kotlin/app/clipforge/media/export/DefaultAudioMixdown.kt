package app.clipforge.media.export

import android.content.Context
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.api.AudioMixdownPort
import java.io.File

/** Default [AudioMixdownPort]: the shared [AudioMixdown] bound to the application context. */
class DefaultAudioMixdown(private val context: Context) : AudioMixdownPort {
    override fun expectsAudio(project: EditorProject, plan: TimelineRenderPlan): Boolean =
        AudioMixdown.expectsAudio(project, plan)

    override suspend fun renderWav(
        project: EditorProject,
        plan: TimelineRenderPlan,
        output: File,
    ): Boolean = AudioMixdown.render(
        context,
        AudioMixdown.contributionsFor(project, plan),
        plan.durationUs,
        output,
    )
}
