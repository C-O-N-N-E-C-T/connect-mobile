package com.connect.mobile.mode

/**
 * OSP-84 (#1): uygulamanın çalışma modu. Tek seferde tek mod etkindir.
 *
 * - [VICTIM]: Afetzede modu, girişsiz; Supabase/oturum katmanına hiç dokunmaz (#3, #4, #6, #7, #9).
 * - [RESCUER]: Saha Kurtarıcısı modu, OSP-74 girişli; OSP-73 kilidi bu moda aittir (#8, #10).
 */
enum class AppMode {
    VICTIM,
    RESCUER,
}
