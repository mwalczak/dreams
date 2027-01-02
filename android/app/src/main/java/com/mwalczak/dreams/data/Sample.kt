package com.mwalczak.dreams.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Emotions and archetypes to choose from; the user can always write their own. */
val SUGGESTED_EMOTIONS = listOf("spokój", "radość", "ciekawość", "zachwyt", "czułość", "ulga", "tęsknota", "smutek", "lęk", "złość", "wstyd", "zagubienie")
val SUGGESTED_ARCHETYPES = listOf("Cień", "Anima", "Animus", "Jaźń", "Mędrzec", "Wielka Matka", "Dziecko", "Wędrowiec")

/** Invented dreams of an invented person, dated back from [today]. No real entry may ever be put here. */
fun sampleJournal(today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Everything = SampleWriter(today, zone).write()

private class SampleWriter(private val today: LocalDate, private val zone: ZoneId) {
    private val dreams = mutableListOf<Dream>()
    private val notes = mutableListOf<Note>()
    private val feelings = mutableListOf<Feeling>()
    private val elements = mutableListOf<Element>()
    private val occurrences = mutableListOf<Occurrence>()
    private val links = mutableListOf<DreamLink>()
    private val checkIns = mutableListOf<CheckIn>()

    private fun at(day: LocalDate, hour: Int, minute: Int = 0): Instant = day.atTime(hour, minute).atZone(zone).toInstant()

    private fun element(kind: ElementKind, name: String) = elements.find { it.kind == kind && it.name == name }
        ?: Element(newId(), kind, name, Stamp(at(today.minusDays(60), 7))).also(elements::add)

    private fun dream(
        ago: Long, title: String?, original: String, recall: Recall? = Recall.Clear, hour: Int = 7, dayCertain: Boolean = true,
        during: List<FeelingDraft> = emptyList(), after: List<FeelingDraft> = emptyList(),
        symbols: List<String> = emptyList(), people: List<String> = emptyList(), places: List<String> = emptyList(), archetypes: List<String> = emptyList(), motifs: List<String> = emptyList(),
        kind: EntryKind = EntryKind.Dream,
    ): String {
        val day = today.minusDays(ago)
        val stamp = Stamp(at(day, hour, 12))
        val dream = Dream(newId(), kind, recall, day, dayCertain, title, original, stamp).also(dreams::add)
        during.forEachIndexed { i, it -> feelings += Feeling(newId(), dream.id, null, Phase.During, it.name, it.intensity, i, stamp) }
        after.forEachIndexed { i, it -> feelings += Feeling(newId(), dream.id, null, Phase.After, it.name, it.intensity, i, stamp) }
        val seen = symbols.map { element(ElementKind.Symbol, it) } + people.map { element(ElementKind.Person, it) } +
            places.map { element(ElementKind.Place, it) } + archetypes.map { element(ElementKind.Archetype, it) } + motifs.map { element(ElementKind.Motif, it) }
        seen.forEach { occurrences += Occurrence(newId(), dream.id, it.id, stamp) }
        return dream.id
    }

    private fun note(kind: NoteKind, ago: Long, text: String, dream: String? = null, element: String? = null, origin: Origin? = null) {
        val day = today.minusDays(ago)
        notes += Note(newId(), kind, dream, element, origin, day, text, Stamp(at(day, 19)))
    }

    private fun f(name: String, intensity: Intensity? = null) = FeelingDraft(name, intensity)

    fun write(): Everything {
        val library = dream(
            1, "Biblioteka pod jeziorem",
            "Schodzę po kamiennych schodach pod powierzchnię jeziora, ale woda mnie nie moczy. Na dole jest biblioteka, bardzo cicha. " +
                "Starsza kobieta w szarym swetrze podaje mi książkę bez tytułu. Otwieram ją i wszystkie strony są puste, " +
                "a mimo to wiem, że to moja książka. Słychać, jak nad nami pada deszcz.",
            during = listOf(f("ciekawość", Intensity.Clear), f("spokój", Intensity.Strong)), after = listOf(f("tęsknota", Intensity.Light)),
            symbols = listOf("woda", "książka", "schody"), people = listOf("starsza kobieta"), places = listOf("biblioteka"), archetypes = listOf("Mędrzec"), motifs = listOf("zejście w głąb"),
        )
        note(NoteKind.Edited, 1, "Schodzę kamiennymi schodami pod powierzchnię jeziora. Woda mnie nie moczy. Na dole czeka cicha biblioteka, a starsza kobieta w szarym swetrze podaje mi książkę bez tytułu. Strony są puste, ale wiem, że to moja książka. Nad nami pada deszcz.", library)
        note(NoteKind.Association, 1, "Puste strony kojarzą mi się z zeszytem, który dostałam na początku szkoły. Bałam się go zabrudzić.", library)
        note(NoteKind.Interpretation, 1, "Może chodzi o coś, co dopiero mam napisać, a nie przeczytać.", library, origin = Origin.Own)
        note(NoteKind.Interpretation, 0, "Zejście pod wodę bywa u Junga obrazem spotkania z nieświadomym. To tylko trop, nie wyjaśnienie.", library, origin = Origin.Reading)
        note(NoteKind.Reflection, 0, "Przez cały dzień wracał do mnie dźwięk deszczu słyszany od spodu.", library)

        dream(3, null, "Tylko obraz: rudy lis siedzi na progu i patrzy, jakby na coś czekał.", Recall.Fragment, after = listOf(f("ciekawość")), symbols = listOf("lis", "próg"))
        dream(5, null, "", null, kind = EntryKind.NotRemembered, after = listOf(f("spokój", Intensity.Light)))

        val house = dream(
            8, "Dom z dodatkowym pokojem",
            "Jestem w domu, który wygląda jak dom dziadków, ale za szafą odkrywam drzwi. Za nimi pokój pełen roślin, " +
                "ktoś je podlewał przez wszystkie te lata. Na parapecie stoi szklanka z wodą. Czuję, że powinnam była wiedzieć o tym pokoju.",
            during = listOf(f("zachwyt", Intensity.Strong), f("wstyd", Intensity.Light)), after = listOf(f("radość")),
            symbols = listOf("drzwi", "woda", "rośliny"), places = listOf("dom dziadków"), archetypes = listOf("Jaźń"), motifs = listOf("ukryte przejście"),
        )
        note(NoteKind.Reflection, 7, "Co w moim życiu ktoś po cichu podlewał?", house)
        dream(
            8, "Spóźniony pociąg", "Drugi sen tej samej nocy. Biegnę po peronie z walizką, która robi się coraz lżejsza. Pociąg odjeżdża, a ja czuję ulgę.",
            hour = 9, during = listOf(f("lęk", Intensity.Clear), f("ulga", Intensity.Strong)), symbols = listOf("pociąg", "walizka"), places = listOf("dworzec"), archetypes = listOf("Wędrowiec"),
        )

        val river = dream(
            14, "Most bez poręczy", "Przechodzę przez most nad szeroką rzeką. Po drugiej stronie stoi moja siostra i macha latarką. Woda pod spodem jest zupełnie czarna, ale spokojna.",
            during = listOf(f("lęk", Intensity.Clear), f("czułość")), after = listOf(f("spokój")),
            symbols = listOf("most", "woda", "światło"), people = listOf("siostra"), places = listOf("rzeka"),
        )
        links += DreamLink(newId(), library, river, Stamp(at(today, 8)))
        note(NoteKind.Association, 14, "Latarka, z którą chodziłyśmy na strych.", river)

        dream(21, "Ktoś za ścianą", "Słyszę kroki za ścianą. Kiedy otwieram drzwi, stoi tam osoba o mojej twarzy i mówi: nareszcie.", during = listOf(f("lęk", Intensity.Strong)), after = listOf(f("zagubienie"), f("ciekawość")), symbols = listOf("drzwi"), people = listOf("sobowtór"), archetypes = listOf("Cień"), motifs = listOf("ukryte przejście"))
        dream(27, null, "", null, kind = EntryKind.NotRemembered)
        dream(36, "Ogród w zimie", "Pod śniegiem kwitną białe kwiaty. Dziecko pokazuje mi, gdzie nie stawać.", Recall.Fragment, dayCertain = false, during = listOf(f("czułość", Intensity.Clear)), after = listOf(f("spokój")), symbols = listOf("rośliny", "śnieg"), people = listOf("dziecko"), places = listOf("ogród"), archetypes = listOf("Dziecko"))
        dream(48, "List", "Dostaję list napisany moim pismem, z datą z przyszłości. Budzę się, zanim go otworzę.", during = listOf(f("ciekawość", Intensity.Strong)), after = listOf(f("tęsknota")), symbols = listOf("list", "książka"))

        val water = element(ElementKind.Symbol, "woda").id
        note(NoteKind.Meaning, 14, "Coś, czego głębokości nie znam, ale co mnie nie zalewa.", element = water)
        note(NoteKind.Meaning, 1, "Coraz częściej cisza i miejsce, do którego można zejść.", element = water)
        note(NoteKind.Meaning, 8, "Miejsce, które już jest moje, tylko jeszcze tam nie weszłam.", element = element(ElementKind.Symbol, "drzwi").id)

        note(NoteKind.Motto, 1, "Woda mnie niesie, jeśli przestaję walczyć.", element = water)
        note(NoteKind.Association, 10, "Kąpiele w jeziorze u dziadków, zawsze przed śniadaniem.", element = water)
        val passage = element(ElementKind.Motif, "ukryte przejście").id
        note(NoteKind.Meaning, 8, "Coś we mnie jest większe, niż myślałam.", element = passage)
        val together = listOf(water to element(ElementKind.Motif, "zejście w głąb").id, passage to element(ElementKind.Symbol, "drzwi").id).map { (a, b) -> ElementLink(newId(), a, b, Stamp(at(today, 9))) }

        val yesterday = CheckIn(newId(), today.minusDays(1), Mood.Calm, Stamp(at(today.minusDays(1), 8))).also(checkIns::add)
        feelings += Feeling(newId(), null, yesterday.id, Phase.Awake, "spokój", Intensity.Clear, 0, yesterday.stamp)

        val written = Stamp(at(today.minusDays(2), 20))
        val candle = Ritual(newId(), "Świeca przy oknie", "Zapalam świecę i przez chwilę patrzę na wodę w misce.", "Zamknąć miniony rok spokojnie.", RitualStatus.Done, today.minusDays(4), today.minusDays(2), written)
        val letter = Ritual(newId(), "List do siebie", "", "Zapisać, co chcę zabrać dalej.", RitualStatus.Planned, null, today.plusDays(5), written)
        feelings += Feeling(newId(), null, null, Phase.Awake, "spokój", Intensity.Strong, 0, written, aboutId = candle.id)
        notes += Note(newId(), NoteKind.Observation, day = today, text = "Dwa dni później nadal śpię spokojniej.", stamp = Stamp(at(today, 7)), aboutId = candle.id)
        notes += Note(newId(), NoteKind.Sighting, elementId = water, day = today.minusDays(6), text = "Zalana piwnica u sąsiadki. Pomagałam nosić wiadra.", stamp = Stamp(at(today.minusDays(6), 18)))
        val lantern = Synchronicity(newId(), "Latarka na moście", "Dwa tygodnie po śnie o moście zabrakło prądu i siostra przyszła po mnie z latarką.", today.minusDays(14), today.minusDays(2), written)
        notes += Note(newId(), NoteKind.Alternative, day = today.minusDays(2), text = "Siostra zawsze nosi latarkę, więc to mógł być przypadek.", stamp = written, aboutId = lantern.id)
        val ties = listOf(candle.id to library, candle.id to water, lantern.id to river, lantern.id to candle.id, lantern.id to element(ElementKind.Symbol, "światło").id).map { (about, other) -> Tie(newId(), about, other, written) }
        val silence = Insight(newId(), "Milczę, kiedy się boję, że kogoś zawiodę. To nie jest spokój.", "Po rozmowie z siostrą, której długo unikałam.", today.minusDays(13), true, null, Stamp(at(today.minusDays(13), 21)), false)
        val starts = Insight(newId(), "Lubię początki bardziej niż zakończenia.", "Pierwszy rok studiów, przeprowadzka.", today.minusYears(12), false, null, written, false)
        notes += Note(newId(), NoteKind.Reflection, day = today.minusDays(3), text = "Dziś powiedziałam to na głos.", stamp = Stamp(at(today.minusDays(3), 20)), aboutId = silence.id)
        return Everything(dreams, notes, feelings, checkIns, elements, occurrences, links, listOf(candle, letter), listOf(lantern), ties + Tie(newId(), silence.id, river, written), insights = listOf(silence, starts), elementLinks = together)
    }
}
