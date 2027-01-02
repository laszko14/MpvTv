# MpvTv – zasady repozytorium

Fork mpv-android na Android TV (pilot) i telefon (dotyk). `applicationId: pl.laszko14.mpvtv`, repo `laszko14/MpvTv` (publiczne). Rozmowa po polsku, krótko. Komentarze w kodzie i opisy commitów po angielsku.

## Wymaga wyraźnej zgody Łukasza
- commit, push, merge, rebase, usuwanie gałęzi, uruchomienie workflow, zmiana ustawień GitHub.

## Bezpieczeństwo
- Zero haseł, tokenów, adresów domowych i prywatnych danych w kodzie, commitach i PR.
- Klucz podpisu i hasła tylko w sekretach GitHub oraz lokalnie poza repozytorium. Nie odczytuj ich i nie wypisuj.
- Nie loguj loginów, haseł, adresów SMB/Xtream ani tokenów synchronizacji.

## Sprawdzanie zmian (wybierz właściwe)
- Kotlin, XML, zasoby: `./gradlew :app:compileDefaultDebugKotlin`.
- JNI lub `buildscripts/`: ta komenda ich nie kompiluje, robi to dopiero workflow. Powiedz to wprost.
- Sama dokumentacja: przegląd diffu, bez kompilacji.
- Działanie na TV i telefonie potwierdza Łukasz. Bez tego pisz „skompilowane”, nie „działa”.

## APK
- Tylko workflow `.github/workflows/build.yml` na `master`: podpisany release, `versionCode` i `versionName` większe niż w poprzedniej wersji. Po uruchomieniu nie odpytuj statusu.
