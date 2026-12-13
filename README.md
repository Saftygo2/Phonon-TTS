# Phonon TTS dla Androida

Natywny, lokalny systemowy silnik zamiany tekstu na mowę (**Android `TextToSpeechService`**) w języku Kotlin (Jetpack Compose + Material 3), oparty na architekturze **Gradium Phonon TTS** (`xn-ptts` / `libptts_ffi.so`). Aplikacja działa całkowicie offline po pobraniu wybranego modelu językowego i może zostać ustawiona jako domyślny syntezator mowy w ustawieniach systemu Android.

---

## Główne funkcje

### 1. Systemowy silnik TTS Androida (`TextToSpeechService`)
- Pełna integracja z systemowym API zamiany tekstu na mowę (`android.intent.action.TTS_SERVICE`) — działa w czytnikach e-booków (np. Legimi, Moon+ Reader), przeglądarkach oraz z czytnikiem ekranu TalkBack.
- Zgodne z Androidem mapowanie kodów języków **ISO 639-1 ↔ ISO 639-2/T** (m.in. `pl` ↔ `pol`, `en` ↔ `eng`, `de` ↔ `deu`, `fr` ↔ `fra`, `es` ↔ `spa`).
- Obsługa systemowej szybkości mowy (`speechRate`), natychmiastowego zatrzymywania syntezy (`onStop`) oraz aktywności ustawień silnika (`EngineSettingsActivity`) otwieranej bezpośrednio z ustawień systemowych Androida.
- Optymalizacja przełączania głosów (`.safetensors` ładowane wyłącznie przy realnej zmianie aktywnego głosu) oraz strumieniowy bufor audio PCM 16-bit mono.

### 2. „Udostępnij i odsłuchaj” (`ACTION_SEND`), `MediaSession` i Wyłącznik Czasowy (`PhononReaderService`)
- Bezpośrednia integracja z systemowym menu **Udostępnij** (`android.intent.action.SEND`, `text/plain`) — zaznaczony fragment tekstu lub artykuł z przeglądarki albo czytnika trafia bezpośrednio do aplikacji i automatycznie rozpoczyna czytanie na głos.
- Usługa pierwszoplanowa (`PhononReaderService`, `foregroundServiceType="mediaPlayback"`) gwarantuje ciągłe odtwarzanie w tle oraz po zablokowaniu ekranu.
- Integracja z natywnym **`MediaSession`** oraz `Notification.MediaStyle`: pełne sterowanie z ekranu blokady i przycisków słuchawek Bluetooth (**Play / Pauza**, **Poprzedni / Następny segment**, **Stop**) wraz ze wskaźnikiem postępu (`Segment X / Y`) również w zakładce testowej.
- **Wyłącznik czasowy (Sleep Timer)**: opcje `Wył.`, `15 min`, `30 min`, `45 min`, `60 min` z odliczaniem czasu na żywo oraz płynnym **2-sekundowym wyciszeniem (fade-out)** przed automatycznym zatrzymaniem odtwarzania i zwolnieniem zasobów.

### 3. Obsługa 15 języków i menedżer modeli Hugging Face
Aplikacja wspiera wszystkie 15 języków modeli Gradium Phonon TTS:
- Polski (`pl`), Angielski (`en`), Niemiecki (`de`), Francuski (`fr`), Hiszpański (`es`), Portugalski (`pt`), Włoski (`it`), Niderlandzki (`nl`), Szwedzki (`sv`), Norweski (`no`), Fiński (`fi`), Arabski (`ar`), Hindi (`hi`), Japoński (`ja`), Koreański (`ko`).

Wbudowany menedżer modeli pozwala:
- pobierać modele bezpośrednio z **Hugging Face** (zarówno publiczne, jak `gradium/phonon-31m-en`, jak i wymagające tokena dostępowego HF, np. `gradium/phonon-40m-pl` i `gradium/phonon-40m-multilingual`),
- przeglądać i pobierać dodatkowe głosy z katalogu `gradium/phonon-voices` lub importować własne pliki głosów `.safetensors`,
- zarządzać aktywnym modelem, głosem narratora oraz osobnym głosem dialogowym.

