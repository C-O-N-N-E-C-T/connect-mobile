package com.connect.mobile.sos.trigger

import android.service.notification.NotificationListenerService

/**
 * OSP-84 (#1, K7): beyaz listeli resmi deprem bildirimi dinleyicisinin manifest yer tutucusu.
 *
 * TODO(#5): Ömer Faruk — yalnızca doğrulanmış resmi paket adları (+ com.google.android.gms için kanal /
 * kategori filtresi; debug'da com.android.shell) dinlenecek ve SosEvent.Trigger(NOTIFICATION) #4'e
 * gönderilecek.
 *
 * Gizlilik (AC-22): bu taslak hiçbir geri çağırmayı (onNotificationPosted vb.) ezmez; hiçbir bildirimi
 * okumaz, saklamaz, loglamaz veya göndermez. Kullanıcı erişim vermedikçe sistem bağlanmaz da.
 */
class EarthquakeNotificationListener : NotificationListenerService()
