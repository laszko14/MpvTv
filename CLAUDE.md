@AGENTS.md

# Dodatki techniczne dla Claude Code

## Projekt
- Fork mpv-android na libmpv, jeden moduł `:app`, widoki XML i Kotlin. Namespace i pakiety to nadal `is.xyz.mpv` (inne niż applicationId). Nie zmieniaj namespace, bo zależą od niego nazwy funkcji JNI.
- Wersja aplikacji: tylko `versionCode`/`versionName` w `app/build.gradle`. `versionCode` rośnie o 1, a universal APK dostaje dodatkowo +8000.
- Wersje bibliotek: Kotlin i AGP w `build.gradle`, reszta w `app/build.gradle`; mpv, FFmpeg i NDK w `buildscripts/include/depinfo.sh`.
- Brak testów.

## Mapa (J = app/src/main/java/is/xyz/mpv)
- Odtwarzacz: `J/MPVActivity.kt` (ok. 2000 linii), `MPVView.kt`, `BaseMPVView.kt`, `TouchGestures.kt`, `KeyMapping.kt`, `BackgroundPlaybackService.kt`, `SeekIndicator.kt` (animacja przewijania, wywołuje ją `seekBy`), `ProgressLineStyle.kt` (wygląd cienkiego paska postępu), `PlayerMenu.kt` (strony panelu pod zębatką) i `SidePanelMenu.kt` (sam panel: strony, wiersze, obsługa pilota).
- Ekran główny: `J/MainScreenFragment.kt`, wybór plików: `J/FilePickerActivity.kt`.
- Listy przewijane pilotem: używaj `FocusGridLayoutManager`/`FocusLinearLayoutManager` z `J/FocusLayoutManager.kt`, inaczej przy trzymaniu strzałki fokus ucieka do menu.
- Ustawienia: `J/preferences/`, układ w `app/src/main/res/xml/pref_*.xml`.
- SMB (biblioteka smbj): `J/smb/`. `SmbHomeFragment.kt` i `SmbTileAdapter.kt` (kafelki z zawartością udziału na ekranie głównym), `SmbClient.kt` (połączenie), `SmbStream.kt` (odczyt dla mpv), `SmbPickerFragment.kt` (przeglądanie, `findStartIndex` staje na pierwszym nieobejrzanym filmie), `SmbSettingsDialog.kt` i `SmbAccountStore.kt` (dane logowania), `SubtitleFinder.kt` (napisy obok filmu), `SmbCover.kt` (plik „Cover” z folderu jako okładka kafelka).
- Filmy i seriale z konta Xtream Codes: `J/xtream/`. `XtreamClient.kt` (zapytania), `XtreamLibraryFragment.kt` (okładki i logowanie na ekranie głównym), `XtreamFoldersActivity.kt`, `XtreamSeriesActivity.kt`. `XtreamLibrary.kt` (wybór, sortowanie, szukanie), `XtreamItemCache.kt` (listy zapisane na dysku; zwiększ `FORMAT` po zmianie `TitleName`), `MyList.kt` (Moja Lista), `XtreamMovieActivity.kt`, `XtreamSearchActivity.kt`, `XtreamSortDialog.kt`. Informacje o tytułach: `TitleIndexer.kt` zbiera je w tle z `TmdbClient.kt` (gatunki, opisy, okładki) i `ImdbRatings.kt` (oceny) do bazy `TitleStore.kt`, a `TitleName.kt` czyści nazwy od dostawcy. Odtwarzacz dostaje `xtream://movie/<id>.<ext>`, a prawdziwy adres podstawia `MPVActivity.resolveXtreamUrl`, bo zawiera login i hasło.
- Kod natywny: `app/src/main/jni/`; `smb.cpp` podłącza protokół `smbj://` przez stream_cb. Deklaracje JNI: `J/MPVLib.kt`.
- Teksty: każdy nowy tekst w `res/values` (EN) i `res/values-pl` (PL).
- Pomijaj bez potrzeby: `fastlane/`, `docs/`, `buildscripts/`, pozostałe `res/values-*`.

## Ograniczenia SMB
- smbj nie listuje udziałów, nazwę wpisuje użytkownik.
- mpv nie szuka napisów obok pliku dla adresu URL, robi to `SubtitleFinder`.

## Build
- Kompilacja kontrolna Kotlina: `./gradlew :app:compileDefaultDebugKotlin`. Nie obejmuje kodu w `jni/`, ten kompiluje dopiero NDK.
- `.github/workflows/build.yml`, uruchamiany ręcznie, buduje podpisany release (`out/MpvTv-v*.apk`).
- Sekrety (tylko nazwy): `SIGNING_KEYSTORE_BASE64`, `SIGNING_PASSWORD`, `TMDB_API_KEY` (trafia do `BuildConfig.TMDB_KEY`; bez niego program pokazuje tylko dane dostawcy). Alias klucza workflow odczytuje sam.

## Bezpieczeństwo
- Nie loguj hasła, loginu ani adresu komputera SMB. To samo dotyczy konta Xtream: każdy adres zapytania i filmu zawiera login i hasło.
- `MPVActivity` jest exported i nie sprawdza nadawcy: każde nowe extra waliduj.

## Oszczędzanie limitu
- Pliki powyżej 1200 linii: najpierw `grep -n`, potem Read z `offset` i `limit` (pilnuje tego hook).

# Compact instructions
Zachowaj: listę zmienionych plików, wyniki poleceń weryfikacyjnych, otwarte błędy, decyzje Łukasza.
