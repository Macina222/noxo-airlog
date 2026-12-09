# NOXO-DESIGN — wspólne zasady designu aplikacji Noxo

> Ten plik jest **identyczny w każdym repozytorium Noxo** (`docs/NOXO-DESIGN.md`) i jest importowany
> z `CLAUDE.md`. Zmieniasz go w jednym repo → skopiuj do pozostałych.
> Wersja pliku: **4** (2026-12-09)

## 1. Rodzina i role

| Repo | Rola wobec wspólnego designu |
|---|---|
| **noxo-airlog** (`Macina222/noxo-airlog`, katalog `android/`) | **ŹRÓDŁO PRAWDY.** Tu powstają i zmieniają się wspólne komponenty. |
| noxo-messenger | odbiorca — kopia 1:1 |
| noxo-drive (Maps + DriveLog, przyszłość) | odbiorca — kopia 1:1 w `core/designsystem` |
| **noxo-design** (przyszłość) | docelowa wspólna biblioteka, gdy pakiet się ustabilizuje (pkt 8) |

## 2. Wspólny pakiet

Wszystko, co wspólne, żyje w pakiecie **`pl.mzych.noxo.design`** — o tej samej nazwie w każdym repo.
Dzięki temu przejście na bibliotekę `noxo-design` nie zmieni ani jednego importu.

**Test „czy to wspólne?”:** komponent jest wspólny, jeśli przyjmuje tylko proste parametry
(tekst, ikony, liczby, kolory, lambdy, `Modifier`, sloty `@Composable`). **Jeśli przyjmuje typ danych
konkretnej aplikacji (np. `NowData` z AirLog) — nie jest wspólny** i zostaje w aplikacji.

## 3. Zawartość pakietu (inwentarz)

Katalog: `android/app/src/main/java/pl/mzych/noxo/design/`. Każdy plik z komponentami ma podgląd
`@NoxoPreviews` (jasny + ciemny, paleta Noxo).

| Plik | Elementy | Co to | Status |
|---|---|---|---|
| `Theme.kt` | `NoxoTheme`, `@NoxoPreviews`, `NoxoPreview` (internal) | `MaterialExpressiveTheme` + Dynamic Color (`dynamicColor = false` → paleta Noxo); para podglądów | ✅ |
| `Type.kt` + `res/font/google_sans_flex.ttf` | `GoogleSansFlex`, `Typography` | Google Sans Flex (zmienna, OFL), także style „Emphasized” | ✅ (import `R` poprawiany przy sync, pkt 7) |
| `Color.kt` | `NoxoSeed`, `NoxoLight`, `NoxoDark` (internal) | paleta z `#6D4AFF`, wariant **Vibrant** (material-color-utilities 0.3.0 = Theme Builder „Vibrant”), 48 ról | ✅ |
| `PillNavBar.kt` | `PillNavBar<T>`, `BottomBarSpacer` | pływająca nawigacja w kształcie pigułki; `alert` = tekst dostępności badge’a „!” albo `null` | ✅ |
| `SegmentedChoice.kt` | `SegmentedChoice<T>` | ekspresyjna grupa połączonych przycisków | ✅ |
| `CardHeader.kt` | `CardHeader`, `ScreenTitle`, `SectionTitle`, `DetailRow`, `ExpandIndicator` | tytuły (karta: ikona w kolorze motywu + pogrubienie), wiersz wyjaśnienia, strzałka rozwijania | ✅ |
| `Charts.kt` | `Sparkline`, `ComfortBar` | wykresy M3E (sprężynowe „rysowanie się”) | ✅ |
| `Donut.kt` | `Donut`, `DonutSlice` | wykres pierścieniowy M3E | ✅ |
| `Shimmer.kt` | `ShimmerBox` | szkielet ładowania | ✅ |
| `RefreshBox.kt` | `RefreshBox` | pull-to-refresh z ekspresyjnym wskaźnikiem | ✅ |
| `Banners.kt` | `DemoBanner`, `NoticeDialog` | baner trybu (np. demo), jednorazowy dialog z „Nie pokazuj więcej”; wszystkie teksty jako parametry | ✅ |

Kandydaci na później (dziś prywatne w AirLog): wspólna karta (`SettingsCard`/`ReportCard`: 28 dp,
`surfaceContainer`), `StatTile`. Do przemyślenia: `ComfortBar` rysuje strefę komfortu kolorem `primary`
(pogranicze zasady 7).

Status aktualizuj tutaj, w AirLog, a potem skopiuj plik do pozostałych repo.

## 4. Zasady

