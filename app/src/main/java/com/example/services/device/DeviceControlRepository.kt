package com.example.services.device

import com.example.data.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Coordinates end-to-end Android device control:
 * Natural language -> VoiceCommandParser -> DeviceActionValidator ->
 * Confirmation check -> DeviceActionExecutor -> DeviceActionHistory.
 */
class DeviceControlRepository(
    val capabilityManager: DeviceCapabilityManager,
    val permissionManager: PermissionManager,
    private val parser: VoiceCommandParser,
    private val validator: DeviceActionValidator,
    private val executor: DeviceActionExecutor,
    private val history: DeviceActionHistory? = null,
    private val idempotencyGuard: ActionIdempotencyGuard = ActionIdempotencyGuard.GLOBAL
) : DeviceControlServiceContract {

    fun observeActionHistory(userId: String): Flow<List<DeviceActionRecord>> =
        history?.observeHistory(userId) ?: emptyFlow()

    fun captureStatusSnapshot(): DeviceStatusSnapshot = capabilityManager.captureStatusSnapshot()

    fun auditPermissions(): List<ManagedPermissionInfo> = permissionManager.auditAllPermissions()

    fun capabilityMatrix(): List<DeviceCapabilityItem> = capabilityManager.capabilityMatrix()

    /**
     * Attempts to interpret and handle [input] as an Android device command.
     * Returns `null` if [input] is a general conversational prompt (not a device command).
     */
    suspend fun processNaturalLanguageCommand(
        input: String,
        modelId: String = UserPreferences.DEFAULT_GEMINI_MODEL
    ): DeviceExecutionResult? {
        val parsed = parser.parse(input, modelId) ?: return null
        return processStructuredCommand(parsed, confirmed = false)
    }

    /**
     * Executes clear, safe, single-step local device commands immediately on-device
     * (<100ms, zero cloud latency, no unnecessary confirmation prompts).
     * Returns `null` for conversational prompts, sensitive actions, or multi-step workflows
     * so they proceed cleanly to the full Gemini tool-calling agent.
     */
    suspend fun tryExecuteSafeLocalFastPath(
        input: String,
        callsign: String = "Nova"
    ): DeviceExecutionResult? {
        val parsed = parser.parseLocally(input, callsign) ?: return null
        if (!parser.isSafeSingleStepFastPath(input, parsed)) return null
        val validated = validator.validate(parsed) as? DeviceActionValidator.ValidationOutcome.Valid ?: return null
        if (validated.command.requiresConfirmation) return null

        val isReadOnlyQuery = validated.command.action in READ_ONLY_FAST_PATH_ACTIONS
        val dedupKey = ActionIdempotencyGuard.keyFor(
            "fast_path_${validated.command.action.wireId}",
            validated.command.target,
            validated.command.value?.toString().orEmpty()
        )
        if (!isReadOnlyQuery && idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.DEVICE_ACTION_WINDOW_MS)) {
            return DeviceExecutionResult.Executed(
                action = validated.command.action,
                message = "Already executed that command a moment ago."
            )
        }
        val outcome = processStructuredCommand(validated.command, confirmed = true)
        if (!isReadOnlyQuery && outcome is DeviceExecutionResult.Executed) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return outcome
    }

    private companion object {
        val READ_ONLY_FAST_PATH_ACTIONS: Set<DeviceActionType> = setOf(
            DeviceActionType.GET_BATTERY_STATUS,
            DeviceActionType.GET_STORAGE_INFO,
            DeviceActionType.GET_DEVICE_INFO,
            DeviceActionType.GET_DATE_TIME,
            DeviceActionType.GET_BRIGHTNESS
        )
    }

    /**
     * Validates and executes a structured command, honoring confirmation rules.
     */
    suspend fun processStructuredCommand(
        command: StructuredDeviceCommand,
        confirmed: Boolean
    ): DeviceExecutionResult {
        when (val validation = validator.validate(command)) {
            is DeviceActionValidator.ValidationOutcome.Rejected -> {
                val result = DeviceExecutionResult.Unsupported(
                    explanation = validation.reason,
                    suggestedSettingsTarget = validation.suggestedSettingsTarget
                )
                logOutcome(
                    command = command,
                    status = DeviceActionRecord.STATUS_UNSUPPORTED,
                    summary = validation.reason
                )
                return result
            }

            is DeviceActionValidator.ValidationOutcome.Valid -> {
                val validated = validation.command
                if (validated.requiresConfirmation && !confirmed) {
                    val desc = validated.confirmationDescription.ifBlank {
                        "Confirm action: ${validated.action.displayName}?"
                    }
                    logOutcome(
                        command = validated,
                        status = DeviceActionRecord.STATUS_NEEDS_CONFIRMATION,
                        summary = desc
                    )
                    return DeviceExecutionResult.NeedsConfirmation(
                        command = validated,
                        description = desc
                    )
                }

                val result = executor.execute(validated)
                logExecutionResult(validated, result)
                return result
            }
        }
    }

    suspend fun cancelPendingCommand(command: StructuredDeviceCommand) {
        logOutcome(
            command = command,
            status = DeviceActionRecord.STATUS_CANCELLED,
            summary = "Cancelled by user before execution."
        )
    }

    suspend fun openSettingsFallback(target: String, rawLabel: String = "Open $target settings"): DeviceExecutionResult {
        val cmd = StructuredDeviceCommand(
            rawCommand = rawLabel,
            action = DeviceActionType.OPEN_SETTINGS,
            target = target
        )
        return processStructuredCommand(cmd, confirmed = true)
    }

    suspend fun clearHistory(): Result<Int> =
        history?.clearAllHistory() ?: Result.success(0)

    override suspend fun executeCommand(
        intentName: String,
        parameters: Map<String, String>
    ): Result<String> {
        val action = DeviceActionType.fromWireId(intentName)
            ?: return Result.failure(IllegalArgumentException("Unsupported action identifier: $intentName"))
        val cmd = StructuredDeviceCommand(
            rawCommand = parameters["raw"] ?: "$intentName ${parameters["target"].orEmpty()}".trim(),
            action = action,
            target = parameters["target"].orEmpty(),
            value = parameters["value"]?.toIntOrNull(),
            requiresConfirmation = parameters["requires_confirmation"]?.toBooleanStrictOrNull() ?: false
        )
        return when (val result = processStructuredCommand(cmd, confirmed = parameters["confirmed"] == "true")) {
            is DeviceExecutionResult.Executed -> Result.success(result.message)
            is DeviceExecutionResult.NeedsConfirmation -> Result.success(result.description)
            is DeviceExecutionResult.PermissionRequired -> Result.failure(SecurityException(result.rationale))
            is DeviceExecutionResult.Unsupported -> Result.failure(UnsupportedOperationException(result.explanation))
            is DeviceExecutionResult.Failed -> Result.failure(IllegalStateException(result.message))
        }
    }

    private suspend fun logExecutionResult(
        command: StructuredDeviceCommand,
        result: DeviceExecutionResult
    ) {
        when (result) {
            is DeviceExecutionResult.Executed -> logOutcome(
                command = command,
                status = DeviceActionRecord.STATUS_SUCCESS,
                summary = result.message
            )
            is DeviceExecutionResult.PermissionRequired -> logOutcome(
                command = command,
                status = DeviceActionRecord.STATUS_PERMISSION_REQUIRED,
                summary = result.rationale
            )
            is DeviceExecutionResult.Unsupported -> logOutcome(
                command = command,
                status = DeviceActionRecord.STATUS_UNSUPPORTED,
                summary = result.explanation
            )
            is DeviceExecutionResult.Failed -> logOutcome(
                command = command,
                status = DeviceActionRecord.STATUS_FAILED,
                summary = result.message
            )
            is DeviceExecutionResult.NeedsConfirmation -> logOutcome(
                command = command,
                status = DeviceActionRecord.STATUS_NEEDS_CONFIRMATION,
                summary = result.description
            )
        }
    }

    private suspend fun logOutcome(
        command: StructuredDeviceCommand,
        status: String,
        summary: String
    ) {
        history?.recordAction(
            command = command.rawCommand,
            parsedIntent = command.intentSignature(),
            actionAttempted = command.action,
            resultStatus = status,
            resultSummary = summary
        )
    }
}
