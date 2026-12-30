@AGENTS.md

# Dodatki techniczne dla Claude Code

## Projekt
- Fork mpv-android na libmpv, jeden moduł `:app`, widoki XML i Kotlin. Namespace i pakiety to nadal `is.xyz.mpv` (inne niż applicationId). Nie zmieniaj namespace, bo zależą od niego nazwy funkcji JNI.
- Wersja aplikacji: tylko `versionCode`/`versionName` w `app/build.gradle`. `versionCode` rośnie o 1, a universal APK dostaje dodatkowo +8000.
- Wersje bibliotek: Kotlin i AGP w `build.gradle`, reszta w `app/build.gradle`; mpv, FFmpeg i NDK w `buildscripts/include/depinfo.sh`.
- Brak testów.

## Mapa (J = app/src/main/java/is/xyz/mpv)
- Odtwarzacz: `J/MPVActivity.kt` (ok. 2000 linii), `MPVView.kt`, `BaseMPVView.kt`, `TouchGestures.kt`, `KeyMapping.kt`, `BackgroundPlaybackService.kt`, `SeekIndicator.kt` (animacja przewijania, wywołuje ją `seekBy`), `ProgressLineStyle.kt` (wygląd cienkiego paska postępu), `PlayerMenu.kt` (strony panelu pod zębatką) i `SidePanelMenu.kt` (sam panel: strony, wiersze, obsługa pilota).
- Ekran główny: `J/MainScreenFragment.kt`, wybór plików: `J/FilePickerActivity.kt`. Menu: `MainMenu.kt` (zakładki `MenuGroup` i ich działy `MainSection`, zwijanie, przesuwanie po przytrzymaniu OK, kolejność w `menu_order`) w dwóch stylach z ustawienia `menu_style`: lista z boku i zakładki na górze (`MenuTabsLayout.kt`). „Moje ulubione” to `J/xtream/FavoritesFragment.kt` (Moja Lista z konta i CDA, foldery o tej samej nazwie połączone), a „Ostatnio oglądane” to `J/recent/` (`RecentHistory.kt` łączy `WatchProgress`, odcinki z `XtreamAccountStore` i kanały z `TvListStore`).
- Listy przewijane pilotem: używaj `FocusGridLayoutManager`/`FocusLinearLayoutManager` z `J/FocusLayoutManager.kt`, inaczej przy trzymaniu strzałki fokus ucieka do menu. `CenterLinearLayoutManager` trzyma zaznaczony wiersz na środku (kanały).
- Ustawienia: `J/preferences/`, układ w `app/src/main/res/xml/pref_*.xml`.
- SMB (biblioteka smbj): `J/smb/`. `SmbComputer.kt` to lista komputerów: domowy i „Chmura” (inna sieć, przez Tailscale); każdy ma osobne dane, połączenie i adresy (`smbj://udział/…` i `smbj://@cloud/udział/…`). `SmbHomeFragment.kt` i `SmbTileAdapter.kt` (kafelki z zawartością udziału na ekranie głównym), `SmbClient.kt` (połączenie), `SmbStream.kt` (odczyt dla mpv), `SmbPickerFragment.kt` (przeglądanie, `findStartIndex` staje na pierwszym nieobejrzanym filmie), `SmbSettingsDialog.kt` i `SmbAccountStore.kt` (dane logowania), `SubtitleFinder.kt` (napisy obok filmu), `SmbCover.kt` (plik „Cover” z folderu jako okładka kafelka).
- Filmy i seriale z konta Xtream Codes: `J/xtream/`. `XtreamClient.kt` (zapytania), `XtreamLibraryFragment.kt` (okładki i logowanie na ekranie głównym), `XtreamFoldersActivity.kt`, `XtreamSeriesActivity.kt`. `XtreamLibrary.kt` (wybór, sortowanie, szukanie), `XtreamItemCache.kt` (listy zapisane na dysku; zwiększ `FORMAT` po zmianie `TitleName`), `MyList.kt` (Moja Lista, ma własną kolejność: `loadMyListOrder`), `XtreamMovieActivity.kt`, `XtreamSearchActivity.kt`, `XtreamSortDialog.kt`. Własne foldery użytkownika w osobnym rzędzie pod gatunkami (konto i CDA; `LibraryLayout.kt` pilnuje, żeby fokus nie przeskakiwał tego rzędu): `UserFolders.kt` (zapis w `SharedPreferences` „my_list”, kolejność), `UserFolderActivity.kt` (zaznaczanie tytułów), `UserFolderDialogs.kt`. Informacje o tytułach: `TitleIndexer.kt` zbiera je w tle z `TmdbClient.kt` (gatunki, opisy, okładki) i `ImdbRatings.kt` (oceny) do bazy `TitleStore.kt`, a `TitleName.kt` czyści nazwy od dostawcy. Odtwarzacz dostaje `xtream://movie/<id>.<ext>`, a prawdziwy adres podstawia `MPVActivity.resolveXtreamUrl`, bo zawiera login i hasło.
- Telewizja (kanały z konta Xtream i z list M3U): `J/tv/`. `TvFragment.kt` (cały ekran: siatka, podgląd, pełny ekran, szuflada, klawisze pilota), `TvPlayer.kt` (odtwarzanie i ponawianie), `TvChannels.kt` (wczytywanie kanałów i kopia na dysku; zwiększ `FORMAT` po zmianie zapisu), `M3uParser.kt`, `XmltvParser.kt` i `TvGuideStore.kt` (program TV w bazie), `TvGuideViews.kt` i `TvAdapters.kt` (rysowanie siatki i list), `TvArchive.kt` (adresy programów z archiwum: Xtream i tryby `catchup` z M3U), `TvArchiveGuide.kt` (co było na kanale) i `TvArchiveDialog.kt` (ekran „Oglądaj wstecz”), `TvSearchDialog.kt` (szukanie kanałów), `TvListStore.kt` (listy, grupy, ulubione, ostatni kanał), `TvOrder.kt` (kolejność kanałów ustawiona przez użytkownika: jedna na całą listę, grupy ją dziedziczą, ulubione mają własną; edytor to `isSorting` w `TvFragment`), `TvDialogs.kt`, `TvGroupsActivity.kt`. libmpv jest jedno na cały program (`BaseMPVView.isInUse`), dlatego podgląd i pełny ekran to jeden widok zmieniający rozmiar, a telewizja oddaje odtwarzacz w `onPause`.
- Filmy z konta CDA: `J/cda/`. `CdaFragment.kt` (foldery na ekranie głównym), `CdaFolderActivity.kt` (filmy w folderze), `CdaListParser.kt` i `CdaList.kt` (spis z pliku M3U z adresami stron CDA, kopia w `SharedPreferences` „cda”), `CdaClient.kt` (świeży adres pliku; wygasa po ok. 12 h i zależy od `USER_AGENT`). `CdaCatalog.kt` dzieli spis na filmy i seriale (sezony, łączenie folderów „X 1” i „X 2”, kopie odcinków), a `CdaTitle.kt` czyta tytuły (numer, rok, odcinek); to ich własne reguły, `TitleName` zostaje dla dostawców. Pokazują je te same ekrany co konto Xtream: `TitleSource.CDA` wybiera źródło, a kolejność i ostatnie seriale są w `SharedPreferences` „cda_library”. `CdaHidden.kt` pamięta tam też tytuły ukryte przez użytkownika, osobno od spisu, więc aktualizacja ich nie przywraca (`CdaTitlesActivity.kt`: lista do zaznaczania). `CdaNames.kt` trzyma tam nazwy poprawione przez użytkownika (nakładane po ukrywaniu; identyfikatory tytułów się nie zmieniają), `CdaNameDialog.kt` o nie pyta i od razu szuka tytułu. Nazwa do szukania w TMDB (`XtreamItem.searchName`) może być inna niż wyświetlana. Odtwarzacz dostaje `cda://<id>`, adres podstawia `MPVActivity.resolveCdaUrl`, a po długiej pauzie odnawia go `renewCdaLink`. Aktualizacja spisu z konta (tylko na żądanie, Łukasz nie chce automatycznej): `CdaSync.kt` otwiera stronę w ukrytym WebView, loguje się zapisanymi danymi i pyta co 0,5 s skrypt `assets/cda_sync.js`, który czyta foldery (liczniki przy nazwach mówią, które się zmieniły); `CdaSyncResult.kt` nakłada wynik na stary spis, `CdaAccountStore.kt` trzyma konto, `CdaAccountDialog.kt` pyta o login. Zwykłe zapytanie HTTP nie zaloguje się (Cloudflare). Hasła nie loguj i nie wstawiaj do adresów. Spis filmów Łukasza nie może trafić do repozytorium.
- Kopia ustawień (Ustawienia → „Kopia ustawień”): `J/backup/BackupData.kt` (co wchodzi do kopii; nowy plik `SharedPreferences` trzeba dopisać do `PREFS`), `BackupFile.kt` (obrazek PNG w folderze Download z danymi w środku, bo po reinstalacji Android 11+ daje dostęp tylko do cudzych multimediów), ekran: `J/preferences/BackupPreference.kt`.
- Guzik asystenta (screen, przytrzymany nagrywa): `J/capture/`. Android 12 nie oddaje tego guzika aplikacjom, więc `AssistantButton.kt` czyta go przez `getevent` i robi pliki przez `screencap` i `screenrecord` (folder `Pictures/MpvTv`), a `AdbClient.kt` łączy się z adb na samym telewizorze (`127.0.0.1:5555`, wymaga debugowania USB i zgody). Klucz jest w `noBackupFilesDir`, nie może trafić do kopii. Połączenie działa tylko, gdy MpvTv jest na ekranie.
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