### 4. Reżyseria literacka, intonacja i dialogi (`EmotionTextAnalyzer`)
Lokalny analizator tekstu (`EmotionTextAnalyzer` i `TextSegmenter`) w czasie rzeczywistym:
- rozpoznaje nagłówki i tytuły pozbawione kropki końcowej, dopisuje kropkę dla naturalnego opadania intonacji i dodaje konfigurowalną pauzę (domyślnie `550 ms`),
- przełącza na wybrany głos dialogowy wyłącznie dla akapitów rozpoczynających się od myślnika (`—`, `–`, `-`) lub otwierającego cudzysłowu (`„`, `"`, `«`), zachowując śródzdaniowe cytaty w narracji jako spójny, niepodzielny segment narratora bez sztucznych przerw,
- utrzymuje ciągłość wypowiedzi po interpunkcji wewnątrz cudzysłowów (`„Nie wierzę!” — krzyknął.`, `„Zrobimy to.” powiedział spokojnie.`),
- analizuje **inquity literackie** po wypowiedzi (np. *— krzyknął, warknęła, wyszeptała drżącym głosem, westchnęła ze łzami, roześmiała się*), nadając odpowiedni profil emocjonalny całej linii dialogowej,
- dynamicznie dopasowuje tempo scen akcji (krótkie zdania < 35 znaków) oraz opisów literackich (> 150 znaków),
- **Fast First-Chunk**: dla pierwszego segmentu po tytule/nagłówku lub na początku tekstu wyłącza łączenie zdań (a zdania > 140 znaków dzieli dodatkowo na pierwszym przecinku/spójniku po 80. znaku), eliminując przerwę przed rozpoczęciem czytania długiego akapitu,
- łączy krótkie fragmenty poniżej 40 znaków z sąsiednim zdaniem tego samego głosu i wstawia pauzy międzyakapitowe (`300 ms`) wyłącznie po tytułach, akapitach i pełnych liniach dialogowych,
- obsługuje jawne tagi w nawiasach (`[szept]`, `[złość]`, `[smutek]`, `[radość]`, `[pytanie]`, `[spokojnie]`) oraz podstawowe znaczniki SSML (`<speak>`, `<prosody>`, `<break>`).

### 5. Procesor audio Sonic DSP z trybem Zero-Allocation i filtrem ciepła (`SonicAudioProcessor`)
- Implementacja algorytmu **WSOLA** w czystym Kotlinie do płynnego rozciągania czasowego i regulacji głośności z zabezpieczeniem przed przesterowaniem `[-32768, 32767]`.
- **Tryb Zero-Allocation**: gdy `speed` i `volume` mieszczą się w `0.99f..1.01f` bez aktywnego filtra ciepła, procesor całkowicie omija WSOLA i alokacje tablic pośrednich; dla aktywnej obróbki reużywa buforów `ThreadLocal` w obrębie wątku roboczego.
- Dyskretny filtr dolnoprzepustowy **IIR (ciepło brzmienia)** stosowany selektywnie dla profili `WHISPER` oraz `SADNESS`, nadający intymną, głęboką barwę bez obciążania procesora.
- Bezstratny flush końcówki bufora oraz 5 ms liniowy fade-in i fade-out (120 próbek przy 24 kHz) eliminujący trzaski na łączeniach.

### 6. Wydajność, bateria, buforowanie z wyprzedzeniem i eksport `.m4a`
- **Inteligentne oszczędzanie baterii**: automatyczne zwalnianie modelu natywnego z pamięci RAM po **3 minutach** bezczynności (`Idle Auto-Unload` z bezpiecznym ponownym załadowaniem przy kolejnej syntezie), dynamiczne zarządzanie blokadą `PARTIAL_WAKE_LOCK` wyłącznie podczas aktywnego czytania oraz łączenie kolejnych neutralnych zdań tego samego głosu w bloki do **300 znaków** (od drugiego zdania akapitu).
- **Lookahead Prefetch (Producer/Consumer, max 2 segmenty)**: kanał `Channel<AudioSegmentChunk>(capacity = 2)` z wyprzedzeniem generuje kolejne 1–2 zdania na jednowątkowym executorze natywnym podczas odtwarzania bieżącego fragmentu, zapewniając płynne przejścia bez mikro-przerw oraz natychmiastowe przerwanie po kliknięciu *Stop* lub *Pauza*.
- **Eksport do lekkiego pliku audio `.m4a` (AAC-LC 96 kbps)**: przycisk **„Zapisz audio (.m4a)”** koduje strumieniowo audio przy użyciu sprzętowego enkodera Androida `MediaCodec` + `MediaMuxer` bezpośrednio do wybranej lokalizacji SAF (ok. 10× mniejsze pliki niż WAV przy znikomym zużyciu CPU).

