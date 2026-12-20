package com.connect.mobile

import android.content.Context
import android.os.Build
import androidx.datastore.dataStoreFile
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.connect.mobile.auth.LoginUseCase
import com.connect.mobile.auth.LogoutUseCase
import com.connect.mobile.auth.SessionBootstrap
import com.connect.mobile.auth.grant.AndroidMonotonicClock
import com.connect.mobile.auth.grant.AppLockState
import com.connect.mobile.auth.grant.GrantAnchorStore
import com.connect.mobile.auth.grant.OfflineGrantChecker
import com.connect.mobile.auth.grant.OfflineGrantPolicy
import com.connect.mobile.config.AppConfig
import com.connect.mobile.data.backend.AuthBackend
import com.connect.mobile.data.backend.AuthBackendFactory
import com.connect.mobile.data.backend.KtorSyncBackend
import com.connect.mobile.data.LocalDataModule
import com.connect.mobile.data.crypto.AndroidKeystoreMasterKey
import com.connect.mobile.data.db.DbKeyProvider
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.data.device.DeviceIdProvider
import com.connect.mobile.data.grant.DataStoreGrantAnchorStore
import com.connect.mobile.victim.profile.DataStoreVictimProfileStore
import com.connect.mobile.victim.profile.ProfilePacketInputs
import com.connect.mobile.victim.profile.VictimProfileStore
import com.connect.mobile.victim.profile.VictimProfileViewModel
import com.connect.mobile.data.network.HttpClientFactory
import com.connect.mobile.data.network.NetworkMonitor
import com.connect.mobile.data.session.AeadSupplier
import com.connect.mobile.data.session.DataStoreSessionStore
import com.connect.mobile.data.session.EncryptedSessionStore
import com.connect.mobile.data.session.SessionStore
import com.connect.mobile.data.supabase.AutoRefreshController
import com.connect.mobile.data.supabase.LazyAuthGateway
import com.connect.mobile.data.supabase.NotConfiguredAuthGateway
import com.connect.mobile.data.supabase.SupabaseAuthGateway
import com.connect.mobile.data.supabase.SupabaseKtAuthGateway
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.relay.DefaultRelayController
import com.connect.mobile.relay.RelayConsentStore
import com.connect.mobile.relay.system.DataStoreRelayConsentStore
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayDedupCache
import com.connect.mobile.relay.RelayEngine
import com.connect.mobile.relay.RelayRunner
import com.connect.mobile.relay.RelayScheduler
import com.connect.mobile.relay.RelayServiceLauncher
import com.connect.mobile.relay.system.AndroidRelayEnvironment
import com.connect.mobile.relay.system.AndroidRelayServiceLauncher
import com.connect.mobile.relay.system.JsonlRelayLog
import com.connect.mobile.relay.system.StickyBatteryReader
import com.connect.mobile.relay.system.toAndroidScanMode
import com.connect.mobile.sos.broadcast.system.AndroidBleAdvertiser
import kotlin.random.Random
import com.connect.mobile.readiness.StandbyReadiness
import com.connect.mobile.readiness.system.AndroidReadinessProbe
import com.connect.mobile.ble.scan.BleScannerPort
import com.connect.mobile.ble.scan.ScanStartThrottle
import com.connect.mobile.ble.scan.system.AndroidBleScanner
import com.connect.mobile.experiment.ExperimentEnvironment
import com.connect.mobile.experiment.ExperimentHooks
import com.connect.mobile.experiment.ExperimentHooksProvider
import com.connect.mobile.rescuer.scan.FileObservationLogSink
import com.connect.mobile.rescuer.scan.RescuerScanController
import com.connect.mobile.rescuer.scan.RescuerScanProbe
import com.connect.mobile.rescuer.scan.ScanPacketProcessor
import com.connect.mobile.rescuer.scan.system.AndroidRescuerScanHost
import com.connect.mobile.rescuer.scan.system.AndroidRescuerScanProbe
import com.connect.mobile.sos.broadcast.system.AndroidBluetoothStateSource
import com.connect.mobile.sos.standby.StandbyModule
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.trigger.EarthquakeNotificationFilter
import com.connect.mobile.sos.trigger.ShakeDetector
import com.connect.mobile.sos.trigger.ShakeMonitorPort
import com.connect.mobile.sos.trigger.system.AndroidNotificationPackageVerifier
import com.connect.mobile.sos.trigger.system.AndroidShakeMonitor
import com.connect.mobile.sync.EmptyOutboxStore
import com.connect.mobile.system.BootWallFloor
import com.connect.mobile.sync.ReconnectSync
import com.connect.mobile.ui.AppModeViewModel
import com.connect.mobile.ui.readiness.ReadinessViewModel
import com.connect.mobile.ui.sos.SosViewModel
import com.connect.mobile.ui.RescuerAuthViewModel
import com.connect.mobile.ui.mission.RescuerScanViewModel
import com.connect.mobile.ui.victim.relay.RelaySettingsViewModel
import com.connect.mobile.util.AppLogger
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Clock

