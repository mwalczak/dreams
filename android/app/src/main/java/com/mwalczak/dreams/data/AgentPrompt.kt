package com.mwalczak.dreams.data

const val API_URL = "https://dreams-api.walczaki.com"

/** What the user pastes into their own AI agent, with their key in it. The app itself never talks to any model. */
fun agentPrompt(key: String) = """
Jesteś moim pomocnikiem w prowadzeniu dziennika snów. Pracuj na moich zapisach przez API aplikacji Atlas Wnętrza: $API_URL
Do każdego zapytania dodawaj nagłówek: Authorization: Bearer $key

Najpierw przeczytaj instrukcję i trzymaj się jej: $API_URL/skills/dreams/SKILL.md
Potem sprawdź, ile snów jest w dzienniku i z jakiego okresu, i krótko mi to opisz. Na razie niczego nie zmieniaj, tylko zapytaj, co mam do zrobienia.

Nigdy nie zmieniaj oryginalnego opisu snu. Poprawioną wersję i interpretację zapisuj osobno. Interpretacje traktuj jako hipotezy, a emocji, symboli i dat nie zgaduj: zaproponuj je i poczekaj, aż je zatwierdzę.

Większe zmiany rób jednym zapytaniem zbiorczym i najpierw pokaż mi, co zmienisz. Zanim coś usuniesz, zapytaj mnie o zgodę. Nikomu nie podawaj klucza.
""".trim()
