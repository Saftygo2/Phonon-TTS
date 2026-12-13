# Phonon TTS dla Androida

Natywny, lokalny systemowy silnik zamiany tekstu na mowę (**Android `TextToSpeechService`**) w języku Kotlin (Jetpack Compose + Material 3), oparty na architekturze **Gradium Phonon TTS** (`xn-ptts` / `libptts_ffi.so`). Aplikacja działa całkowicie offline po pobraniu wybranego modelu językowego i może zostać ustawiona jako domyślny syntezator mowy w ustawieniach systemu Android.

---

## Główne funkcje

### 1. Systemowy silnik TTS Androida (`TextToSpeechService`)
- Pełna integracja z systemowym API zamiany tekstu na mowę (`android.intent.action.TTS_SERVICE`) — działa w czytnikach e-booków (np. Legimi, Moon+ Reader), przeglądarkach oraz z czytnikiem ekranu TalkBack.
- Zgodne z Androidem mapowanie kodów języków **ISO 639-1 ↔ ISO 639-2/T** (m.in. `pl` ↔ `pol`, `en` ↔ `eng`, `de` ↔ `deu`, `fr` ↔ `fra`, `es` ↔ `spa`).
- Obsługa systemowej szybkości mowy (`speechRate`), natychmiastowego zatrzymywania syntezy (`onStop`) oraz aktywności ustawień silnika (`EngineSettingsActivity`) otwieranej bezpośrednio z ustawień systemowych Androida.
- Optymalizacja przełączania głosów (`.safetensors` ładowane wyłącznie przy realnej zmianie aktywnego głosu) oraz strumieniowy bufor audio PCM 16-bit mono.

### 2. Obsługa 15 języków i menedżer modeli Hugging Face
Aplikacja wspiera wszystkie 15 języków modeli Gradium Phonon TTS:
- Polski (`pl`), Angielski (`en`), Niemiecki (`de`), Francuski (`fr`), Hiszpański (`es`), Portugalski (`pt`), Włoski (`it`), Niderlandzki (`nl`), Szwedzki (`sv`), Norweski (`no`), Fiński (`fi`), Arabski (`ar`), Hindi (`hi`), Japoński (`ja`), Koreański (`ko`).

Wbudowany menedżer modeli pozwala:
- pobierać modele bezpośrednio z **Hugging Face** (zarówno publiczne, jak `gradium/phonon-31m-en`, jak i wymagające tokena dostępowego HF, np. `gradium/phonon-40m-pl` i `gradium/phonon-40m-multilingual`),
- przeglądać i pobierać dodatkowe głosy z katalogu `gradium/phonon-voices` lub importować własne pliki głosów `.safetensors`,
- zarządzać aktywnym modelem, głosem narratora oraz osobnym głosem dialogowym.

### 3. Inteligentna intonacja, dialogi i segmentacja tekstu
Lokalny analizator tekstu (`EmotionTextAnalyzer` i `TextSegmenter`) w czasie rzeczywistym:
- rozpoznaje nagłówki i tytuły pozbawione kropki końcowej, dopisuje kropkę dla naturalnego opadania intonacji i dodaje konfigurowalną pauzę (domyślnie `550 ms`),
- grupuje linie dialogowe rozpoczynające się od myślnika (`—`, `–`, `-`) w spójne segmenty i automatycznie przełącza na wybrany głos dialogowy,
- łączy krótkie fragmenty poniżej 40 znaków z sąsiednim zdaniem tego samego głosu, eliminując efekt szarpania i urywania słów,
- wstawia pauzy międzyakapitowe (domyślnie `300 ms`) wyłącznie po tytułach, akapitach i pełnych liniach dialogowych,
- rozpoznaje emocje na podstawie kontekstu, interpunkcji i słów kluczowych (`ANGER`, `SADNESS`, `WHISPER`, `JOY`, `QUESTION`, `NEUTRAL`),
- obsługuje jawne tagi w nawiasach (`[szept]`, `[złość]`, `[smutek]`, `[radość]`, `[pytanie]`, `[spokojnie]`) oraz podstawowe znaczniki SSML (`<speak>`, `<prosody>`, `<break>`).

