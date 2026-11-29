package com.example.services.voice

import com.example.core.state.OrbState
import kotlinx.coroutines.flow.StateFlow

/**
 * Contract prepared for Part 2: Android Speech-to-Text, Text-to-Speech,
 * and continuous voice assistant conversation pipeline.
 */
interface VoiceServiceContract {
    val orbState: StateFlow<OrbState>
    val partialTranscript: StateFlow<String>
    fun startListening()
    fun stopListening()
    fun speak(text: String)
    fun stopSpeaking()
}
