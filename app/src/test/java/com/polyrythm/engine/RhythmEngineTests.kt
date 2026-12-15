package com.polyrythm.engine

import com.polyrythm.ui.canvas.GestureGeometry
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import kotlin.reflect.full.memberProperties

class RhythmEngineTests {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun refScene1LoadsCleanly() {
        val stream = javaClass.classLoader!!.getResourceAsStream("ref_scene_1.json")
            ?: error("ref_scene_1.json missing")
        val text = stream.bufferedReader().readText()
        val state = json.decodeFromString<SequencerState>(text)
        assertEquals(112f, state.bpm, 0.001f)
        assertEquals(ScaleType.DORIAN, state.scale)
        assertEquals(60, state.rootNoteMidi)
        assertEquals(TuningSystem.EDO_12, state.tuning)
        assertEquals(0xC0FFEE, state.scenes[0].seed)
        assertEquals(4, state.scenes[0].rings.size)
        assertEquals(VoiceType.KICK, state.scenes[0].rings[0].voiceType)
        assertEquals(0.4f, state.scenes[0].rings[3].duckAmount, 0.001f)
    }

    @Test
    fun bjorklundEuclideanInvariantsAndRotation() {
        val e38 = Bjorklund.generate(8, 3, 0)
        assertEquals(3, e38.count { it })
        assertArrayEquals(booleanArrayOf(true, false, false, true, false, false, true, false), e38)

        val e516 = Bjorklund.generate(16, 5, 0)
        assertEquals(5, e516.count { it })

        val e712 = Bjorklund.generate(12, 7, 0)
        assertEquals(7, e712.count { it })

        // Edge cases K=0 and K=N
        assertTrue(Bjorklund.generate(16, 0, 0).none { it })
        assertTrue(Bjorklund.generate(16, 16, 0).all { it })

        // Rotation wrap-around
        val rot2 = Bjorklund.generate(8, 3, 2)
        assertTrue(rot2[2])
        assertTrue(rot2[5])
        assertTrue(rot2[0])
    }

    @Test
    fun goldenAndManualPatterns() {
        val golden = Bjorklund.generateGolden(16, 5, 0)
        assertEquals(5, golden.count { it })

        val manual = Bjorklund.generateManual(8, 0b00010101, 1)
        assertEquals(3, manual.count { it })
        assertTrue(manual[1] && manual[3] && manual[5])
    }

    @Test
    fun symmetryOrderComputation() {
        assertEquals("D4", Bjorklund.symmetryLabel(Bjorklund.generate(16, 4, 0)))
        assertEquals("D3", Bjorklund.symmetryLabel(Bjorklund.generate(12, 3, 0)))
        assertNull(Bjorklund.symmetryLabel(Bjorklund.generate(16, 5, 0)))
        assertNull(Bjorklund.symmetryLabel(Bjorklund.generate(16, 0, 0)))
    }

    @Test
    fun scaleQuantizerTuningOffsets() {
        val edo12Fifth = ScaleQuantizer.centOffsetForDegree(ScaleType.DORIAN, TuningSystem.EDO_12, 4)
        assertEquals(700.0, edo12Fifth, 0.01)

        val justFifth = ScaleQuantizer.centOffsetForDegree(ScaleType.DORIAN, TuningSystem.JUST_5_LIMIT, 4)
        assertEquals(701.96, justFifth, 0.01)

        val edo19Octave = ScaleQuantizer.centOffsetForDegree(ScaleType.DORIAN, TuningSystem.EDO_19, 7)
        assertEquals(1200.0, edo19Octave, 0.01)
    }

    @Test
    fun ratioLockRoundingStability() {
        val rings = listOf(
            RingState(id = 0, steps = 16, pulses = 4, linkGroup = 1),
            RingState(id = 1, steps = 12, pulses = 3, linkGroup = 1, linkRatioNum = 3, linkRatioDen = 4)
        )
        // Repeatedly edit leader N and return to 16 -> follower must return to 12 without drift
        var cur = SmartMutator.updateStepsWithLink(rings, 0, 10)
        assertEquals(8, cur[1].steps) // round(10 * 3/4) = 8
        cur = SmartMutator.updateStepsWithLink(cur, 0, 16)
        assertEquals(12, cur[1].steps)
    }

    @Test
    fun notationParserAcceptAndReject() {
        val ok = NotationParser.parse("kick: E(4,16), noise_hat: E(7,16,2), x..x..x.")
        assertTrue(ok is NotationParser.ParseResult.Success)
        val rings = (ok as NotationParser.ParseResult.Success).rings
        assertEquals(3, rings.size)
        assertEquals(VoiceType.KICK, rings[0].voiceType)
        assertEquals(PatternSource.MANUAL, rings[2].patternSource)
        assertEquals(3, rings[2].pulses)

        val bad = NotationParser.parse("E(20,16)")
        assertTrue(bad is NotationParser.ParseResult.Failure)

        val tooMany = NotationParser.parse("E(1,4),E(1,4),E(1,4),E(1,4),E(1,4),E(1,4),E(1,4)")
        assertTrue(tooMany is NotationParser.ParseResult.Failure)
    }

    @Test
    fun sceneMorphFieldClassificationCompleteness() {
        val classifiedRing = SceneMorph.continuousRingFields +
            SceneMorph.discreteSnapRingFields +
            SceneMorph.hitMaskBlendedRingFields +
            SceneMorph.specialRuleRingFields +
            SceneMorph.unmorphedRingFields

        val actualRing = RingState::class.memberProperties.map { it.name }.toSet()
        assertEquals("Every RingState property must be classified in SceneMorph", actualRing, classifiedRing)

        val classifiedScene = SceneMorph.continuousSceneFields + SceneMorph.unmorphedSceneFields
        val actualScene = SceneState::class.memberProperties.map { it.name }.toSet()
        assertEquals("Every SceneState property must be classified in SceneMorph", actualScene, classifiedScene)
    }

    @Test
    fun gestureAxisLockedDisambiguation() {
        val cx = 500f
        val cy = 500f
        // Touch at 3 o'clock (700, 500): radial is +x, tangential is +y
        val radial = GestureGeometry.classifyDragAxis(700f, 500f, 750f, 505f, cx, cy, 16f)
        assertEquals(GestureGeometry.DragAxis.RADIAL_K, radial)

        val tangential = GestureGeometry.classifyDragAxis(700f, 500f, 705f, 550f, cx, cy, 16f)
        assertEquals(GestureGeometry.DragAxis.TANGENTIAL_R, tangential)
    }
}