### 4. Stabilny procesor audio Sonic DSP (`SonicAudioProcessor`)
- Implementacja algorytmu **WSOLA** w czystym Kotlinie do płynnego rozciągania czasowego i regulacji głośności z zabezpieczeniem przed przesterowaniem `[-32768, 32767]`.
- Bezstratny flush końcówki bufora oraz 5 ms liniowy fade-in i fade-out (120 próbek przy 24 kHz) eliminujący trzaski na łączeniach.
- Całkowite pominięcie przetwarzania DSP dla profilu neutralnego (`speed = 1.0`, `volume = 1.0`).

### 5. Zaawansowana polska normalizacja tekstu (`PolishTextNormalizer`)
Wielostopniowy normalizator działający lokalnie przed wywołaniem silnika natywnego (można go włączać i wyłączać w ustawieniach):
- **Skróty redakcyjne i tytuły** (`m.in.`, `np.`, `itd.`, `rozdz.`, `ul.`, `prof.`, `dr`, `św.`, `§`, `tys.`, `mln`, `mld`),
- **Liczby rzymskie (`I`–`XXX`)** odmieniane kontekstowo (`Rozdział I`, `Jan III`, `w XIX w.`, `II wojna`),
- **Daty, lata i godziny** (`13.12.2026`, `w 2025 r.`, `o 14:30`, `godz. 8:05`),
- **Waluty, jednostki i liczebniki** (`15 zł`, `4 gr`, `50%`, `25°C`, `90 km/h`, `16 GB`, `550 ms`),
- **Skrótowce i formy odmienione** (`ONZ` → `o-en-zet`, `ONZ-etu` → `o-en-zetu`, `IT-owców` → `aj-ti-owców`, `PC-ta` → `pe-ceta`),
- **Myślniki dialogowe i wtrącenia** (usuwanie myślnika dialogowego na początku linii, czyszczenie wtrąceń po interpunkcji `Stój! — krzyknął`, zamiana myślników śródzdaniowych ` — ` na `... ` z zachowaniem dywizów wewnątrzwyrazowych typu `biało-czerwony`).

---

## Wymagania i budowanie projektu

- **Android**: `minSdk = 26` (Android 8.0+), `targetSdk = 35`
- **Architektury natywne (ABI)**: `arm64-v8a`, `x86_64`
- **Warstwa natywna**: prekompilowane biblioteki `libptts_ffi.so` w katalogu `app/src/main/jniLibs/` (budowane z podprojektu `xn-ptts/ptts-ffi` przy użyciu `cargo-ndk`).

### Polecenia Gradle

```bash
# Uruchomienie testów jednostkowych i Robolectric
./gradlew :app:testDebugUnitTest

# Zbudowanie paczki APK (Debug)
./gradlew assembleDebug
```

---

## Licencja

- **Kod aplikacji Android (Kotlin / Jetpack Compose)**: udostępniany na licencji **MIT** — szczegóły w pliku [`LICENSE`](LICENSE).
- **Silnik natywny `xn-ptts` (`ptts-ffi`)**: udostępniany na podwójnej licencji **MIT / Apache-2.0** — szczegóły w plikach [`xn-ptts/LICENSE-MIT`](xn-ptts/LICENSE-MIT) oraz [`xn-ptts/LICENSE-APACHE`](xn-ptts/LICENSE-APACHE).
- **Modele i głosy Gradium Phonon TTS**: podlegają licencjom określonym w ich repozytoriach na Hugging Face (m.in. **CC BY-NC 4.0** dla modeli `gradium/phonon-40m-*` oraz **Apache 2.0** dla `gradium/phonon-31m-en`).
