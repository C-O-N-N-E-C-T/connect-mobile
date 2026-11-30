package com.connect.mobile.sos.standby.system

import com.connect.mobile.data.victims.retention.RetentionWorkerFactory
import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** OSP-87 (#4, D13, D14): öz denetim işinin sabitleri ve isteği (girdi verisi yok, kısıt yok, 15 dk). */
class SelfCheckWorkTest {
    @Test fun requestIsPeriodic15MinutesWithoutInputDataOrConstraints() {
        val spec = WorkManagerSelfCheckScheduler.request().workSpec
        assertEquals(StandbySelfCheckWorker::class.java.name, spec.workerClassName)
        assertEquals(TimeUnit.MINUTES.toMillis(15), spec.intervalDuration)
        assertTrue("girdi verisi olmamalı (WorkManager DB'si şifresiz)", spec.input.keyValueMap.isEmpty())
        assertFalse(spec.constraints.requiresBatteryNotLow())
        assertFalse(spec.constraints.requiresCharging())
        assertEquals(NetworkType.NOT_REQUIRED, spec.constraints.requiredNetworkType)
    }

    @Test fun uniqueNameDiffersFromRetentionWork() {
        assertEquals("connect.standby.selfcheck", WorkManagerSelfCheckScheduler.UNIQUE_NAME)
        assertEquals(15L, WorkManagerSelfCheckScheduler.INTERVAL_MINUTES)
    }

    @Test fun retentionFactoryLeavesSelfCheckWorkerToReflection() {
        // OSP-85 fabrikası tanımadığı işçide null döner; WorkManager varsayılan (yansıma) fabrikasına düşer.
        assertFalse(RetentionWorkerFactory.handles(StandbySelfCheckWorker::class.java.name))
    }
}
