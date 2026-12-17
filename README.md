# Tłumacz na żywo (Android, offline)

Słucha dźwięku z telefonu (YouTube, przeglądarka, podcast) albo z mikrofonu,
tłumaczy go i od razu czyta tłumaczenie szybkim głosem.

```
AudioRecord 16 kHz ─► Silero VAD ─► Whisper (sherpa-onnx) ─► ML Kit Translate ─► TextToSpeech 1–4×
   (mikrofon albo       (tnie na       (rozpoznawanie,           (tłumaczenie            (adaptacyjna
    dźwięk z aplikacji)   frazy)         offline)                  offline)                prędkość)
```

Po pierwszym pobraniu modeli wszystko działa bez internetu.

## Wymagania

- Android 10+ (przechwytywanie dźwięku z aplikacji jest dostępne od API 29), telefon arm64
- Android Studio (Ladybug lub nowszy) albo JDK 17 i Android SDK 35
- polski głos w syntezatorze mowy: *Ustawienia → Ułatwienia dostępu → Zamiana tekstu na mowę*
  (np. Google TTS, pobierz głos „polski”)

## Uruchomienie

```bash
./scripts/setup.sh small        # pobiera .aar sherpa-onnx + modele i wgrywa je przez adb
./gradlew installDebug          # albo otwórz projekt w Android Studio i daj Run
```

Uwaga: katalog `Android/data/pl.jacek.tlumacz` powstaje dopiero po instalacji,
więc najpierw `installDebug`, raz uruchom aplikację, a potem `setup.sh`
(albo uruchom skrypt jeszcze raz).

Jeśli `.aar` w danej wersji ma inną nazwę: `SHERPA_VER=x.y.z ./scripts/setup.sh`.
Ostatecznie możesz zbudować `.aar` sam według `android/SherpaOnnxAar/README.md`
w repozytorium sherpa-onnx i wrzucić go do `app/libs/`.

### Który Whisper?

| model | rozmiar int8 | jakość | prędkość na średnim telefonie |
|---|---|---|---|
| tiny  | ~100 MB | słaba     | bardzo szybki |
| base  | ~160 MB | znośna    | szybki |
| small | ~360 MB | dobra     | ok. 1–2 s na frazę |
| turbo | ~1 GB   | najlepsza | tylko mocne telefony |

Zacznij od `small`. Jeśli opóźnienie jest za duże, przejdź na `base`.

## Jak używać

1. Wybierz źródło: **Dźwięk z telefonu** (filmy, podcasty) albo **Mikrofon** (rozmowa).
2. Wybierz język źródłowy (albo „Wykryj”) i docelowy (domyślnie polski).
3. Ustaw prędkość czytania. Opcja „Przyspieszaj…” podkręca tempo, gdy zbiera się kolejka,
   a przy dużym zatorze pomija stare zdania, żeby głos nie odjeżdżał od obrazu.
4. Start. Przy pierwszym użyciu danej pary języków ML Kit pobiera ok. 30 MB.

W trybie dźwięku z telefonu najlepiej słuchać przez słuchawki i przyciszyć oryginał w samej
aplikacji wideo. Głos tłumacza ma `USAGE_ASSISTANT`, więc nie wpada z powrotem do nagrania.
W trybie mikrofonu aplikacja przestaje słuchać na czas czytania, żeby nie tłumaczyć samej siebie.

## Ograniczenia

- Niektóre aplikacje blokują przechwytywanie swojego dźwięku (`allowAudioPlaybackCapture=false`),
  np. część komunikatorów i aplikacji DRM. YouTube w przeglądarce i większość odtwarzaczy działa.
- Opóźnienie to w praktyce pauza w mowie (0,3 s), Whisper (~1–2 s) i tłumaczenie (~50 ms).
- Tłumaczenie ML Kit jest szybkie, ale prostsze od DeepL czy LLM-a.

## Struktura

| plik | rola |
|---|---|
| `TranslatorService.kt` | serwis pierwszoplanowy, cały potok |
| `AudioCapture.kt`      | mikrofon / `AudioPlaybackCapture` |
| `Asr.kt`               | Silero VAD i Whisper (sherpa-onnx), filtr halucynacji |
| `TextTranslator.kt`    | ML Kit: wykrywanie języka i tłumaczenie |
| `Speaker.kt`           | TTS z adaptacyjną prędkością |
| `MainActivity.kt`      | ekran z ustawieniami i logiem |

## Pomysły na rozbudowę

- **Piper zamiast systemowego TTS**: sherpa-onnx ma `OfflineTts`. Model `vits-piper-pl_PL-*`
  brzmi naturalniej i pozwala na `speed` > 3 bez zniekształceń.
- **Tłumaczenie przez LLM/DeepL**, gdy jest internet: lepsza jakość, +0,5–1 s opóźnienia.
- **Pływające napisy** (`SYSTEM_ALERT_WINDOW`) nad filmem zamiast logu w aplikacji.
