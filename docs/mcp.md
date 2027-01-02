# ChatGPT i Claude (MCP)

Pod `https://dreams-api.walczaki.com/mcp` działa serwer [MCP](https://modelcontextprotocol.io). Czat, który użytkowniczka połączy ze
swoim kontem, czyta dziennik i dodaje propozycje. To jedyna droga dla AI: kluczy dla agentów nie ma.

## Połączenie

1. W ustawieniach czatu dodać własny serwer MCP (*custom connector*) z adresem `https://dreams-api.walczaki.com/mcp` i logowaniem OAuth.
   W Claude: <https://claude.ai/customize/connectors>, *+ Add → Add custom connector*. W ChatGPT: <https://chatgpt.com/plugins>,
   *+ → Add custom MCP server*; zależy to od planu.
2. Na stronie Atlasu wybrać *Zezwól* i zalogować się tym samym kontem Google co w aplikacji.

Te same kroki i adres pokazuje aplikacja w *Ja → Ustawienia → ChatGPT i Claude* (`ui/Account.kt`). Tam też widać połączone czaty. *Rozłącz* odbiera dostęp od razu.

Czaty pamiętają listę narzędzi z dnia połączenia i nikt nie mówi użytkowniczce, że jest stara. Odpowiedzi narzędzi są za to zawsze
świeże, więc `journal_overview` i `search_dreams` podają w `tools_now`, co serwer umie dziś (wprost z listy narzędzi, nic nie trzeba
dopisywać). Czat ze starą listą może wysłać nowy rodzaj dodatku mimo to, a gdy się nie uda, sam mówi, jak odświeżyć. Nowego
*narzędzia* bez odświeżenia nie użyje, dlatego lepiej rozszerzać istniejące.

Odświeżenie: w ChatGPT na
<https://chatgpt.com/plugins> otworzyć Atlas i wybrać *Refresh* ([opis OpenAI](https://developers.openai.com/apps-sdk/deploy/connect-chatgpt)),
w Claude wejść przez przeglądarkę albo połączyć go ponownie. Potem zacząć nową rozmowę. Aplikacja pokazuje to w *Gdy czat nie widzi nowości*.

W Claude Code: `claude mcp add --transport http atlas https://dreams-api.walczaki.com/mcp`, potem `/mcp`.

## Co czat może

| Narzędzie | |
|---|---|
| `journal_overview`, `search_dreams`, `read_dreams` | Czyta: przegląd, szukanie, całe sny z tym, co z nimi powiązane |
| `read_waking_days` | Czyta: samopoczucie i refleksje, a w `entries` wewnętrzne odkrycia, rytuały i synchroniczności |
| `look_at_photo` | Pokazuje jedno zdjęcie rytuału; cięższe niż 500 KB serwer zmniejsza. ChatGPT może go nie obejrzeć: są zgłoszenia, że gubi obrazy z MCP |
| `propose_additions` | Proponuje tytuł, wersję poprawioną, skojarzenie, refleksję, interpretację, emocję, symbol, powiązanie snów, podsumowanie miesiąca, wewnętrzne odkrycie, hasło słownika w Atlasie (`atlas_entry`) |
| `propose_dreams`, `list_proposed_dreams` | Proponuje całe nowe sny i sprawdza, co się z nimi stało |
| `search_reports`, `read_report_comments`, `report_idea_or_bug` | Zgłoszenia pomysłów i błędów aplikacji |
| `attach_to_report`, `file_upload_address` | Zdjęcia i filmy do zgłoszenia |

Propozycje czekają w aplikacji, w *Dziś → Do akceptacji*. Przyjmowania, zmiany ani usuwania zapisów w MCP nie
ma. Zasady dla czatu są w `backend/skills/dreams/MCP.md`.

## Zdjęcia i filmy w zgłoszeniach

Najpierw powstaje zgłoszenie, potem czat dodaje do niego pliki, najwyżej 3 naraz, każdy do 50 MB (`backend/src/routes/report_files.rs`):

- **ChatGPT** przekazuje pliki z rozmowy sam (`openai/fileParams`): podaje adres, spod którego serwer pobiera plik. Serwer pobiera tylko
  z hostów ChatGPT. OpenAI ich nie wymienia, więc lista jest z obserwacji; nieznany host trafia do logu. Aplikacja ChatGPT na telefon
  bywała zgłaszana jako nieprzekazująca adresu; wtedy zostaje link.
- **Claude** daje pliki tylko connectorom z oficjalnego katalogu, a tego w nim nie ma. Czat może za to sam wysłać plik na adres z
  `file_upload_address`, jeśli ma włączone uruchamianie kodu, a w ustawieniach sieci dozwoloną domenę `dreams-api.walczaki.com`.
- **Link** to ten sam adres otwarty w przeglądarce: strona z wyborem plików.

Adres działa 15 minut i pozwala tylko dodać pliki do jednego zgłoszenia. Jest zaszyfrowany `KEY_SECRET`, w bazie nic po nim nie ma.

## Logowanie

OAuth 2.1 z PKCE, w tym samym API (`backend/src/oauth.rs`, `routes/oauth.rs`):

- **Tylko ChatGPT i Claude.** Czat przedstawia się adresem swojego opisu (*Client ID Metadata Document*), a serwer czyta opisy wyłącznie
  z `chatgpt.com`, `claude.ai` i `claude.com`. Rejestracji klientów nie ma.
- **Kto to jest, mówi Google**, i obowiązuje ta sama lista `ALLOWED_EMAILS`, sprawdzana przy każdym zapytaniu.
- Prośba o dostęp nie jest zapisywana w bazie: wędruje zaszyfrowana i działa 10 minut, tylko w przeglądarce, w której się zaczęła.
- Token dostępu działa godzinę i tylko pod `/mcp`. Token odnowienia jest jednorazowy i wygasa po 90 dniach nieużywania. Użyty
  ponownie po ponad minucie kończy całe połączenie, bo mógł zostać skradziony. W bazie są tylko skróty tokenów.
- Biblioteka `rmcp` nic nie loguje (`main.rs`), bo w jej komunikatach mogłaby się znaleźć treść z dziennika.
