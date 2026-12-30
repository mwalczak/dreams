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
           Sample.kt        zmyślone sny
  ui/      Theme.kt         kolory, pismo, odstępy, kształty
           Common.kt, Pickers.kt   wspólne elementy
           Root.kt          zakładki i wszystkie ścieżki nawigacji
           Today, JournalList, DreamForm, DreamDetail, Atlas, Me   ekrany
```

Ekran czyta gotowy `Journal`, a zmienia go wyłącznie przez `JournalStore`. Zapis zawsze kończy się na telefonie;
synchronizacja będzie osobnym krokiem, który niczego nie blokuje.

Nowy moduł zakładki *Ja* dostaje własne tabele, własną ścieżkę w `Root.kt` i zastępuje ekran „w przygotowaniu”.

### Model danych

| Tabela | Co zawiera |
|---|---|
| `dreams` | Wpis: sen albo „nie pamiętam”. Dzień snu i czas zapisu są osobne, datę można oznaczyć jako niepewną. `original` po zapisaniu się nie zmienia |
| `notes` | Datowane teksty: wersja poprawiona, skojarzenie, interpretacja (z pochodzeniem), refleksja, znaczenie symbolu |
| `feelings` | Emocje nazwane przez użytkowniczkę, z fazą (we śnie, po przebudzeniu, na jawie) i opcjonalnym natężeniem |
| `check_ins` | Samopoczucie w ciągu dnia |
| `elements`, `occurrences` | Symbole, osoby, miejsca i archetypy oraz ich wystąpienia w snach |
| `links` | Sny powiązane ręcznie |

Tabele importu (`Source`, `RawNote`) dojdą z importem, a status „propozycja / zatwierdzone” razem z importem lub agentem:
dziś wszystko wpisuje sama użytkowniczka.

## Decyzje

- **Oryginał jest nienaruszalny.** Po zapisaniu formularz pokazuje go tylko do odczytu, a baza ignoruje próbę zmiany.
- **Cały dziennik w pamięci.** Przy setkach czy kilku tysiącach krótkich wpisów to prostsze i szybsze niż osobne zapytania.
- **Kolory.** Szałwia i bursztyn z palety mają na piasku kontrast około 3:1, za mało dla tekstu. Wypełniają kształty, a tekst
  i przyciski używają ich ciemniejszych odcieni. Test pilnuje kontrastu 4,5:1 w obu trybach.
- **Bez uprawnienia do internetu** i bez systemowej kopii w chmurze, dopóki synchronizacja nie zostanie uzgodniona.
- **Powiązania z podaniem powodu.** Podobne sny pokazują, co mają wspólnego; aplikacja nie ocenia, co to znaczy.

## Zanim pojawią się prawdziwe sny

1. Szyfrowanie bazy na telefonie (SQLCipher, klucz w Android Keystore) i opcjonalna blokada PIN-em lub biometrią.
2. Serwer, logowanie i synchronizacja według [synchronizacja.md](synchronizacja.md), sprawdzone na zmyślonych danych.
3. Kopie zapasowe z próbą odtworzenia.
4. Usunięcie zmyślonych snów z pierwszego uruchomienia.
