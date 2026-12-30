# Atlas Wnętrza

Prywatny dziennik snów na Androida (nazwa robocza): zapis snów, emocji i refleksji oraz osobisty słownik powracających
symboli. Nie jest sennikiem, niczego nie przepowiada i nie diagnozuje.

| | |
|---|---|
| [`android/`](android) | Aplikacja: Kotlin, Jetpack Compose, Room z SQLCipher. Zapisuje i czyta bez internetu |
| [`backend/`](backend) | API: Rust, Axum, SQLx, Postgres 17. Logowanie, synchronizacja, klucz agenta. Nigdzie niewdrożone |
| [`docs/architektura.md`](docs/architektura.md) | Budowa, model danych, decyzje i kolejne etapy |
| [`docs/synchronizacja.md`](docs/synchronizacja.md) | Synchronizacja, logowanie, klucz agenta i plan kopii zapasowych |

**Stan: wersja testowa na zmyślonych snach.** Baza na telefonie jest zaszyfrowana, a synchronizacja działa z lokalnym API.
Serwera produkcyjnego jeszcze nie ma, więc nie zapisuj tu prawdziwych snów.

## Android

Potrzebne: JDK 21 i Android SDK (platforma 37.2). Najprościej otworzyć katalog `android` w Android Studio i nacisnąć *Run*.

```sh
cd android
./gradlew installDebug          # na podłączony telefon lub emulator, od Androida 9
./gradlew testDebugUnitTest     # testy; zrzuty ekranów trafiają do app/build/screenshots
./gradlew connectedDebugAndroidTest   # szyfrowanie, na telefonie lub emulatorze
./gradlew installDebug -PapiUrl=http://10.0.2.2:8080   # emulator z API na tym komputerze
```

Przy pierwszym uruchomieniu wersja debug wypełnia się zmyślonymi snami (`data/Sample.kt`). Wyczyszczenie danych aplikacji w
ustawieniach telefonu przywraca ten stan.

## API

Potrzebne: Rust (stable) i Postgres (`docker compose -f backend/compose.yaml up -d`).

```sh
cd backend
cp .env.example .env && set -a && . ./.env && set +a
cargo run                       # http://localhost:8080/healthz
cargo test                      # każdy test ma własną bazę
```

Logować mogą się tylko adresy z `ALLOWED_EMAILS`; pusta lista znaczy nikt. Do prawdziwego logowania potrzebne są też
`GOOGLE_CLIENT_ID` (klient *Web*), stały `KEY_SECRET` i klient OAuth typu *Android* z odciskiem SHA-1 klucza podpisu.
Telefon z prawdziwym API sprawdza `SyncTest.real`; jak go uruchomić, pokazuje zadanie `together` w CI.
