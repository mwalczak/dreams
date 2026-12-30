# Atlas Wnętrza

Prywatny dziennik snów na Androida (nazwa robocza): zapis snów, emocji i refleksji oraz osobisty słownik powracających
symboli. Nie jest sennikiem, niczego nie przepowiada i nie diagnozuje.

| | |
|---|---|
| [`android/`](android) | Aplikacja: Kotlin, Jetpack Compose, Room. Działa w całości bez internetu |
| [`backend/`](backend) | API: Rust, Axum, SQLx, Postgres 17. Na razie sam szkielet z `/healthz`, nigdzie niewdrożony |
| [`docs/architektura.md`](docs/architektura.md) | Budowa, model danych, decyzje i kolejne etapy |
| [`docs/synchronizacja.md`](docs/synchronizacja.md) | Projekt synchronizacji, logowania, kluczy agentów i kopii zapasowych |

**Stan: prototyp na zmyślonych snach.** Baza na telefonie nie jest jeszcze szyfrowana, więc nie zapisuj w nim prawdziwych.
Aplikacja nie ma uprawnienia do internetu.

## Android

Potrzebne: JDK 21 i Android SDK (platforma 37.2). Najprościej otworzyć katalog `android` w Android Studio i nacisnąć *Run*.

```sh
cd android
./gradlew installDebug          # na podłączony telefon lub emulator, od Androida 9
./gradlew testDebugUnitTest     # testy; zrzuty ekranów trafiają do app/build/screenshots
```

Przy pierwszym uruchomieniu aplikacja wypełnia się zmyślonymi snami (`data/Sample.kt`). Wyczyszczenie danych aplikacji w
ustawieniach telefonu przywraca ten stan.

## API

Potrzebne: Rust (stable) i Postgres (`docker compose -f backend/compose.yaml up -d`).

```sh
cd backend
cp .env.example .env && set -a && . ./.env && set +a
cargo run                       # http://localhost:8080/healthz
cargo test                      # każdy test ma własną bazę
```