1. **Zmiany tylko w AirLog.** Wspólny komponent zmieniasz lub dodajesz najpierw w AirLog
   (`pl.mzych.noxo.design`), potem kopiujesz do innych repo.
2. **W repo-odbiorcach pakietu `pl.mzych.noxo.design` się nie edytuje.** Potrzebna zmiana?
   Zatrzymaj się, opisz ją i zaproponuj zrobienie jej w AirLog.
3. **Nowy komponent, który może się przydać gdzie indziej** (np. bąbelek czatu, karta statystyki) →
   od razu do AirLog/`noxo.design`, nawet jeśli AirLog go jeszcze nie używa.
4. Każdy skopiowany plik ma na górze nagłówek:
   `// Noxo design — synced from noxo-airlog@<krótki-hash-commita> — do not edit here`
5. Komponenty wspólne: bez stringów na sztywno (teksty jako parametry), bez logiki biznesowej,
   każdy z `@Preview` (jasny + ciemny), z komentarzem KDoc „co to i kiedy używać”.
6. Wnioski z testów AirLog obowiązują wszędzie (np. tytuły kart w kolorze motywu, bo szare się zlewały).
7. **Kolory statusów są stałe i nie pochodzą z motywu.** Jakość powietrza, korki, ostrzeżenia, błędy,
   „dobrze/źle” mają własne, sztywne kolory (np. `TIERS` w AirLog). I odwrotnie: **kolor motywu
   (`primary`, `tertiary`…) nigdy nie oznacza statusu.** Przy Dynamic Color `primary` zależy od tapety
   i może być zielony albo czerwony.
8. **Status nigdy tylko kolorem.** Każdy kolor statusu idzie w parze z napisem i/lub ikoną
   (np. nazwa poziomu + buźka na karcie jakości powietrza). Działa przy daltonizmie i przy każdym motywie.
9. **Kolory serii na wykresach nie mogą przypominać koloru marki** (`#6D4AFF` — fiolety i indygo
   odpadają), żeby seria danych nie wyglądała jak element interfejsu.

## 5. Kolor marki Noxo

**Seed: `#6D4AFF` — „nocny fiolet”** (wybrany 2026-12-09). Paletę generujemy z niego algorytmem
Material (material-color-utilities / Material Theme Builder), schemat jasny i ciemny.
Używany jako paleta zapasowa i świadomie: ikony, ekrany powitalne, widżety, opcja „Kolory: Noxo”
w ustawieniach (obok „Kolory: systemowe” = Dynamic Color). Dlaczego fiolet: nie koliduje z wodą
i zielenią na mapach, z „dobrym powietrzem” w AirLog ani z kolorami ostrzeżeń, błędów i korków.
Jedyny bliski kolor statusu to „Hazardous” w AirLog (`#7E22CE`, konwencja skal AQI) — zostaje,
ale zawsze z napisem i ikoną (zasada 8); można go przesunąć w stronę ciemnej śliwki/bordo.

## 6. Wersje (takie same w każdym repo)

Źródło: `android/gradle/libs.versions.toml` w AirLog. Podbijasz wersję → we wszystkich repo naraz.

| Co | Wersja |
|---|---|
| AGP | 9.5.3 |
| Kotlin | 2.2.10 |
| Compose BOM | 2026.02.01 |
| material3 | 1.5.0 |
| minSdk | 31 (Android 12+) |

## 7. Synchronizacja (procedura)

W repo-odbiorcy, z AirLog dołączonym przez `/add-dir` (lub `additionalDirectories`):
1. Porównaj `pl.mzych.noxo.design` z AirLog (pliki, nagłówki z hashem).
2. Skopiuj zmienione pliki 1:1, zaktualizuj hash w nagłówkach.
   Jedyny wyjątek: w `Type.kt` popraw import `R` na pakiet aplikacji-odbiorcy (font z `res/font/`).
3. Skopiuj `docs/NOXO-DESIGN.md`, jeśli w AirLog jest nowsza wersja.
4. Zbuduj i sprawdź ekrany używające zmienionych komponentów.
5. Commit: `design: sync noxo.design from noxo-airlog@<hash>`.

## 8. Wydzielenie biblioteki `noxo-design` (później)

Kiedy: pakiet przestaje się często zmieniać (np. po skończeniu Messengera, przed startem noxo-drive).
1. Nowe repo `noxo-design` z modułem biblioteki Android zawierającym `pl.mzych.noxo.design`.
2. W każdej aplikacji: `includeBuild("../noxo-design")` w `settings.gradle.kts` + zależność.
3. Usunąć kopie. Importy bez zmian. AirLog też przechodzi na bibliotekę.
4. Zaktualizować ten plik: źródłem prawdy staje się `noxo-design`.
