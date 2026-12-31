# Synchronizacja

Kod jest gotowy po obu stronach (`data/Sync.kt`, `routes/sync.rs`) i sprawdzony na zmyślonych danych.
Wdrożenie i kopie zapasowe opisuje [serwer.md](serwer.md).

## Zasady

- Dziennik otwiera się na telefonie dopiero po zalogowaniu. Potem telefon jest zawsze użyteczny bez serwera. Serwer to druga kopia, a nie warunek zapisu.
- Żaden tekst nie ginie przy konflikcie.
- Każdy rekord należy do jednej osoby i serwer sprawdza to przy każdym zapytaniu.
- Bez zalogowania serwer nie wydaje niczego z dziennika. Publiczne są tylko stan serwera, identyfikator klienta Google, samo
  logowanie i instrukcja dla agenta.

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

O kolejności decyduje licznik serwera, nigdy zegar telefonu. Wymiana rusza 3 s po zmianie, przy otwarciu aplikacji, po
powrocie sieci i na żądanie w Ustawieniach. Treść usuniętego rekordu znika z serwera, a po wymianie cały rekord z telefonu.

### Konflikty

| Zmiana w dwóch miejscach | Co się dzieje |
|---|---|
| Sen | Zostają obie wersje, a użytkowniczka wybiera. Do tego czasu sen nie jest wysyłany |
| Oryginał snu wpisany w dwóch miejscach | Zostaje ten z serwera, drugi staje się wersją poprawioną obok |
| Usunięcie i zmiana | Wygrywa zmiana. Notatki i emocje usunięte razem ze snem nie wracają |
| Inny rekord (natężenie emocji, propozycja) | Zostaje wersja serwera |

Znane ograniczenie: ten sam symbol dodany osobno na dwóch telefonach przed wymianą będzie w atlasie dwa razy.

### Jeden telefon, jedno konto

Dziennik należy do pierwszego konta, które się zalogowało. Inne konto dostaje odmowę, żeby dwa dzienniki się nie zmieszały.
Po wylogowaniu dziennik zostaje na telefonie, zaszyfrowany, i otwiera się dopiero po zalogowaniu. Gdy sesja wygaśnie sama, zostaje
otwarty do wyjścia z aplikacji, żeby nie przepadł tekst w trakcie pisania.

## Logowanie

Jak w garden: aplikacja dostaje od Google token ID i wymienia go na sesję (`POST /v1/auth/google`). Serwer trzyma tylko
skrót tokenu sesji. Różnica: wpuszczane są wyłącznie adresy z listy `ALLOWED_EMAILS`, bo to prywatna aplikacja. Lista jest sprawdzana przy każdym
zapytaniu, więc usunięcie z niej kończy też trwające sesje i dostęp agenta.

## Klucz i instrukcja dla agenta

Każda osoba może mieć jeden klucz dla własnego agenta AI, oglądany i resetowany w *Ja → Ustawienia → Agent AI* razem z gotowym
promptem (`data/AgentPrompt.kt`).

- `GET /v1/me/agent-key` pokazuje klucz, `POST /v1/me/agent-key` go resetuje; oba tylko z sesją aplikacji, nigdy z samym kluczem.
- W bazie są tylko skrót klucza i kopia zaszyfrowana sekretem serwera `KEY_SECRET`.
- Instrukcja dla agenta: `/skills/dreams/SKILL.md`.
- Agent może tylko czytać dziennik (`GET /v1/journal`) i dodawać propozycje (`POST /v1/proposals`): wersję poprawioną,
  interpretację, emocję, symbol. Propozycja nie liczy się w atlasie ani wyszukiwaniu, dopóki nie zostanie przyjęta.
- Klucz nie powstaje sam. Tworzy go użytkowniczka, po informacji, że agent prześle czytane sny do dostawcy swojego modelu.

## Kto może przeczytać sny

Decyzja z 30.12.2026: szyfrowanie po stronie serwera, nie od końca do końca. Telefon można wymienić samym logowaniem, a agent
działa przez API. Osoba z dostępem do serwera może technicznie odczytać treść.
