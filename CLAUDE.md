@AGENTS.md

# MpvTv – skrót techniczny

- Moduł `:app`, XML + Kotlin, JNI w `app/src/main/jni/` (`smb.cpp`, deklaracje `MPVLib.kt`). Nie zmieniaj namespace `is.xyz.mpv`.
- Wersje: `versionCode`/`versionName` w `app/build.gradle` (+8000 dla universal APK). Brak testów.
- Główne pakiety (`app/src/main/java/is/xyz/mpv`): odtwarzacz (`MPVActivity.kt`, `VhsFilter.kt`, `SidePanelMenu.kt`), ekran główny i wygląd (`MainScreenFragment.kt`, `look/`, `cover/`, `recent/`), SMB (`smb/`), Xtream (`xtream/`), TV (`tv/`), CDA i Vider (`cda/`, współdzielone `VideoSite.kt`), synchronizacja (`sync/`), kopia (`backup/`), asystent (`capture/`).
- Pułapki: listy na pilocie tylko przez `FocusLayoutManager.kt`; zmiany układu w obu wersjach (`AppLook`); `MPVActivity` jest exported — waliduj extras; nie loguj loginów, haseł, adresów SMB/Xtream ani tokenów sync.
- Build: `./gradlew :app:compileDefaultDebugKotlin` (bez JNI). Workflow: `.github/workflows/build.yml` -> `out/MpvTv-v*.apk`. Sekrety: `SIGNING_KEYSTORE_BASE64`, `SIGNING_PASSWORD`, `TMDB_API_KEY`, `FIREBASE_URL`, `FIREBASE_API_KEY`.
- Teksty: `res/values` i `res/values-pl`. Pomijaj: `fastlane/`, `docs/`, `buildscripts/`, inne `res/values-*`.
- Duże pliki (>1200 linii): najpierw `grep -n`, potem `Read` z `offset` i `limit` (pilnuje `guard-big-read.sh`).

# Compact instructions
Zachowaj: listę zmienionych plików, wyniki weryfikacji, otwarte błędy, decyzje Łukasza.
