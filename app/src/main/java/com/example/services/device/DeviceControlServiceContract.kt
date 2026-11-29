package com.example.services.device

/**
 * Contract prepared for Part 3: Android device control, voice command routing,
 * runtime permission auditing, and privacy controls.
 */
interface DeviceControlServiceContract {
    suspend fun executeCommand(intentName: String, parameters: Map<String, String>): Result<String>
}
