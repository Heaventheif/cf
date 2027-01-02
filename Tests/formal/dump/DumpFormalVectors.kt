package app.clipforge.formal

import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.audio.AutoDuck
import app.clipforge.core.model.audio.FadeShape
import app.clipforge.core.model.effects.ColorSpaces
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.timeline.FrameTimeMath
import app.clipforge.core.model.transition.TransitionCatalog
import app.clipforge.core.model.transition.TransitionShapes
import app.clipforge.media.audio.dsp.Biquad
import java.io.File

/**
 * Emits the CSV vectors the formal checks consume (Tests/formal/README.md): the pure functions of
 * core-model (and the pure-Kotlin Biquad) sampled on fixed grids, so Z3 / Lean / Octave can be
 * compared against the production code instead of a re-typed formula.
 *
 * Usage: DumpFormalVectors <outputDir>
 */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "formal-vectors" })
    out.mkdirs()

    // 1. Frame grid: every frame start / index / timestamp for the common rates.
    File(out, "frame_grid.csv").bufferedWriter().use { w ->
        w.appendLine("num,den,kind,t,value")
        val rates =
            listOf(
                1 to 1,
                12 to 1,
                15 to 1,
                24 to 1,
                25 to 1,
                30 to 1,
                48 to 1,
                50 to 1,
                60 to 1,
                120 to 1,
                240 to 1,
                24000 to 1001,
                30000 to 1001,
                60000 to 1001,
                120000 to 1001,
            )
        for ((num, den) in rates) {
            w.appendLine("$num,$den,duration,0,${FrameTimeMath.frameDurationUs(num, den)}")
            for (i in 0L..200L) {
                val start = FrameTimeMath.frameStartUs(i, num, den)
                w.appendLine("$num,$den,start,$i,$start")
                w.appendLine(
                    "$num,$den,indexAtStart,$i,${FrameTimeMath.frameIndexAt(start, num, den)}"
                )
                w.appendLine("$num,$den,pts,$i,${FrameTimeMath.frameTimestampUs(i, num, den)}")
            }
            for (t in
                listOf(
                    0L,
                    1L,
                    999L,
                    16_666L,
                    16_667L,
                    33_333L,
                    33_334L,
                    41_708L,
                    41_709L,
                    123_456L,
                    1_000_000L,
                    10_000_000L,
                    3_600_000_000L,
                )) {
                w.appendLine("$num,$den,frameIndexAt,$t,${FrameTimeMath.frameIndexAt(t, num, den)}")
                w.appendLine("$num,$den,snap,$t,${FrameTimeMath.snapToFrame(t, num, den)}")
            }
            for (d in
                listOf(
                    0L,
                    1L,
                    999L,
                    1_000_000L,
                    9_999_999L,
                    10_000_000L,
                    10_000_001L,
                    3_600_000_000L,
                )) {
                w.appendLine("$num,$den,totalFrames,$d,${FrameTimeMath.totalFrames(d, num, den)}")
            }
        }
    }

    // 2. Keyframe easing: linear, ease-in, ease-out, ease-in-out on 0..1.
    File(out, "easing.csv").bufferedWriter().use { w ->
        w.appendLine("easing,t,value")
        for (e in Keyframe.Interpolation.entries) {
            val kfs =
                listOf(
                    Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),
                    Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 1.0, e),
                )
            for (i in 0..100) {
                val t = i * 10_000L
                w.appendLine(
                    "${e.name},$i,${KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, t, 0.0)}"
                )
            }
        }
    }

    // 3. Fade curves.
    File(out, "fade.csv").bufferedWriter().use { w ->
        w.appendLine("shape,t,gain")
        for (s in FadeShape.entries) for (i in 0..100) w.appendLine(
            "${s.name},$i,${s.gainAt(i / 100.0)}"
        )
    }

    // 4. HSV round trip and hue distance.
    File(out, "hsv.csv").bufferedWriter().use { w ->
        w.appendLine("r,g,b,h,s,v,rr,rg,rb")
        for (ri in 0..10) for (gi in 0..10) for (bi in 0..10) {
            val r = ri / 10f
            val g = gi / 10f
            val b = bi / 10f
            val hsv = ColorSpaces.hsv(floatArrayOf(r, g, b))
            val back = ColorSpaces.rgb(hsv)
            w.appendLine("$r,$g,$b,${hsv[0]},${hsv[1]},${hsv[2]},${back[0]},${back[1]},${back[2]}")
        }
    }

    // 5. Transition coverage: position per shape over a grid; alpha endpoints.
    File(out, "transition_position.csv").bufferedWriter().use { w ->
        w.appendLine("shape,cells,x,y,pos")
        val cellsList = listOf(1.0, 3.0, 4.0, 5.0, 6.0, 8.0)
        for (shape in TransitionCatalog.Shape.entries) for (cells in cellsList) for (i in
            0..40) for (j in 0..40) {
            val pos = TransitionShapes.position(shape, i / 40.0, j / 40.0, cells, 45.0)
            w.appendLine("$shape,$cells,${i / 40.0},${j / 40.0},$pos")
        }
    }
    File(out, "transition_alpha.csv").bufferedWriter().use { w ->
        w.appendLine("shape,progress,outgoing,x,y,alpha")
        for (shape in TransitionCatalog.Shape.entries) for (p in
            listOf(0.0, 0.25, 0.5, 0.75, 1.0)) for (out in listOf(false, true)) for (i in
            0..10) for (j in 0..10) {
            val a = TransitionShapes.alpha(shape, i / 10.0, j / 10.0, p, out, 0.02, 6.0, 0.0, false)
            w.appendLine("$shape,$p,$out,${i / 10.0},${j / 10.0},$a")
        }
    }

    // 6. Biquad coefficients (production RBJ code) for the stability and parity checks.
    File(out, "biquad.csv").bufferedWriter().use { w ->
        w.appendLine("type,f,q,gainDb,b0,b1,b2,a1,a2")
        for (type in Biquad.Type.entries) {
            for (f in
                listOf(
                    10.0,
                    20.0,
                    40.0,
                    50.0,
                    60.0,
                    90.0,
                    150.0,
                    200.0,
                    440.0,
                    1000.0,
                    5000.0,
                    10000.0,
                    20000.0,
                    21600.0,
                )) {
                for (q in listOf(0.05, 0.3, 0.707, 1.0, 3.0, 10.0, 30.0, 100.0)) {
                    for (gain in listOf(-24.0, -6.0, 0.0, 6.0, 24.0)) {
                        val b = Biquad(type, f, q, gain)
                        val c = BiquadCoefficients.of(b)
                        w.appendLine("$type,$f,$q,$gain,${c[0]},${c[1]},${c[2]},${c[3]},${c[4]}")
                    }
                }
            }
        }
    }

    // 7. Auto-duck envelope corners (production keyframes) for single-voice windows.
    File(out, "autoduck.csv").bufferedWriter().use { w ->
        w.appendLine("windowLength,attack,release,dip,timeUs,value")
        for (len in listOf(0L, 1L, 2L, 100L, 400L, 1_000L, 10_000L)) {
            for (att in listOf(0L, 100L, 5_000L)) for (rel in listOf(0L, 100L, 5_000L)) {
                val music = len + 2_000_000L
                val kfs =
                    AutoDuck.volumeKeyframes(
                        1_000_000L,
                        music,
                        listOf(AutoDuck.VoiceSpan(1_000_000L, 1_000_000L + len)),
                        AutoDuck.Params(attackUs = att, releaseUs = rel, dipDb = -12.0),
                    )
                if (kfs.isEmpty()) w.appendLine("$len,$att,$rel,0.25,0,1.0")
                for (k in kfs) w.appendLine(
                    "$len,$att,$rel,${AutoDuck.dipMultiplier(-12.0)},${k.timeUs},${k.value}"
                )
            }
        }
    }
    println("wrote vectors to ${out.absolutePath}")
}

/**
 * The production Biquad coefficients (private fields, read reflectively so the dump uses the
 * shipped code).
 */
object BiquadCoefficients {
    fun of(b: Biquad): DoubleArray =
        listOf("b0", "b1", "b2", "a1", "a2")
            .map { name ->
                Biquad::class.java.getDeclaredField(name).apply { isAccessible = true }.getDouble(b)
            }
            .toDoubleArray()
}
