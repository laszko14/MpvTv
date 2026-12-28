# MpvTv – zasady pracy

Projekt: MpvTv (fork mpv-android, repo laszko14/MpvTv). Język rozmów: polski. Odpowiedzi krótkie: najpierw wynik, potem uzasadnienie i następny krok.

## Przeznaczenie
Odtwarzacz na telewizor Łukasza (Android TV), obsługiwany pilotem. Główna funkcja: filmy z komputera przez SMB (jeden komputer, login i hasło). Instaluje się obok oryginalnego mpv.

## Sposób pracy
- Nie używaj agentów ani subagentów (Agent, Task, równoległe sesje). Wszystko rób bezpośrednio narzędziami.
- Oszczędzaj limit: czytaj tylko potrzebne pliki i fragmenty, nie przeszukuj całego repo bez potrzeby, nie powtarzaj poleceń, nie uruchamiaj zbędnych buildów i testów.
- Nie kosztem jakości: zrozum kod przed zmianą, po zmianie sprawdź diff, błędy naprawiaj u przyczyny.
- Kompilację kontrolną rób zawsze po zmianie kodu. Pełne próby na komputerze tylko przy większych zmianach. Bez emulatora: na TV sprawdza Łukasz.
- Superpowers tylko przy błędach o nieoczywistej przyczynie (systematic-debugging), przed zgłoszeniem większej zmiany (verification-before-completion) i przy dużej nowej funkcji (brainstorming). Nigdy umiejętności opartych na subagentach.

## GitHub
- Nie zmieniaj niczego (commit, push, merge, ustawienia, workflow) bez wyraźnej zgody Łukasza. Najpierw pokaż gotową zmianę.
- Repo jest publiczne: żadnych haseł, adresów z sieci domowej ani prywatnych danych w kodzie, commitach i opisach PR.

## Build i wersje
- APK buduj tylko w GitHub Actions, po zatwierdzonej zmianie. Po uruchomieniu workflow zatrzymaj się i czekaj na informację od Łukasza, bez odpytywania statusu.
- Po uruchomieniu napisz krótko: co doszło w tej wersji, gdzie w programie są nowe opcje i jak ich użyć.
- Wersje: v0.1, v0.2 itd., rosnący versionCode, stały podpis.
- applicationId: pl.laszko14.mpvtv.

## Podpis i sekrety
- Klucz podpisu i hasła nigdy w repozytorium, logach ani rozmowach. Są w sekretach GitHub, które wpisuje sam Łukasz.
- Klucz generuje się lokalnie na komputerze Łukasza, nie w chmurze.
- Kopia zapasowa pliku klucza leży poza repozytorium (utrata klucza uniemożliwia aktualizacje).
