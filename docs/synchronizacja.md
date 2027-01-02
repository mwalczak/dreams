# Synchronizacja

Kod jest gotowy po obu stronach (`data/Sync.kt`, `routes/sync.rs`) i sprawdzony na zmyślonych danych.
Wdrożenie i kopie zapasowe opisuje [serwer.md](serwer.md).

## Zasady

- Dziennik otwiera się na telefonie dopiero po zalogowaniu. Potem telefon jest zawsze użyteczny bez serwera. Serwer to druga kopia, a nie warunek zapisu.
- Żaden tekst nie ginie przy konflikcie.
- Każdy rekord należy do jednej osoby i serwer sprawdza to przy każdym zapytaniu.
- Bez zalogowania serwer nie wydaje niczego z dziennika. Publiczne są tylko stan serwera, identyfikator klienta Google, samo
  logowanie (także czatów, `/oauth`).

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
| Rytuał, synchroniczność, odkrycie | Zostaje wersja serwera, a tekst z tego telefonu staje się notatką obok |
| Inny rekord (natężenie emocji, propozycja) | Zostaje wersja serwera |

Znane ograniczenie: ten sam symbol dodany osobno na dwóch telefonach przed wymianą będzie w atlasie dwa razy.

### Starsza aplikacja i nowe rodzaje rekordów

Telefon przerywa wymianę na rekordzie, którego nie zna. Dlatego mówi, co umie przeczytać (`format=4`; 3 nie zna motywów, zdań przewodnich i powiązań haseł, a 2 także odkryć), a starszemu serwer nie wysyła
nowości. Po aktualizacji migracja bazy zeruje `cursor` i telefon czyta wszystko jeszcze raz. Następny nowy rodzaj rekordu
potrzebuje tego samego: wyższego `format`, warunku w `routes/sync.rs` i wyzerowania `cursor`.

### Zdjęcia

Rekord `photo` idzie jak każdy inny, a sam plik osobno: `PUT` i `GET /v1/photos/{id}`, tylko dla sesji aplikacji. Leży w
bazie (`photos`), więc jest w tych samych kopiach zapasowych. Usunięcie rekordu usuwa plik. Czat czyta rytuały,
synchroniczności i odkrycia, a zdjęcia ogląda przez MCP (`look_at_photo`). Zaproponować może z tego tylko odkrycie.

### Jeden telefon, jedno konto

Dziennik należy do pierwszego konta, które się zalogowało. Inne konto dostaje odmowę, żeby dwa dzienniki się nie zmieszały.
Po wylogowaniu dziennik zostaje na telefonie, zaszyfrowany, i otwiera się dopiero po zalogowaniu. Gdy sesja wygaśnie sama, zostaje
otwarty do wyjścia z aplikacji, żeby nie przepadł tekst w trakcie pisania.

## Logowanie

Jak w garden: aplikacja dostaje od Google token ID i wymienia go na sesję (`POST /v1/auth/google`). Serwer trzyma tylko
skrót tokenu sesji. Różnica: wpuszczane są wyłącznie adresy z listy `ALLOWED_EMAILS`, bo to prywatna aplikacja. Lista jest sprawdzana przy każdym
zapytaniu, więc usunięcie z niej kończy też trwające sesje i dostęp czatów.

## Propozycje czatu

ChatGPT i Claude łączą się przez MCP ([mcp.md](mcp.md)). Kluczy dla agentów nie ma od 31.12.2026: zastąpiło je to połączenie.

Czat może tylko czytać dziennik i dodawać propozycje: tytuł, wersję poprawioną, skojarzenie i refleksję z wypowiedzi użytkowniczki,
interpretację (nową albo archiwalną), emocję, symbol, powiązanie snów, podsumowanie miesiąca, wewnętrzne odkrycie, hasło Atlasu albo cały nowy sen. Każdą można
zaakceptować, zmienić przed akceptacją albo odrzucić, przy śnie albo zbiorczo w *Dziś → Do akceptacji*; oryginału snu zmienić się nie da. Propozycja nie
liczy się w atlasie ani wyszukiwaniu, dopóki nie zostanie przyjęta.

### Nowe sny od agenta

Całe sny, pojedynczo albo partiami do 100, czekają w osobnej tabeli `dream_proposals`, a nie w `records`. Telefon nie dostaje ich
z dziennikiem, więc starsza wersja aplikacji też ich nie pomyli z zapisanymi. Kolejkę widać razem z innymi propozycjami w *Dziś → Do akceptacji*, tylko z siecią.

- **Bez duplikatów:** `source` i `external_id` razem wskazują wpis. Wysłany drugi raz niczego nie zmienia, także po odrzuceniu.
- **Próba (`dry_run`)** sprawdza wszystko i pokazuje podgląd, a niczego nie zapisuje. Wpis z błędem nie zatrzymuje pozostałych.
- **Możliwe powtórzenia** (`backend/src/alike.rs`) serwer tylko wskazuje: ten sam lub podobny tekst. Rozstrzyga użytkowniczka.
- **Decyzja** (`POST /v1/dream-proposals/decisions`) wymaga sesji aplikacji. Przyjęty sen powstaje na serwerze jako nowe rekordy i
  przychodzi na telefon ze zwykłą synchronizacją. Dodatki, które odznaczono, nie powstają.
- **Po decyzji** treść znika z kolejki. Zostaje ślad: źródło, identyfikator, wynik i `dream_id` przyjętego snu.
- Źródło jest widoczne w kolejce, a po przyjęciu tylko w bazie i dla czatu; na ekranie snu go nie ma.

## Kto może przeczytać sny

Decyzja z 30.12.2026: szyfrowanie po stronie serwera, nie od końca do końca. Telefon można wymienić samym logowaniem, a czat
działa przez API. Osoba z dostępem do serwera może technicznie odczytać treść.
