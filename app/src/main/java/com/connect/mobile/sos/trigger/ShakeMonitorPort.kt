package com.connect.mobile.sos.trigger

/**
 * OSP-90 (`FR-V-07`): Yalnızca `Standby` durumunda ivmeölçer dinleyicisini çalıştıran port
 * (`android.*` import'u yoktur; saf katmandan test edilebilir).
 */
interface ShakeMonitorPort {
    fun start()
    fun stop()

    companion object {
        val NO_OP: ShakeMonitorPort = object : ShakeMonitorPort {
            override fun start() = Unit
            override fun stop() = Unit
        }
    }
}
