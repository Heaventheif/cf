package app.clipforge.media.monitor

import android.content.Context
import android.os.PowerManager
import android.app.ActivityManager
import app.clipforge.media.api.ResourceSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ResourceMonitor: watches memory + thermal status and lowers preview quality automatically
 * under pressure. Initial version (P0-4): polled on demand; P1-F wires continuous monitoring.
 */
class ResourceMonitor(private val context: Context) : app.clipforge.media.api.ResourceWatching {

    private val _resources = MutableStateFlow(read(context))
    val resources: StateFlow<ResourceSnapshot> = _resources

    /** Polls current system state; returns it and updates the flow. */
    override fun refresh(): ResourceSnapshot {
        _resources.value = read(context)
        return _resources.value
    }

    companion object {
        const val LOW_RAM_THRESHOLD_MB = 512L

        fun read(context: Context): ResourceSnapshot {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val thermal = pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val availableMb = (memInfo?.availMem ?: 0L) / (1024 * 1024)
            val lowRam = memInfo?.lowMemory ?: false
            return ResourceSnapshot(
                thermalStatus = thermal,
                // THERMAL_STATUS_MODERATE (2) and above = real pressure.
                thermalPressure = thermal >= PowerManager.THERMAL_STATUS_MODERATE,
                memoryPressure = lowRam || availableMb < LOW_RAM_THRESHOLD_MB,
                availableRamMb = availableMb,
            )
        }
    }
}
