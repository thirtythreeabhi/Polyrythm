package com.polyrythm.engine

/**
 * Playable factory presets (§9 First-run & §11 REF-1).
 */
object FactoryPresets {

    fun refScene1(): SceneState = SceneState(
        id = 'A',
        name = "REF-1",
        seed = 0xC0FFEE,
        fxX = 0.5f,
        fxY = 0.2f,
        rings = listOf(
            RingState(id = 0, steps = 16, pulses = 4, rotation = 0, voiceType = VoiceType.KICK),
            RingState(
                id = 1, steps = 16, pulses = 7, rotation = 2,
                accentPulses = 3, probability = 0.85f, swing = 0.2f,
                voiceType = VoiceType.NOISE_HAT
            ),
            RingState(
                id = 2, steps = 12, pulses = 5, rotation = 0,
                clockMultiplier = ClockMultiplier.DOTTED,
                melodicMode = MelodicMode.CONTOUR,
                voiceType = VoiceType.PLUCK_STRING
            ),
            RingState(
                id = 3, steps = 8, pulses = 3, rotation = 1,
                clockMultiplier = ClockMultiplier.HALF,
                duckSourceRingId = 0, duckAmount = 0.4f,
                voiceType = VoiceType.FM_BELL
            ),
            RingState(id = 4, steps = 16, pulses = 3, rotation = 4, voiceType = VoiceType.RIM),
            RingState(id = 5, steps = 12, pulses = 2, rotation = 0, voiceType = VoiceType.AMBIENT_PAD)
        )
    )

    fun afroCuban128(): SceneState = SceneState(
        id = 'A',
        name = "Afro 12/8",
        seed = 0xAF2012,
        fxX = 0.5f,
        fxY = 0.22f,
        rings = listOf(
            RingState(id = 0, steps = 12, pulses = 3, rotation = 0, voiceType = VoiceType.KICK),
            RingState(id = 1, steps = 12, pulses = 7, rotation = 0, accentPulses = 3, voiceType = VoiceType.RIM),
            RingState(
                id = 2, steps = 12, pulses = 5, rotation = 2,
                voiceType = VoiceType.MARIMBA, melodicMode = MelodicMode.CONTOUR, baseOctave = 3
            ),
            RingState(
                id = 3, steps = 8, pulses = 5, rotation = 1,
                clockMultiplier = ClockMultiplier.DOTTED,
                voiceType = VoiceType.NOISE_HAT, swing = 0.15f, probability = 0.9f
            ),
            RingState(id = 4, steps = 16, pulses = 4, rotation = 2, voiceType = VoiceType.PLUCK_STRING),
            RingState(id = 5, steps = 12, pulses = 2, rotation = 0, voiceType = VoiceType.AMBIENT_PAD)
        )
    )

    fun reichPhasing(): SceneState = SceneState(
        id = 'B',
        name = "Reich 3:4",
        seed = 0x3E1C4,
        fxX = 0.52f,
        fxY = 0.35f,
        fillStyle = FillStyle.ROTATION_SWEEP,
        rings = listOf(
            RingState(id = 0, steps = 16, pulses = 4, rotation = 0, voiceType = VoiceType.KICK, volume = 0.7f),
            RingState(id = 1, steps = 12, pulses = 5, rotation = 0, voiceType = VoiceType.ELECTRIC_KEYS, baseOctave = 3),
            RingState(id = 2, steps = 12, pulses = 5, rotation = 1, voiceType = VoiceType.PLUCK_STRING, baseOctave = 4, pan = 0.35f),
            RingState(id = 3, steps = 16, pulses = 7, rotation = 3, voiceType = VoiceType.FM_BELL, baseOctave = 4, pan = -0.35f),
            RingState(id = 4, steps = 8, pulses = 3, rotation = 0, voiceType = VoiceType.FM_PERC),
            RingState(id = 5, steps = 16, pulses = 2, rotation = 0, voiceType = VoiceType.AMBIENT_PAD)
        )
    )

    fun sevenOverFour(): SceneState = SceneState(
        id = 'C',
        name = "7 over 4",
        seed = 0x704F04,
        fxX = 0.48f,
        fxY = 0.28f,
        fillStyle = FillStyle.RATCHET_ROLL,
        rings = listOf(
            RingState(id = 0, steps = 16, pulses = 4, rotation = 0, voiceType = VoiceType.KICK),
            RingState(id = 1, steps = 14, pulses = 7, rotation = 0, voiceType = VoiceType.FM_PERC, ratchetChance = 0.15f),
            RingState(id = 2, steps = 16, pulses = 9, rotation = 2, voiceType = VoiceType.NOISE_HAT, probability = 0.85f),
            RingState(
                id = 3, steps = 7, pulses = 3, rotation = 0,
                voiceType = VoiceType.PLUCK_STRING, duckSourceRingId = 0, duckAmount = 0.45f
            ),
            RingState(id = 4, steps = 12, pulses = 5, rotation = 1, voiceType = VoiceType.MARIMBA),
            RingState(id = 5, steps = 8, pulses = 1, rotation = 0, voiceType = VoiceType.AMBIENT_PAD)
        )
    )

    fun ambientPocket(): SceneState = SceneState(
        id = 'D',
        name = "Metro Drift",
        seed = 0xD21F7,
        fxX = 0.42f,
        fxY = 0.48f,
        fillStyle = FillStyle.DROPOUT,
        rings = listOf(
            RingState(id = 0, steps = 16, pulses = 2, rotation = 0, voiceType = VoiceType.KICK, filterCutoff = 0.55f),
            RingState(id = 1, steps = 16, pulses = 5, rotation = 4, voiceType = VoiceType.RIM, probability = 0.7f),
            RingState(id = 2, steps = 13, pulses = 5, rotation = 0, voiceType = VoiceType.MARIMBA, clockMultiplier = ClockMultiplier.HALF),
            RingState(id = 3, steps = 11, pulses = 4, rotation = 2, voiceType = VoiceType.AMBIENT_PAD, baseOctave = 3),
            RingState(id = 4, steps = 16, pulses = 6, rotation = 1, voiceType = VoiceType.FM_BELL),
            RingState(id = 5, steps = 8, pulses = 3, rotation = 0, voiceType = VoiceType.PLUCK_STRING)
        )
    )

    fun defaultSequencerState(): SequencerState = SequencerState(
        schemaVersion = 1,
        ringCount = 4,
        isPlaying = false,
        bpm = 112f,
        activeSceneIndex = 0,
        scenes = listOf(
            afroCuban128(),
            reichPhasing(),
            sevenOverFour(),
            ambientPocket()
        ),
        selectedRingId = 0,
        scale = ScaleType.DORIAN,
        rootNoteMidi = 60,
        tuning = TuningSystem.EDO_12
    )
}