/**
 * Manual dependency injection (about ten objects, one module: no DI framework).
 *
 * OSP-85: şifreli yerel veri katmanı [localData] ayrı modüldedir (WorkManager onu arka plan iş
 * parçacığından, bu konteyner kurulmadan kullanabilir); burada yalnızca dışarı açılır.
 */
class AppContainer(context: Context, val localData: LocalDataModule) {
    private val appContext = context.applicationContext

    val config: AppConfig = AppConfig.fromBuildConfig()
    val log: AppLogger = AppLogger.android(enabled = BuildConfig.DEBUG)

    // OSP-75: süreç ömrü boyunca yaşayan arka plan işleri (yenileme denetleyicisi vb.).
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // OSP-75: Tink AEAD ile tamamı şifrelenmiş DataStore (files/datastore/connect_session.enc).
    // OSP-74'ün düz metin dosyası varsa ilk okumada taşınır ve silinir. Keystore kullanılamazsa
    // düz metne düşülmez: okuma/yazma IOException ile başarısız olur (fail-closed).
    val sessionStore: SessionStore = EncryptedSessionStore.create(
        produceFile = { appContext.dataStoreFile(EncryptedSessionStore.FILE_NAME) },
        aeadSupplier = sessionAeadSupplier(),
        legacyFile = appContext.dataStoreFile(DataStoreSessionStore.FILE_NAME),
    )

    // OSP-75: SQLCipher parolası. OSP-85: LocalDataModule'e taşındı (gerçek DB dosyasına bağlı).
    val dbKeyProvider: DbKeyProvider get() = localData.dbKeyProvider

    // OSP-85: keşfedilen afetzedeler, yakalamalar ve saha notları (şifreli Room/SQLCipher).
    val victimRepository: VictimRepository get() = localData.victimRepository

    // OSP-75: çevrimiçi + ön plan + oturum varken token yenilenir, değilse durdurulur.
    private val networkMonitor = NetworkMonitor(appContext, log).also { it.start() }