### 7. Zaawansowana polska normalizacja tekstu (`PolishTextNormalizer`)
Wielostopniowy normalizator działający lokalnie przed wywołaniem silnika natywnego:
- **Własny słownik wymowy + kopia zapasowa `.json`**: użytkownik może definiować własne pary `tekst oryginalny → wymowa fonetyczna` bezpośrednio w ustawieniach oraz eksportować/importować całą konfigurację i słownik do pliku JSON poprzez systemowy Storage Access Framework (SAF).
- **Filtrowanie przypisów i separatorów ozdobnych** (włączane w ustawieniach): pomija odsyłacze typu `[1]`, `[przyp. tłum.]`, gwiazdki przy słowach (`słowo*`) oraz ozdobne linie `---`, `***`, `===`, `~~~`, `•••` (zamieniając je na naturalną pauzę międzyakapitową) oraz bezpiecznie usuwa znaki cudzysłowów przed syntezą.
- **Ceny jednostkowe z ukośnikiem** (`1,25 zł/kg` → `jeden złoty dwadzieścia pięć groszy za kilogram`, `zł/l`, `zł/szt.`, `zł/m²`, `zł/kWh`, `zł/godz.`),
- **Daty historyczne i skróty er** (`w 44 r. p.n.e.`, `od 753 r. p. n. e.`, `do 313 r. n.e.`, `w V w. p.n.e.`),
- **Liczebniki porządkowe i przypadki po przyimkach** (`92 urodziny`, `80 rocznica`, `w 92 roku`, `na 3 piętrze`, `po 65. roku życia`, `15 grudnia`, `1. maja`),
- **Prasa, skróty redakcyjne, firmy i tytuły** (`m.in.`, `np.`, `itd.`, `ws.`, `ds.`, `tzw.`, `bm.`, `br.`, `ub.`, `15 proc.`, `Orlen S.A.`, `Alfa Sp. z o.o.`, `1,8 mln zł`, `4,3 tys.`),
- **Liczby rzymskie (`I`–`XXX`), ułamki, zakresy i liczby ujemne** (`3,5`, `10-15 minut`, `1939–1945`, `-15°C`),
- **Kody, waluty, jednostki, domeny i anglicyzmy** (`COVID-19`, `USB-C`, `500+`, `dziennik.pl` → `dziennik kropka pe-el`, `FBI`, `NASA`, `CPU`, `GPU`, `iOS`),
- **Wtrącenia konwersacyjne (hesitations), myślniki i sieroty typograficzne** (`Hmm...`, `No cóż...`, normalizacja `?!` / `!!!`, bezpieczne łączenie jednoliterowych spójników).

---

## Wymagania i budowanie projektu

- **Android**: `minSdk = 26` (Android 8.0+), `targetSdk = 35`
- **Architektury natywne (ABI)**: `arm64-v8a`, `x86_64`
- **Warstwa natywna**: prekompilowane biblioteki `libptts_ffi.so` w katalogu `app/src/main/jniLibs/` (budowane z podprojektu `xn-ptts/ptts-ffi` przy użyciu `cargo-ndk`).

### Polecenia Gradle

```bash
# Uruchomienie testów jednostkowych
./gradlew :app:testDebugUnitTest --tests com.example.ExampleUnitTest

# Zbudowanie paczki APK (Debug)
./gradlew assembleDebug
```

---

## Licencja

- **Kod aplikacji Android (Kotlin / Jetpack Compose)**: udostępniany na licencji **MIT** — szczegóły w pliku [`LICENSE`](LICENSE).
- **Silnik natywny `xn-ptts` (`ptts-ffi`)**: udostępniany na podwójnej licencji **MIT / Apache-2.0** — szczegóły w plikach [`xn-ptts/LICENSE-MIT`](xn-ptts/LICENSE-MIT) oraz [`xn-ptts/LICENSE-APACHE`](xn-ptts/LICENSE-APACHE).
- **Modele i głosy Gradium Phonon TTS**: podlegają licencjom określonym w ich repozytoriach na Hugging Face (m.in. **CC BY-NC 4.0** dla modeli `gradium/phonon-40m-*` oraz **Apache 2.0** dla `gradium/phonon-31m-en`).
