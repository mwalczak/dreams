# Synchronizacja (projekt)

Nic z tego dokumentu nie jest jeszcze wdrożone. W kodzie gotowe są tylko pola, których synchronizacja potrzebuje.

## Zasady

- Telefon jest zawsze użyteczny bez serwera. Serwer to druga kopia, a nie warunek zapisu.
- Żaden tekst nie ginie przy konflikcie.
- Każdy rekord należy do jednej osoby i serwer sprawdza to przy każdym zapytaniu.

## Co ma każdy rekord (`Stamp`)

| Pole | Znaczenie |
|---|---|
| `id` | UUID nadany na telefonie, więc ponowne wysłanie nie tworzy duplikatu |
| `created_at`, `changed_at` | Czas na urządzeniu, do pokazania |
| `deleted_at` | Usunięty rekord zostaje jako ślad, żeby inne urządzenia się o tym dowiedziały |
| `revision` | Numer ostatniej znanej wersji z serwera; 0 oznacza „nigdy niewysłany” |
| `pending` | Zmieniony od ostatniego wysłania |

## Przebieg

1. **Wysłanie:** `POST /v1/sync` z rekordami `pending`, każdy ze swoim `revision`. Serwer przyjmuje rekord, gdy to nadal jego
   bieżąca wersja, i nadaje mu następny numer z licznika tej osoby.
2. **Pobranie:** `GET /v1/sync?since=<numer>` zwraca wszystko, co zmieniło się później, także usunięcia.
3. Telefon zdejmuje `pending` tylko wtedy, gdy rekord nie zmienił się w trakcie wysyłania.

O kolejności decyduje licznik serwera, nigdy zegar telefonu.

### Konflikty

Notatki są tylko dopisywane, więc nie mają konfliktów. Oryginału serwer nie pozwala zmienić. Zostają pola takie jak tytuł, data
czy natężenie emocji: gdy zmieniły się w dwóch miejscach, serwer odrzuca późniejszą zmianę i zwraca swoją wersję, a aplikacja
pokazuje obie i pyta, którą zostawić. Usunięcie przegrywa z równoczesną zmianą treści.

## Logowanie

Jak w garden: aplikacja dostaje od Google token ID i wymienia go na sesję (`POST /v1/auth/google`). Serwer trzyma tylko
skrót tokenu sesji. Różnica: wpuszczane są wyłącznie adresy z listy `ALLOWED_EMAILS`, bo to prywatna aplikacja.

## Klucz i instrukcja dla agenta

Każda osoba może mieć jeden klucz dla własnego agenta AI, oglądany i resetowany w *Ja → Ustawienia → Agent AI* razem z gotowym
promptem (`data/AgentPrompt.kt`).

- `GET /v1/me/agent-key` pokazuje klucz, `POST /v1/me/agent-key` go resetuje; oba tylko z sesją aplikacji, nigdy z samym kluczem.
- W bazie są tylko skrót klucza i kopia zaszyfrowana sekretem serwera `KEY_SECRET`.
- Instrukcja dla agenta: `/skills/dreams/SKILL.md`.
- Agent nie zmienia oryginałów. Emocje, symbole i daty od niego są zapisywane jako propozycje do zatwierdzenia.
- Klucz nie powstaje sam. Tworzy go użytkowniczka, po informacji, że agent prześle czytane sny do dostawcy swojego modelu.

## Kopie zapasowe

Jak w garden: co noc restic na drugi dysk serwera i, zaszyfrowane, do Cloudflare R2. Wdrożenie uznajemy za gotowe dopiero po
udanej próbie odtworzenia.

## Do decyzji

**Czy serwer ma móc czytać sny?** Są dwie drogi:

- *Szyfrowanie po stronie serwera* (TLS, szyfrowany dysk i kopie). Prostsze, telefon można wymienić samym logowaniem, a klucz
  agenta działa. Administrator serwera może jednak technicznie odczytać treść.
- *Szyfrowanie od końca do końca.* Serwer widzi tylko zaszyfrowane bloki, ale zgubiony klucz odzyskiwania oznacza utratę
  danych, a agent nie może pracować przez API.

Agent przez API wymaga pierwszej drogi.