    // ProcessLifecycleOwner ana iş parçacığında güncellenir; StateFlow'u okumak her iş parçacığından güvenli.
    // STARTED = en az bir Activity görünür (ön plan).
    private val processLifecycle = ProcessLifecycleOwner.get().lifecycle
    private val isForeground = processLifecycle.currentStateFlow
        .map { it.isAtLeast(Lifecycle.State.STARTED) }
        .stateIn(appScope, SharingStarted.Eagerly, processLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))

    // OSP-73: monoton saat (elapsedRealtime + BOOT_COUNT).
    private val monotonicClock = AndroidMonotonicClock(appContext.contentResolver)

    // OSP-73: süreç başında kilitli; >15 dk arka plan sonrası yeniden kilitlenir. Gözlemci ana iş
    // parçacığında senkron çağrılır, böylece kilit ilk kare çizilmeden önce devreye girer.
    val appLock = AppLockState(monotonicClock).also { lock ->
        processLifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = lock.onForeground()
            override fun onStop(owner: LifecycleOwner) = lock.onBackground()
        })
    }

    // OSP-73: grant çapası ayrı şifreli dosyada (files/datastore/connect_grant_anchor.enc) ve KENDİ
    // Keystore anahtarıyla (GRANT_ANCHOR_ALIAS). Anahtar kalıcı olarak bozulursa yalnızca o silinir;
    // çapa boşalır ve duvar saatinden yeniden kurulur. Oturum anahtarının yaşam döngüsünden bağımsızdır.
    private val grantAnchorStore: GrantAnchorStore = DataStoreGrantAnchorStore.create(
        produceFile = { appContext.dataStoreFile(DataStoreGrantAnchorStore.FILE_NAME) },
        aeadSupplier = keystoreAeadSupplier(AndroidKeystoreMasterKey.GRANT_ANCHOR_ALIAS),
    )

    // OSP-91: afetzede profili (kendi Keystore anahtarıyla şifreli DataStore). Hesap gerektirmez.
    private val victimProfileStore: VictimProfileStore by lazy {
        DataStoreVictimProfileStore.create(
            produceFile = { appContext.dataStoreFile(DataStoreVictimProfileStore.FILE_NAME) },
            aeadSupplier = keystoreAeadSupplier(AndroidKeystoreMasterKey.VICTIM_PROFILE_ALIAS),
        )
    }

    fun newVictimProfileViewModel() = VictimProfileViewModel(store = victimProfileStore, sos = sosController)

    // OSP-104 (S6-5) / OSP-103 (S6-4): gerçek aktarıcı denetleyicisi. Süreç başına tek örnek: ekran kapanıp açılınca
    // durum korunur. İlk erişim (MainActivity, VictimSosService, RelayService) açık bırakılmış aktarımı yeniden
    // değerlendirir; arka planda reddedilen başlatma uygulama ön plana gelince yeniden denenir.
    val relayController: DefaultRelayController by lazy {
        DefaultRelayController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
            store = relayConsentStore,
            environment = AndroidRelayEnvironment(
                appContext, relayBattery, AndroidBluetoothStateSource(appContext), readinessProbe,
            ),
            sosState = sosController.state,
            launcher = relayServiceLauncher,
            activeRun = relayRunner.activeRun,
            log = JsonlRelayLog(
                writer = JsonlRelayLog.writer(
                    appContext.filesDir, CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)), log,
                ),
                wallClock = System::currentTimeMillis,
                clock = monotonicClock,
            ),
            debug = log::debug,
        ).also { relay -> appScope.launch { isForeground.collect { if (it) relay.onAppForeground() } } }
    }
    private val relayBattery by lazy { StickyBatteryReader(appContext) }

    // OSP-104 (S6-5): aktarıcı onayı ve anahtarı (files/datastore/relay_prefs.preferences_pb). Şifresiz: kişisel
    // ya da sağlık verisi yok, yalnızca onay sürümü/zamanı ve anahtar.
    private val relayConsentStore: RelayConsentStore by lazy {
        DataStoreRelayConsentStore.create(
            produceFile = { appContext.preferencesDataStoreFile(DataStoreRelayConsentStore.FILE_NAME) },
            log = log,
        )
    }

    fun newRelaySettingsViewModel() = RelaySettingsViewModel(
        controller = relayController,
        store = relayConsentStore,
        battery = relayBattery, // OSP-103: denetleyiciyle aynı okuyucu
        probe = readinessProbe,
    )

    // OSP-102 (S6-3): aktarıcı motoru ve servis başlatıcısı. Yayıncı süreç boyunca tek AKTARICI örneğidir (kurbanın
    // StandbyModule örneğinden ayrı kuşak tablosu); tarayıcı her çalıştırmada yeni ve aktarıcının tarama moduyla
    // kurulur, kurtarıcının örneği paylaşılmaz (D2). Tarama başlatma sınırlayıcısı uygulama genelindeki
    // bleScanThrottle'dır (S6-8). Yalnızca relayController başlatır ve durdurur (S6-4).
    private val relayAdvertiser: AndroidBleAdvertiser by lazy { AndroidBleAdvertiser(appContext, log) }
    val relayRunner: RelayRunner by lazy {
        RelayRunner(onEvent = { runId, event -> relayController.onEngineEvent(runId, event) }, engineFactory = { listener, nextGeneration ->
            // OSP-108 (S6-9): her başlatmada deney yapılandırması yeniden okunur; debug'da dosyadaki geçerli
            // RelayConfig geçersiz kılmaları ve hop süzgeci uygulanır, release'te varsayılan + hepsi kabul.
            experimentHooks.reloadConfig()
            val relayConfig = experimentHooks.relayConfig(RelayConfig.DEFAULT)
            RelayEngine(
                config = relayConfig,
                scanner = AndroidBleScanner(appContext, log, relayConfig.scanMode.toAndroidScanMode()),
                advertiser = relayAdvertiser,
                dedup = RelayDedupCache(relayConfig.dedupCapacity, relayConfig.dedupExpiryMs),
                scheduler = RelayScheduler(relayConfig, Random.Default),
                clock = monotonicClock::elapsedRealtimeMillis, // kurtarıcının sınırlayıcı çağrılarıyla aynı taban
                scanThrottle = bleScanThrottle,
                relayAccepts = experimentHooks::relayAccepts,
                nextGeneration = nextGeneration,
                listener = listener,
            )
        })
    }
    val relayServiceLauncher: RelayServiceLauncher by lazy { AndroidRelayServiceLauncher(appContext, relayRunner) }

    // OSP-108 (S6-9): deney kancaları. Debug'da gerçek (experiment_config.json, hop süzgeçleri, sentetik üreteç),
    // release'te geçirgen (src/release). Ortam tembel okunur: sosController ve relayRunner burada kurulmaz.
    val experimentHooks: ExperimentHooks by lazy {
        ExperimentHooksProvider.create(object : ExperimentEnvironment {
            override val appContext: Context get() = this@AppContainer.appContext
            override val log: AppLogger get() = this@AppContainer.log
            override fun sosState(): SosState = sosController.state.value
            override fun relayActive(): Boolean = relayRunner.running.value
            override fun elapsedRealtimeMs(): Long = monotonicClock.elapsedRealtimeMillis()
        })
    }

    /** OSP-108: kurtarıcı taraması her başladığında [onStart] (deney yapılandırmasını yeniden okur), sonra asıl tarayıcı. */
    private class ReloadingScanner(private val delegate: BleScannerPort, private val onStart: () -> Unit) : BleScannerPort by delegate {
        override fun start(
            onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit,
            onError: (errorCode: Int) -> Unit,
        ): Boolean {
            onStart()
            return delegate.start(onFrame, onError)
        }
    }

    private val autoRefreshController = AutoRefreshController(networkMonitor.isOnline, isForeground)
        .also { it.start(appScope) }

    val deviceIdProvider = DeviceIdProvider(sessionStore) { "${Build.MANUFACTURER} ${Build.MODEL}" }

    // OSP-73: policy + gerçek saatler + çapa deposu.
    private val grantChecker = OfflineGrantChecker(
        policy = OfflineGrantPolicy(),
        anchors = grantAnchorStore,
        deviceIdProvider = deviceIdProvider,
        wallClock = Clock.systemUTC(),
        monotonic = monotonicClock,
        bootRecord = BootWallFloor(appContext)::read,
    )

    private val httpClient by lazy { HttpClientFactory.create() }

    val authBackend: AuthBackend by lazy { AuthBackendFactory.create(config, httpClient, log) }

    // Lazy delegate: the SupabaseClient is built on first use, not when the ViewModel is created (R8).
    val authGateway: SupabaseAuthGateway = LazyAuthGateway { createGateway() }

    private val logoutUseCase by lazy {
        LogoutUseCase(authGateway, authBackend, sessionStore, grantAnchors = grantAnchorStore)
    }

    // OSP-76: reconnection gate. The queue itself is Epic E8; until then nothing is queued.
    private val reconnectSync by lazy {
        ReconnectSync(
            gateway = authGateway,
            backend = KtorSyncBackend(httpClient, config.apiBaseUrl, log),
            outbox = EmptyOutboxStore, // TODO(E8): the encrypted Room/SQLCipher queue
            logout = logoutUseCase,
        )
    }

    /**
     * OSP-73: saat değişikliği yayınından çağrılır ([com.connect.mobile.system.ClockChangeReceiver]).
     * Kayıtlı grant varsa policy'yi çalıştırıp çapayı (harcanan süre, monoton saat) günceller.
     * Hiçbir şey silmez; hata olursa sessizce geçer, sonraki kontrol yeniden dener.
     */
    fun recordGrantTime(onDone: () -> Unit) {
        appScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_BUDGET_MS) { grantChecker.check(sessionStore.readGrant()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Depo okunamadı: fail-closed durum zaten bir sonraki kontrolde ele alınır.
            } finally {
                onDone()
            }
        }
    }

    // OSP-84: ortak SOS durum makinesi. OSP-87 (#4): gerçek denetleyici (StandbySosController); nöbetçi servis onu barındırır.
    val sosController: SosController by lazy {
        StandbyModule.createController(
            appContext,
            monotonicClock,
            readinessProbe,
            standbyReadiness,
            log,
            // OSP-91: BLE paketi afetzede profilinden beslenir (kişi sayısı, rıza verilmiş sağlık alanları).
            packetInputs = ProfilePacketInputs(victimProfileStore),
            // OSP-103 (K4): aktarıcı; OSP-108 düzeltmesi: debug sentetik üreteci. İkisi paralel beklenir (süre sınırı
            // yayıncıda, 3 sn).
            beforeSosBroadcast = {
                coroutineScope {
                    launch { relayController.yieldToOwnSos() }
                    launch { experimentHooks.yieldToOwnSos() }
                }
            },
        )
    }

    // OSP-90 (#5, FR-V-07, AC-22): beyaz listeli + imza doğrulamalı resmi deprem bildirimi süzgeci
    // ve yalnızca Standby'da çalışan sarsıntı izleyicisi.
    val earthquakeNotificationFilter: EarthquakeNotificationFilter by lazy {
        EarthquakeNotificationFilter(
            allowDebugShellTrigger = BuildConfig.DEBUG,
            packageVerifier = AndroidNotificationPackageVerifier(appContext),
        )
    }
    val shakeMonitor: ShakeMonitorPort by lazy {
        AndroidShakeMonitor(
            context = appContext,
            detector = ShakeDetector(),
            onShakeTriggered = { sosController.send(SosEvent.Trigger(TriggerSource.SHAKE)) },
            logger = log,
        )
    }

    // OSP-86: hazırlık okuması; OSP-87 servisi de bunu kullanır.
    val readinessProbe: ReadinessProbe by lazy { AndroidReadinessProbe(appContext) }
    val standbyReadiness by lazy { StandbyReadiness(readinessProbe) }
    fun newReadinessViewModel() = ReadinessViewModel(probe = readinessProbe, sosController = sosController)


    // OSP-92 (#7): afetzede SOS ekranlarının ViewModel'i (FakeSosController ile; #4 gelince aynı arayüz).
    fun newSosViewModel() = SosViewModel(
        controller = sosController,
        monotonicClock = monotonicClock,
        wallClock = System::currentTimeMillis,
    )
    /**
     * OSP-85: uygulama açılışında (MainActivity) çağrılır; süreç başına bir kez, IO'da: 30 gün temizliği
     * (arka plan modu, asla silmez) ve yalnızca şifreli DB varsa günlük işin planlanması.
     * Ayrıntı: [com.connect.mobile.data.victims.retention.LocalDataMaintenance].
     */
    fun startLocalDataMaintenance() {
        localData.maintenance.start(appScope)
    }

    // OSP-108: mod kalıcı değil; her açılışta mod seçimi (SOS aktifse Afetzede).
    fun newAppModeViewModel() = AppModeViewModel(sosState = sosController.state)

    // OSP-89: kurtarıcı BLE tarama kontrolü ViewModel'i.
    fun newRescuerScanViewModel() = RescuerScanViewModel(
        controller = rescuerScanController,
        probe = rescuerScanProbe,
    )

    /**
     * OSP-107 (S6-8, FR-RL-03): Uygulama genelinde tekil ve iş parçacığı güvenli (`synchronized`)
     * BLE tarama başlatma sınırlayıcısı (30 sn'de en fazla 5 başlatma).
     *
     * Kurtarıcı ve aktarıcı aynı anda tarama yapmaz (aktarıcı yalnızca afetzede modunda çalışır, K3);
     * buna rağmen tek ortak örnek, hızlı mod geçişlerinde Android'in uygulama başına tarama başlatma
     * sınırının aşılmasını önler. Hem [rescuerScanController] hem (S6-3 ile) aktarıcı tarayıcısı
     * bu örneği paylaşır.
     */
    val bleScanThrottle: ScanStartThrottle = ScanStartThrottle()

    // OSP-89: kurtarıcı çevrimdışı BLE tarama motoru ve sürüm bazlı hazırlık/izin okuması.
    val rescuerScanProbe: RescuerScanProbe by lazy { AndroidRescuerScanProbe(appContext) }
    val rescuerScanController: RescuerScanController by lazy {
        RescuerScanController(
            probe = rescuerScanProbe,
            host = AndroidRescuerScanHost(appContext),
            // OSP-108 (S6-9): tarama her başladığında deney yapılandırması yeniden okunur (release'te etkisiz).
            scanner = ReloadingScanner(AndroidBleScanner(appContext, log)) { experimentHooks.reloadConfig() },
            processor = ScanPacketProcessor(
                repository = victimRepository,
                logSink = FileObservationLogSink(File(appContext.filesDir, "rescuer_logs/observations.csv")),
                logger = log,
                elapsedClockMs = monotonicClock::elapsedRealtimeMillis,
                rescuerAccepts = experimentHooks::rescuerAccepts,
            ),
            throttle = bleScanThrottle,
            elapsedClockMs = monotonicClock::elapsedRealtimeMillis,
            logger = log,
            sessionActive = sessionStore.grant.map { it != null },
        )
    }

    // OSP-93 (#11): kurtarıcı afetzede listesi ve detayı (yerel Room verisi; ağ gerekmez).
    fun newVictimListViewModel() = com.connect.mobile.ui.rescuer.victims.VictimListViewModel(repository = victimRepository)

    fun newVictimDetailViewModel(sessionId: Long) = com.connect.mobile.ui.rescuer.victims.VictimDetailViewModel(
        sessionId = sessionId,
        repository = victimRepository,
    )

    fun newRescuerAuthViewModel() = RescuerAuthViewModel(
        login = LoginUseCase(
            isConfigured = config.isConfigured,
            gateway = authGateway,
            backend = authBackend,
            store = sessionStore,
            deviceIdProvider = deviceIdProvider,
            logout = logoutUseCase,
        ),
        logout = logoutUseCase,
        bootstrap = SessionBootstrap(sessionStore, deviceIdProvider, logoutUseCase),
        grantChecker = grantChecker,
        appLock = appLock,
        sync = reconnectSync,
        online = networkMonitor.isOnline,
    )

    /**
     * Oturum deposunun ana anahtarı. Anahtar kalıcı olarak kullanılamazsa (ör. geçersiz kılındı) silinir
     * ve yenisi üretilir: depo fail-closed boşalır, yeniden giriş istenir (DB anahtarına dokunmaz).
     */
    private fun sessionAeadSupplier(): AeadSupplier = keystoreAeadSupplier(AndroidKeystoreMasterKey.SESSION_ALIAS)

    private fun keystoreAeadSupplier(alias: String): AeadSupplier {
        val key = AndroidKeystoreMasterKey(alias)
        return object : AeadSupplier {
            override fun get() = key.getOrCreateAead()
            override fun discardKey() = key.deleteKey()
        }
    }

    private fun createGateway(): SupabaseAuthGateway {
        val notConfigured = NotConfiguredAuthGateway(sessionStore::deleteSupabaseSession)
        if (!config.isSupabaseConfigured) return notConfigured
        val gateway = SupabaseKtAuthGateway.createOrNull(
            supabaseUrl = config.supabaseUrl,
            supabaseAnonKey = config.supabaseAnonKey,
            store = sessionStore,
            log = log,
            autoRefreshAllowed = autoRefreshController::isRefreshAllowedNow,
        ) ?: return notConfigured
        // Gateway tembel oluşturulur; denetleyici ancak şimdi yönetebileceği bir oturuma kavuşur.
        autoRefreshController.attach(gateway)
        return gateway
    }

    private companion object {
        /** goAsync() yaklaşık 10 sn verir; bundan önce bitmeli. */
        const val RECEIVER_BUDGET_MS = 8_000L
    }
}
