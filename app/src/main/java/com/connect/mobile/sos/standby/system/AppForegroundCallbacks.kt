package com.connect.mobile.sos.standby.system

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.connect.mobile.sos.standby.StandbySosController

/**
 * OSP-87 (#4, review M2): uygulamanın herhangi bir ekranı görünür olunca denetleyiciye haber verir; durum
 * Off değilse ve servis çalışmıyorsa servis yeniden başlatılır. Yeni bağımlılık (lifecycle-process) gerekmez;
 * StandbyModule kayıt eder (AppContainer ve UI dosyaları değişmez).
 */
class AppForegroundCallbacks(private val controller: StandbySosController) : Application.ActivityLifecycleCallbacks {
    override fun onActivityStarted(activity: Activity) = controller.onAppForeground()

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
