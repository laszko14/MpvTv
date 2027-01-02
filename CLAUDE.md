@AGENTS.md

# MpvTv – wiedza techniczna

Tylko trwałe fakty. Numer wersji jest w `app/build.gradle`, historia w `git log`: nie przepisuj ich tutaj. Gdy zmiana w kodzie unieważnia zdanie z tego pliku, popraw je w tej samej zmianie.

## Mapa
- Moduł `:app`, Kotlin + XML (ViewBinding). Kod: `app/src/main/java/is/xyz/mpv/`, JNI: `app/src/main/jni/` (deklaracje w `MPVLib.kt`).
- Odtwarzacz: `MPVActivity.kt`, `MPVView.kt`, `PlayerMenu.kt`, `SidePanelMenu.kt`, `VhsFilter.kt`, `WatchProgress.kt`.
- Ekran główny i wygląd: `MainScreenFragment.kt`, `MainMenu.kt`, `PhoneMenu.kt`, `look/`, `cover/`, `recent/`.
- Źródła: `smb/`, `xtream/` (także TMDB, oceny, ulubione, własne foldery), `tv/`, `cda/` (CDA i Vider, wspólne `VideoSite.kt`).
- Reszta: `sync/` (Firebase), `backup/`, `capture/` (guzik asystenta).
- Teksty zawsze w `res/values` i `res/values-pl`; innych języków nie uzupełniaj.
- Po oryginale, nie używane: `fastlane/`, `docs/`. Nie przeszukuj ich.

## Pułapki
- Namespace `is.xyz.mpv` zostaje: zależą od niego nazwy funkcji JNI.
- Listy na pilocie tylko przez klasy z `FocusLayoutManager.kt`, inaczej fokus ucieka do menu.
- Zmianę układu sprawdź w nowym i starym wyglądzie (`AppLook`) oraz na telefonie (`PhoneLook`).
- `MPVActivity` jest exported: waliduj extras.
- libmpv jest jedno na cały program (`g_mpv`): zwolnij odtwarzacz telewizji przed otwarciem `MPVActivity`.
- Prawdziwy adres Xtream podstawia dopiero hook `on_load`; do odtwarzacza i zapisu postępu trafia `xtream://…`.
- Dekoder `mediacodec` nie daje obrazu filtrom `vf`; potrzebny `mediacodec-copy`.
- Synchronizacja: nowe dane dostają nowy przedrostek w `SyncData.kt`. Starsza wersja kasuje z serwera nieznane wpisy pod znanym przedrostkiem. Z tego powodu `my_list_order_*` zostaje w `CHOICES`.
- Stare formaty danych i kopii ustawień muszą się nadal wczytywać. Po zmianie `TitleName` zwiększ `FORMAT` w `XtreamItemCache.kt`.
- Glide zostaje na 4.x, dopóki Kotlin jest w wersji 2.2.

## Praca z kodem
- Zacznij od `grep -n`, potem czytaj potrzebny zakres. Przy zrozumieniu przyczyny błędu czytaj tyle, ile trzeba; nie czytaj drugi raz niezmienionych fragmentów.
- Testów w repo nie ma. Próby w Robolectric rób w kopii poza repo i tylko przy większych zmianach ekranów.

# Compact instructions
Zachowaj: listę zmienionych plików, wyniki weryfikacji, otwarte błędy, decyzje Łukasza.
