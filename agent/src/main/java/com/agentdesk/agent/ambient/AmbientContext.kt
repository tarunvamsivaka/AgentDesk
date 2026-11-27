package com.agentdesk.agent.ambient

/**
 * Read-only snapshot of ambient device and context conditions used by [AmbientTriggerEngine].
 *
 * Modelled as a pure value object so it can be constructed deterministically in unit tests
 * without requiring any Android system services.
 *
 * @param hourOfDay          Current hour in 24-hour format [0..23].
 * @param batteryPercent     Current battery level [0..100].
 * @param isCharging         True if the device is charging or fully charged.
 * @param upcomingEventTitles Titles of calendar events starting within the next 60 minutes
 *                           (may be empty if READ_CALENDAR permission is not granted or no events).
 */
data class AmbientContext(
    val hourOfDay: Int,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val upcomingEventTitles: List<String> = emptyList()
) {
    init {
        require(hourOfDay in 0..23) { "hourOfDay must be in [0, 23], was $hourOfDay" }
        require(batteryPercent in 0..100) { "batteryPercent must be in [0, 100], was $batteryPercent" }
    }
}
