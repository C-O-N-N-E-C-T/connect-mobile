package com.connect.mobile

import android.app.Application
import androidx.work.Configuration
import com.connect.mobile.data.LocalDataModule
import com.connect.mobile.util.AppLogger

/**
 * OSP-85: WorkManager otomatik başlatılmaz (manifestte WorkManagerInitializer kaldırıldı); ilk
 * `WorkManager.getInstance()` çağrısında bu sınıfın [workManagerConfiguration]'ı ile isteğe bağlı başlar.
 * Uygulama getInstance'ı günlük temizlik işini planlarken (yalnızca şifreli DB dosyası varken ya da DB ilk
 * kez oluşturulduğunda) ve OSP-87 (#4, D14) nöbet öz denetimini planlarken (nöbet ya da SOS başlayınca)
 * çağırır. Bu yüzden yalnızca Afetzede modunda kullanılan cihazda da WorkManager ve onun şifresiz iç DB'si
 * açılır; öz denetim işinin girdi verisi (input Data) yoktur. Planlanmış iş varsa
 * sistem işi çalıştırırken WorkManager'ı kendisi başlatır. İşçi bağımlılıklarını kendi fabrikamızdan alır.
 */
class ConnectApplication : Application(), Configuration.Provider {
    // Her iş parçacığından güvenle kurulabilir (bkz. LocalDataModule); WorkManager arka planda erişebilir.
    val localData: LocalDataModule by lazy {
        LocalDataModule(this, AppLogger.android(enabled = BuildConfig.DEBUG))
    }

    val container: AppContainer by lazy { AppContainer(this, localData) }

    override val workManagerConfiguration: Configuration
        get() = localData.workManagerConfiguration
}
