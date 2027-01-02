# Architektura

Wzorem jest [garden](https://github.com/mwalczak/garden), bez części webowej: jedno repozytorium, API w Ruście i
natywna aplikacja na Androida.

## Aplikacja

```
android/app/src/main/java/com/mwalczak/dreams/
  data/    Model.kt         rekordy i to, co jest z nimi wspólne (Stamp)
           Database.kt      Room: tabele, zapis w jednej transakcji
           JournalStore.kt  jedyne miejsce, które zmienia dziennik
           Journal.kt       odczyt: wyszukiwanie, filtry, liczniki, powiązania; czysty Kotlin
           Encrypted.kt, Secrets.kt   zaszyfrowany plik bazy i klucz do niego
           Sync.kt, Api.kt, Wire.kt   synchronizacja, zapytania, postać rekordów w API
           ProposedDreams.kt   sny od agenta, które czekają na serwerze
           Inbox.kt         wszystko, co czeka na decyzję, w jednej kolejności i z podziałem na rodzaje
           Sample.kt        zmyślone sny, tylko w wersji debug
  inbox/   InboxNotice.kt   powiadomienie o nowych propozycjach, gdy aplikacja jest zamknięta
  update/  Release.kt, Updater.kt   nowsze wydanie na GitHubie i jego instalowanie
           UpdateNotice.kt  powiadomienie o nim, także gdy aplikacja jest zamknięta
           News.kt          historia zmian (`assets/changelog.json`) i potwierdzenie po aktualizacji
  ui/      Theme.kt         kolory, pismo, odstępy, kształty
           Common.kt, Pickers.kt   wspólne elementy
           Root.kt          zakładki i wszystkie ścieżki nawigacji
           Today, JournalList, DreamForm, DreamDetail, Atlas, Me   ekrany
           Account.kt       logowanie, stan synchronizacji, połączenie z ChatGPT i Claude
           Inbox.kt         „Do akceptacji”: wszystkie propozycje, filtry i decyzje zbiorcze
           Decide.kt        propozycje przy jednym śnie, ich słowa i wybór między dwiema wersjami
           ProposedDreams.kt   karta całego snu od agenta
           Month.kt         podsumowanie miesiąca
           Rituals.kt, Photos.kt   rytuały, synchroniczności i zdjęcia
           Insights.kt      wewnętrzne odkrycia i ich propozycje
```

Ekran czyta gotowy `Journal`, a zmienia go wyłącznie przez `JournalStore`. Zapis zawsze kończy się na telefonie;
synchronizacja jest osobnym krokiem, który niczego nie blokuje.

Nowy moduł zakładki *Ja* dostaje własne tabele, własną ścieżkę w `Root.kt` i zastępuje ekran „w przygotowaniu”.

### Model danych

| Tabela | Co zawiera |
|---|---|
| `dreams` | Wpis: sen albo „nie pamiętam”. Dzień snu i czas zapisu są osobne, datę można oznaczyć jako niepewną. `original` po zapisaniu się nie zmienia |
| `notes` | Datowane teksty: wersja poprawiona, skojarzenie, interpretacja (z pochodzeniem), refleksja, znaczenie symbolu i jego spotkanie na jawie, podsumowanie miesiąca, późniejsza obserwacja, inne wyjaśnienie |
| `feelings` | Emocje nazwane przez użytkowniczkę, z fazą (we śnie, po przebudzeniu, na jawie) i opcjonalnym natężeniem |
| `check_ins` | Samopoczucie w ciągu dnia |
| `elements`, `occurrences` | Hasła Atlasu: symbole, motywy (powracające sytuacje), osoby, miejsca i archetypy, oraz ich wystąpienia w snach. Znaczenia, skojarzenia, zdania przewodnie i hipotezy agenta są w `notes` (`element_id`) |
| `element_links` | Powiązane hasła Atlasu i to, co je łączy |
| `links` | Powiązane sny i to, co je łączy |
| `rituals`, `synchronicities` | Rytuały (zaproponowane, zaplanowane, wykonane) i synchroniczności z dwiema datami. Ich notatki i emocje są w `notes` i `feelings` (`about_id`) |
| `insights` | Wewnętrzne odkrycia: słowa użytkowniczki, kontekst i dzień, także sprzed lat albo nieznany. Interpretacja agenta jest osobno, w `notes` |
| `connections` | Powiązania rytuału, synchroniczności lub odkrycia ze snem, symbolem lub rytuałem (`Tie`) |
| `photos`, `photo_contents` | Zdjęcia rytuałów: rekord i osobno sam plik, zmniejszony do 900 KB i bez danych o miejscu |
| `sync`, `conflicts` | Czyj to dziennik i dokąd go pobrano; wersje snów czekające na wybór |

`proposed` w `notes`, `feelings`, `occurrences`, `links`, `insights`, `elements` i `element_links` oznacza propozycję agenta, która czeka na decyzję. Tabele importu (`Source`,
`RawNote`) dojdą z importem.

## Decyzje

- **Oryginał jest nienaruszalny.** Po zapisaniu formularz pokazuje go tylko do odczytu, a baza ignoruje próbę zmiany.
- **Najpierw poprawiona wersja.** Gdy sen ma wersję poprawioną, jej ostatni zapis jest główną treścią na ekranie snu i w podglądach
  (`Journal.textOf`), a oryginał jest zwinięty. Propozycja, która czeka na decyzję, niczego tu nie zmienia.
- **Cały dziennik w pamięci.** Przy setkach czy kilku tysiącach krótkich wpisów to prostsze i szybsze niż osobne zapytania.
- **Kolory.** Śliwka na kości słoniowej, stare złoto dla dat i liczb, w nocy głęboka śliwka. Wszystkie są w `ui/Theme.kt`
  (i tło startowe w `res/values*/themes.xml`), a ekrany biorą je z motywu. Test pilnuje kontrastu 4,5:1 w obu trybach.
- **Baza jest zaszyfrowana** (SQLCipher) losowym kluczem, zamkniętym kluczem z Android Keystore. Gdy nie da się jej otworzyć,
  aplikacja to mówi i niczego nie usuwa. Jawna baza z pierwszego prototypu jest przenoszona przy starcie.
- **Dziennik łączy się tylko z własnym API** i dopiero po zalogowaniu. Bez systemowej kopii w chmurze. Poza tym aplikacja pyta
  GitHub o swoje nowe wydanie i nic o sobie ani o dzienniku tam nie wysyła.
- **Aktualizacje jak w garden.** Otwarta aplikacja sprawdza wydania co 5 minut, zamknięta co 4 godziny, i mówi o każdym raz,
  bez dźwięku. Okno pobierania zasłania aplikację, bo Android zamyka ją do instalacji i niezapisany tekst mógłby przepaść.
  Listę zmian nowego wydania aplikacja czyta z jego `changelog.json` na GitHubie jeszcze przed instalacją. *Później* ukrywa
  propozycję do następnego wydania; w *Ustawienia → O aplikacji* jest zawsze.
- **Powiązania z podaniem powodu.** Podobne sny pokazują, co mają wspólnego; aplikacja nie ocenia, co to znaczy.
- **Słownik oddziela słowa użytkowniczki od hipotez.** Karta hasła ma osobno znaczenie, skojarzenia i zdanie przewodnie, a osobno hipotezy
  agenta. Każda część propozycji czeka na własną decyzję. Akceptacja czegokolwiek o nowym haśle wpuszcza też hasło, a jego odrzucenie
  usuwa wszystko, co o nim zaproponowano. Nowe znaczenie nie zastępuje starego: wcześniejsze zostają w historii.
- **Jedno miejsce na propozycje.** „Do akceptacji” zbiera propozycje z dziennika i całe sny, które czekają na serwerze. Te drugie
  są tylko w pamięci aplikacji. Zbiorcza decyzja dotyczy zaznaczonych i widocznych, a zbiorcze odrzucenie zawsze pyta.
- **Powiadomienie o propozycjach jest wyłączone, dopóki ktoś go nie włączy.** Bez usługi push: zamknięta aplikacja co pół godziny sama
  synchronizuje dziennik. Powiadomienie podaje tylko liczbę, a na zablokowanym ekranie nawet jej nie.
- **Serwer MCP w tym samym API** (`backend/src/routes/mcp.rs`), a nie osobny: te same dane i zasady, jedno
  wdrożenie. Szczegóły w [mcp.md](mcp.md).
- **Zgłoszenia przez API** (`backend/src/pmo.rs`) trafiają do PMO z imieniem i adresem zgłaszającej osoby, bez niczego z
  dziennika. Mogą je wysyłać aplikacja i czat, a czytać wszyscy, którzy mają dostęp do serwera.
- **Bez blokady PIN-em czy odciskiem palca** (decyzja z 31.12.2026): dostępu pilnuje logowanie.
