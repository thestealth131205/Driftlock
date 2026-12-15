# TODO.md — DriftLock

## Phase 0 — Verstehen, bevor gebaut wird (Touch-Korrektur)
- [ ] `TextKeyboardLayout.kt` vollständig lesen: Wie wird aktuell aus einem `MotionEvent`/Touch-Koordinaten eine Taste bestimmt? Gibt es schon ein Äquivalent zu `KeyDefinition` (Zentrum + Radius), oder nur `Rect`/Bounds?
- [ ] Prüfen, ob FlorisBoard schon eine Form von Fehlerkorrektur/Hitbox-Erweiterung eingebaut hat (manche Tastaturen vergrößern z. B. die Hitbox der wahrscheinlichsten nächsten Taste) — nicht doppelt bauen, ggf. darauf aufsetzen.
- [ ] Den Punkt finden, an dem ein getipptes Wort als "final/bestätigt" gilt (Leertaste, Satzzeichen, Vorschlag angetippt) — das ist der Trigger für `WordTouchAligner.align()`.
- [ ] Prüfen, ob/wie Rohtouches pro Zeichen aktuell überhaupt mitgeschrieben werden (Liste von `TouchSample`-artigen Daten) oder ob das neu eingeführt werden muss.
- [ ] Abgrenzung zu Glide-Typing (`GlideTypingGesture.kt`) klären: Die Korrektur soll vermutlich nur für Tap-Tipping gelten, nicht für Wischeingabe — mit dem Nutzer bestätigen.

## Phase 1 — Die drei Touch-Korrektur-Bausteine integrieren
- [ ] `KeyOffsetStore`, `WordTouchAligner`, `DynamicKeyResolver` aus dem Nutzer-Beispielcode in die echte Paketstruktur übernehmen (z. B. `ime/text/keyboard/correction/` als neuer Unterordner), an echte FlorisBoard-Typen anpassen (`KeyDefinition` ggf. durch bestehende Key-Klasse ersetzen oder als Adapter davor hängen).
- [ ] `DynamicKeyResolver` in den bestehenden Touch-Erkennungspfad einhängen, ohne das bisherige Verhalten für Nutzer ohne gelernte Offsets zu verändern (Offset defaultet auf `(0,0)` → muss sich wie vorher verhalten).
- [ ] Trigger für `recordSample()` einbauen: nach Wortbestätigung `WordTouchAligner.align()` aufrufen, Ergebnis-Paare in `KeyOffsetStore` einspeisen.
- [ ] Alle Zeichen vor `recordSample()`/vor dem Store-Zugriff auf `lowercaseChar()` normalisieren, damit „e"/„E" denselben Lernverlauf teilen (siehe memory.md „Praxis-Hinweise").
- [ ] Backspace-Erkennung einbauen: Wird ein Wort gelöscht statt über die Vorschlagsleiste bestätigt, den zugehörigen Touch-Puffer verwerfen statt ihn `WordTouchAligner`/`KeyOffsetStore` zuzuführen.
- [ ] Pro Layout-Zustand (Hochformat, Querformat, Zahlen-/Sonderzeichen-Ebene) eine eigene `KeyOffsetStore`-Instanz vorsehen — bei der Übernahme in die echte Paketstruktur gleich als Map/Registry pro Layout-Key anlegen, nicht als Singleton.

## Phase 1B — Persistenz der Touch-Korrektur
- [ ] Entscheiden (mit Nutzer klären): Offsets pro Gerät/Profil dauerhaft speichern (z. B. eigene kleine Datei/Preferences/Room) oder nur pro App-Sitzung im Speicher halten?
- [ ] Falls dauerhaft: Lade-/Speicherlogik beim IME-Start/-Stop einbauen, Format so wählen, dass es sich einfach zurücksetzen lässt (z. B. "Tastatur-Lernen zurücksetzen"-Option in den Einstellungen).

## Phase 2 — Autokorrektur Deutsch + Englisch (neues Vorhaben, 2026-12-15 beauftragt)

### 2.0 — Rechercheergebnis (bereits erledigt)
Bestehende NLP-Struktur ist Gerüst ohne Funktion:
- `LatinLanguageProvider.suggest()` liefert immer leere Liste (echter Code auskommentiert).
- `LatinLanguageProvider.spell()` nur hartcodierte Demo-Wörter.
- `ImeController.emitCompletion()` (Ersetzen des Editor-Texts durch gewählten Vorschlag) komplett auskommentiert, gibt immer `false` zurück.
- `NlpManager.getAutoCommitCandidate()` existiert, wird von niemandem aufgerufen.
- Einziges Wörterbuch: `assets/ime/dict/data.json`, nur englische Testwörter, keine Locale-Trennung.
- `LanguagePackExtension.kt` komplett deaktiviert, `edit()` hat `TODO("LOL LMAO")`.
- Keine Autocorrect-Preference; `TypingScreen.kt` zeigt explizit "Suggestions... are not available in this release".

### 2.1 — Wörterbücher DE/EN
- [x] Quelle festgelegt: `hermitdave/FrequencyWords` (GitHub, MIT-Lizenz), `en_50k.txt`/`de_50k.txt` (2018, OpenSubtitles-Korpus).
- [x] Datenformat pro Locale getrennt: `assets/ime/dict/en.json`, `assets/ime/dict/de.json` angelegt — gleiches Schema wie `data.json` (`Wort → Score 0–255`), je 30.000 Einträge (nur alphabetische Tokens, Duplikate nach Lowercasing entfernt), Score logarithmisch aus Rohhäufigkeit skaliert.
- [x] Attribution für hermitdave/FrequencyWords (MIT) im About-Screen ergänzt: neuer Eintrag „Dictionary data" (zwischen „Based on FlorisBoard" und „Version") in `AboutScreen.kt` + `strings.xml` (`about__dictionaries__title`/`__summary`).
- [x] Ladepfad in `LatinLanguageProvider` gebaut: `dictionaryLanguageFor()`/`loadDictionary()`/`dictionaryFor()` laden `en.json`/`de.json` passend zu `subtype.primaryLocale.language` (Fallback auf `en` für alle anderen Sprachen), pro Sprache gecacht in `dictionaries` (`GuardedByLock`-Map). `getListOfWords()`/`getFrequencyForWord()` nutzen jetzt `dictionaryFor(subtype)` statt der alten globalen `wordData`-Map.
- [x] Alte `data.json` nicht mehr referenziert (war nur in `LatinLanguageProvider` fest verdrahtet, jetzt entfernt — Datei selbst liegt noch unter `assets/ime/dict/`, kann bei Bedarf separat gelöscht werden).

### 2.2 — Korrektur-Engine (erledigt 2026-12-15)
- [x] `LatinLanguageProvider.spell()` real implementiert: Wort gegen Dictionary prüfen, bei Nicht-Treffer per längenbegrenzter Levenshtein-Edit-Distance (eigenständige Implementierung, nicht `WordTouchAligner`) Kandidaten ranken; unbekannte Wörter außerhalb der Edit-Distance-Grenze werden als `unspecified()` statt als Tippfehler gewertet (keine Fehlalarm-Unterstreichung bei z. B. Eigennamen).
- [x] `LatinLanguageProvider.suggest()` real implementiert: Prefix-Treffer (Wortvervollständigung) zählen als Distanz 0, echte Tippfehler-Kandidaten nach Edit-Distance + Häufigkeit sortiert, Groß-/Kleinschreibung des Vorschlags an die Eingabe angeglichen (`applyCasing`). Top-Kandidat ist nur `isEligibleForAutoCommit`, wenn das getippte Wort selbst kein gültiges Wörterbuchwort ist.
- [ ] Optional (spätere Ausbaustufe, nicht Teil des ersten Wurfs): Tastatur-Nachbarschaft als Gewicht einbeziehen (ein Tippfehler zur Nachbartaste wird wahrscheinlicher gerankt) — Synergie mit der Touch-Korrektur aus Phase 1 prüfen, aber als getrennte, spätere Optimierung behandeln.
- [ ] Performance mit echtem 30k-Wörter-Dictionary auf Zielgerät prüfen (aktuell voller Dictionary-Scan pro Tastendruck mit Early-Exit in der Levenshtein-Berechnung) — bei Bedarf auf Trie/Präfix-Index umstellen.

### 2.3 — Auto-Commit / Ersetzung im Editor (erledigt 2026-12-15, ungebaut/ungetestet)
- [x] `ImeController.emitCompletion()` reaktiviert: der alte, komplett auskommentierte Code (bezog sich auf eine Vor-k3lp-API: `phantomSpace`, `finalizeComposingText`, `activeContent` — existieren im jetzigen `K3InputMethod`/`K3Editor`-Modell nicht mehr) wurde ersetzt durch eine Implementierung über `state.content.composition` (aktuelle Wortregion, von der bereits vorhandenen `evaluateCompositionOf()`-Logik gepflegt) + `ImeEditor.replaceText()`, nach demselben manuellen `state`-Mirroring-Muster wie das bestehende `emitForwardDelete()`. Ohne aktuelle Wortregion wird der Vorschlagstext stattdessen nach dem Cursor eingefügt (laut Doc-Kommentar auf `SuggestionCandidate.text` so vorgesehen). `emitCandidate()` ruft jetzt auch `notifySuggestionAccepted()` auf (vorher auskommentiert).
- [x] `NlpManager.getAutoCommitCandidate()` ist jetzt verdrahtet: `ImeController.emitText()` erkennt Wortgrenz-Zeichen (Leerzeichen oder ein einzelnes Satzzeichen aus der aktiven `PunctuationRule`) und ersetzt vor dem Commit des Trennzeichens das aktuell komponierte Wort durch den Top-Kandidaten, falls `isEligibleForAutoCommit`. `NlpManager.suggest()` wird neu bei jedem Tastendruck mit dem aktuellen `state.content` aufgerufen, damit überhaupt laufend Kandidaten entstehen (vorher hatte das normale Antippen nie `suggest()` aufgerufen — nur Glide-Typing/Emoji/Zwischenablage fütterten die Kandidatenliste).
- [x] Rückgängig-Mechanik: `ImeController` merkt sich nach einer Auto-Korrektur Original-/Korrekturtext + Cursorposition (`lastAutoCommit`, einmalig verwendet). Ein direkt folgender Backspace an exakt dieser Position stellt das Originalwort wieder her (inkl. Entfernen des automatisch mitgetippten Trennzeichens) statt nur ein Zeichen zu löschen. Jede andere Aktion (Cursor bewegt sich woanders hin) macht den Eintrag durch den Positionsabgleich automatisch wertlos, ohne dass jede einzelne `emitDescriptor`-Aktion ihn explizit invalidieren muss.
- [ ] Zusammenspiel mit Phase-1-Backspace-Regel (Touch-Korrektur-Training) beachten, sobald Phase 1 tatsächlich Code ist — aktuell gibt es dafür noch keinen Integrationspunkt, da `KeyOffsetStore`/`WordTouchAligner` weiterhin nur als Konzept vorliegen.
- **Bekannte Lücken/Einschränkungen (nicht weiter vertieft, da außerhalb des 2.3-Umfangs oder architekturell vorgegeben):**
  - Gate ist aktuell die allgemeine `prefs.suggestion.enabled`-Einstellung, keine eigene Autocorrect-Preference — folgt in 2.5.
  - `NlpManager.suggest()` läuft asynchron (Coroutine); bei sehr schnellem Tippen kann der Kandidat für das letzte Zeichen vor dem Trennzeichen theoretisch noch nicht fertig berechnet sein, wenn das Trennzeichen committet wird (gleiches Nebenläufigkeits-Design wie der Rest von `NlpManager`, nicht neu eingeführt).
  - Physische Tastatur: `ImeController.onHardwareKeyDown()` hat weiterhin nur ein `TODO` für `KEYCODE_SPACE` und fängt Leertaste/Satzzeichen nicht ab — Auto-Commit greift bisher nur über den virtuellen/Touch-Tastatur-Pfad (`PointerTracker` → `emit()` → `emitText()`).
  - **Nicht gebaut/getestet** (Projektregel: Gradle nur auf Anweisung). Die verwendeten `K3Content`/`K3TextRange`-Felder (`composition`, `.start`/`.end`, `K3TextRange(pos)`-Konstruktor, `.asRange()`) sind durch bereits vorhandene Verwendungsstellen im Code belegt (`ImeController.evaluateCompositionOf`, `EmojiSearchLayout.kt`, `emitForwardDelete()`), `org.k3lp:k3lp-core` selbst liegt aber nur als Remote-SNAPSHOT vor (kein lokales Jar/Decompile verfügbar) — vor dem ersten Build daher besonders prüfen, ob sich die Autokorrektur-Ersetzung und das Rückgängig-Machen im echten Editor wie erwartet verhalten.

### 2.4 — Sprachumschaltung
- [ ] Automatische Auswahl des Dictionaries nach aktivem Tastatur-Layout (de/en), kein manueller Schalter nötig, da FlorisBoard Layout-Wechsel bereits kennt — Andockpunkt dafür im Subtype-/Layout-Handling finden.

### 2.5 — Einstellungen/UI (erledigt 2026-12-15, ungebaut/ungetestet)
- [x] Eigene Autocorrect-Preference `prefs.correction.autoCorrectEnabled` (Key `correction__auto_correct_enabled`, Default **an**) in `AppPrefs.kt` ergänzt — unabhängig von `prefs.suggestion.enabled` (der generellen Vorschlagsleisten-Einstellung). `ImeController.applyAutoCorrection()` prüft jetzt beide: `suggestion.enabled` (damit überhaupt Kandidaten entstehen) UND `correction.autoCorrectEnabled` (ob der Top-Kandidat automatisch ersetzt werden darf).
- [x] Neuer Schalter in `TypingScreen.kt` unter „Corrections" (erster Eintrag, vor Auto-Space/Double-Space), deaktiviert (`enabledIf`) solange `prefs.suggestion.enabled` aus ist. Strings `pref__correction__auto_correct_enabled__label`/`__summary` in `strings.xml` ergänzt.
- [x] Hinweistext „Suggestions... are not available in this release" (`FlorisErrorCard`, unbenutzter Import entfernt) aus `TypingScreen.kt` entfernt, da die Funktion jetzt (ungebaut/ungetestet) implementiert ist.

## Phase 3 — Rebranding DriftLock / Letheapp.de (Teil des aktuellen Auftrags, 2026-12-15)

Siehe CLAUDE.md „Branding / Attribution" für die verbindlichen Vorgaben. Reihenfolge: leichte String-Änderungen können parallel zu Phase 2 laufen (geringes Risiko), Package-ID/Signing erst nach Abstimmung.

- [x] App-Anzeigename in Strings-Ressourcen auf „DriftLock" gesetzt (erledigt 2026-12-15): alle verbliebenen „FlorisBoard"-Vorkommen in `values/strings.xml` sowie allen `values-*/strings.xml`-Lokalisierungen (Markenname, nicht übersetzt) und `drawable/inline_autofill_chip_bg.xml` ersetzt — außer der neuen Pflicht-Attribution (siehe unten) und dem unveränderten Apache-2.0-Copyright-Header in den Originaldateien.
- [x] About-Screen ergänzt (erledigt 2026-12-15, ungebaut/ungetestet): zwei neue Preference-Einträge ganz oben in `AboutScreen.kt` — „Developer: Dennis Bassy (TheStealth) · letheapp.de" und „Based on FlorisBoard: DriftLock is an independent fork of the open-source FlorisBoard project by the FlorisBoard Contributors, licensed under Apache 2.0" (Strings `about__developer__*`/`about__based_on__*` in `strings.xml`).
- [x] Harte Links auf `letheapp.de`/neues Repo umgestellt (erledigt 2026-12-15, `strings_dont_translate.xml`): `florisboard__repo_url`/`__issue_tracker_url`/`__changelog_url`/`__commit_by_hash_url` zeigen jetzt auf `https://github.com/thestealth131205/Driftlock`, `florisboard__privacy_policy_url` auf `https://letheapp.de/legal/privacy/`. **Achtung:** diese Privacy-Policy-Seite existiert unter `letheapp.de` vermutlich noch nicht — muss vor Veröffentlichung angelegt werden, sonst zeigt der Link ins Leere.
- [x] Lizenztext/Copyright-Header der Originaldateien NICHT entfernt — `app/build.gradle.kts`-Header „Copyright (C) 2022-2026 The FlorisBoard Contributors" bleibt unverändert, wie lizenzrechtlich geboten.
- [x] URI-Scheme `ui://florisboard/...` → `ui://driftlock/...` und MIME-Type `application/vnd.florisboard.extension+zip` → `application/vnd.driftlock.extension+zip` umbenannt — betroffen: `AndroidManifest.xml` (Deep-Link-Host, Import-Intent-Filter), `FlorisRef.kt` (`SCHEME_FLORIS`), `Routes.kt` (`navDeepLink`-`basePath`), `FileRegistry.kt` (`mediaType`), `ClipboardMediaProvider.kt` (Cursor-MIME-Types `vnd.florisboard.image_clip_table`/`video_clip_table` → `vnd.driftlock.*`). Rein interne Identifier ohne externe Konsumenten (keine bestehenden `.florisboard.extension`-Dateien im Umlauf, die geprüft werden müssten), daher risikoarm.
- [ ] Alte CI-Workflow-Datei `android.yml` auf „DriftLock CI" umbenannt + Artifact-Name auf `driftlock-debug.apk` (erledigt 2026-12-15) — baut weiterhin `assembleDebug` bei jedem Push auf `main`, unabhängig vom signierten `release.yml`-Workflow (der nur bei Tags `v*` läuft).
- [x] `applicationId`/Package-Name auf `de.letheapp.driftlock` umgestellt (2026-12-15, auf explizite Anweisung): Kotlin-Quellordner (`main`/`test`/`androidTest`) von `dev/patrickgold/florisboard` nach `de/letheapp/driftlock` verschoben, alle Package-Deklarationen/Imports, `app/build.gradle.kts` (`namespace`/`applicationId`), `AndroidManifest.xml`, `res/xml/method.xml`, `res/xml/spellchecker.xml`, `baseline-prof.txt`, Fastlane/Obtainium-Metadaten (`fastlane/obtainium/*.json`) und `utils/generate_spellcheck_config.py` angepasst. **Noch offen:** mit Gradle bauen/testen (noch nicht gemacht, siehe Arbeitsregeln — nur auf Anweisung), und beachten dass bestehende Installationen unter der alten ID (`dev.patrickgold.florisboard`) nicht automatisch aktualisiert werden, sondern als Neuinstallation behandelt werden (andere Package-ID = anderes App-Paket aus Android-Sicht).
- [x] Release-Signing + GitHub-Actions-Release-Workflow eingerichtet (2026-12-15, auf explizite Anweisung): Neuer Keystore `secrets/driftlock-release.jks` lokal generiert (Alias `driftlock`, RSA 4096, gültig 10000 Tage), Passwörter/Keystore liegen **nur lokal** unter `secrets/` (per `.gitignore` `/secrets/` vom Commit/Push ausgeschlossen, Doku in `secrets/release-keystore-secrets.md`). Als GitHub-Secrets im Repo `thestealth131205/Driftlock` hinterlegt: `RELEASE_KEYSTORE` (Base64), `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. `app/build.gradle.kts` liest diese über Umgebungsvariablen (`RELEASE_KEYSTORE_PATH` + die drei Passwort/Alias-Werte) für die `release`-SigningConfig — lokale Builds ohne diese Env-Vars bleiben unsigniert wie bisher (kein Bruch für bestehende Entwicklung). Neuer Workflow `.github/workflows/release.yml`: läuft bei Push eines Tags `v*` (oder manuell per `workflow_dispatch`), baut `assembleRelease` mit den Secrets, lädt die APK als Artifact hoch und veröffentlicht sie bei Erfolg automatisch als GitHub Release (`softprops/action-gh-release`). **Wichtig:** Keystore ist einmalig und nicht reversibel — geht `secrets/driftlock-release.jks` verloren, kann die App nie wieder mit derselben Signatur aktualisiert werden. Noch nicht getestet (noch kein Tag gepusht, wie vorgeschrieben nur auf Anweisung).

## Phase 4 — Leertaste als Cursor-Scrubber statt Sprachwechsel (neu beauftragt, 2026-12-15)

Bisher: Wischen auf der Leertaste wechselt die Tastatursprache (vermutlich in `TextKeyboardLayout.kt`/Gesten-Handling der Spacebar, noch zu verifizieren). Das soll ersetzt werden durch eine Cursor-Steuerung nach dem Vorbild von Gboard/iOS: Leertaste gedrückt halten, dann durch seitliches Ziehen den Cursor im Text bewegen.

**Erledigt (2026-12-15):** Long-Press+Drag-Cursor-Scrubbing in `ime/keyboard3/interaction/PointerTracker.kt` umgesetzt (dem aktiven Touch-Pfad, nicht dem toten `TextKeyboardLayout.kt`). Erkennung der Leertaste über `TouchKey.isSuitableForSpaceBarDisplayOverride` (bereits bestehendes Flag, unabhängig vom aktuell angezeigten Label wie Sprachname). Ablauf: Herunterdrücken startet einen Long-Press-Timer (`InteractionTimingOptions.getLongPressTimeout`, für die Leertaste bereits mit ×2.5 vordefiniert) über eine neue `TrackedSpaceScrub`-Zustandsstruktur, analog zu `TrackedPointer.Peek`/`Output`. Löst der Timer aus, bevor losgelassen wird, startet ein Tick-Job, der laufend die horizontale Distanz zum Erstberührungspunkt (`dx`) gegen eine Totzone (20dp) und eine Maximaldistanz (160dp) normiert und daraus eine Geschwindigkeit zwischen 2 und 20 Zeichen/Sekunde ableitet (linear interpoliert) — je weiter man zieht, desto kürzer das Delay zwischen den einzelnen `ArrowLeft`/`ArrowRight`-Emits (Wiederverwendung der bestehenden `ImeActions.ArrowLeft/Right`-Pfade, keine neue Editor-Schnittstelle nötig). Wird vor Ablauf des Long-Press-Timers losgelassen (reiner Tap, keine Scrub-Aktivierung), wird ganz normal ein Leerzeichen eingefügt. Noch offen/bewusst ausgelassen: kein visuelles Feedback (Cursor-Symbol/Hervorhebung) während der Geste, Geschwindigkeitskurve nach Gefühl gewählt statt nutzergetestet, Sprachwechsel-Ersatz noch nicht angegangen (siehe unten) — noch nicht gebaut/getestet, wie vorgeschrieben nur auf Anweisung.

- [ ] Visuelles Feedback während der Geste klären (z. B. Spacebar hervorheben/Cursor-Symbol anzeigen, wie bei Gboard) — UX-Detail, mit Nutzer abstimmen.
- [ ] Geschwindigkeits-/Beschleunigungskurve ggf. nachjustieren (aktuell 2–20 Zeichen/s linear zwischen 20dp und 160dp Ziehdistanz) — durch Ausprobieren tunen.
- [ ] Alternative für den Sprachwechsel vorsehen, falls dieser nicht ersatzlos wegfallen soll (z. B. eigene Taste/Swipe-Geste an anderer Stelle) — mit Nutzer klären, ob Sprachwechsel komplett entfällt oder nur verlagert wird. Aktuell bleibt die Fn-Taste (`FnKeyArrangement.kt`) der einzige Weg in `keyboard3`.

## Phase 5 — Übersetzen-Funktion (neu beauftragt, 2026-12-15, Vorbild: Screenshot einer mobilen Tastatur mit Übersetzen-Leiste)

Vorbild aus dem vom Nutzer gezeigten Screenshot: eine Übersetzen-Symbolleiste oberhalb der Tastatur mit Sprachauswahl (links: Quellsprache/"Sprache erkennen", rechts: Zielsprache, Tausch-Button dazwischen) und einem eigenen Eingabefeld "Zum Übersetzen hier tippen" — ähnlich der Gboard-Übersetzen-Funktion.

- [ ] Übersetzungs-Backend klären: On-Device-Modell (z. B. ML Kit Translate, offline, kein API-Key nötig) vs. externer Übersetzungsdienst (z. B. DeepL/Google-Translate-API, braucht API-Key + Netzwerk + Kosten/Datenschutz-Abwägung) — Empfehlung: On-Device bevorzugen, da eine Tastatur-App ohnehin schon datenschutzkritisch ist (sieht jede Eingabe) und ein Cloud-Dienst für Übersetzungstext zusätzliche Datenschutzfragen aufwirft.
- [ ] UI-Einstiegspunkt finden/festlegen: vermutlich ein neuer Eintrag in der Smartbar/Quick-Actions-Leiste (`ime/text/gestures` bzw. `ime/smartbar`-Verzeichnis, siehe bestehende Quick-Actions wie Zwischenablage/Emoji) der die Tastatur in den Übersetzen-Modus umschaltet.
- [ ] Übersetzen-Modus-Layout bauen: eigene Leiste oberhalb der normalen Tastatur mit Quellsprache/Zielsprache-Auswahl + Tausch-Button + Eingabefeld, analog zum Screenshot.
- [ ] Verhalten festlegen: Tippt man in das Übersetzen-Eingabefeld, wird in Echtzeit oder nach Bestätigung übersetzt — übersetztes Ergebnis dann entweder direkt in den Ziel-Editor einfügbar (Tippen auf Ergebnis) oder ersetzt den Originaltext.
- [ ] Sprachauswahl-Liste: welche Sprachen unterstützt werden sollen (mindestens Deutsch/Englisch passend zur Autokorrektur, ggf. mehr falls das gewählte Übersetzungs-Backend mehr abdeckt).
- [ ] Mit Nutzer klären: Soll die Übersetzen-Funktion nur für DE↔EN gelten (Konsistenz mit Autokorrektur-Scope) oder generell mehrsprachig sein?

## Phase 6 — Subtype-Verwaltung fertigstellen (gefunden 2026-12-15, Nutzer-Report: "Stil hinzufügen" zeigt leeren Screen)

**Root Cause:** `SubtypeEditorScreen.kt:22` ist bereits im Original-FlorisBoard-Upstream ein leerer Stub (`@Composable fun SubtypeEditorScreen(id: Long?) {} // TODO needs a full rewrite`), die eigentliche UI (Sprachauswahl, Layout-Dropdowns, Speichern/Abbrechen) steht darunter auskommentiert (Zeilen 24–481) — unfertiger Umbau von Upstream selbst, nie abgeschlossen (API-Migration `KeyboardManager`/`SubtypeManager`). Aus demselben Grund ist auch die Subtype-**Liste** in `LocalizationScreen.kt:117–149` auskommentiert, zeigt daher nie etwas an. Betrifft nicht unser Rebranding — reiner Upstream-Zustand.

- [ ] `SubtypeEditorScreen.kt` neu bauen gegen die aktuellen `KeyboardManager`/`SubtypeManager`-APIs: Sprachauswahl, Layout-Auswahl (Dropdowns), Speichern legt einen echten, persistierten Subtype an (`AppPrefs` → `localization__subtypes`).
- [ ] `LocalizationScreen.kt`-Liste reaktivieren/neu bauen, damit vorhandene Subtypes angezeigt und bearbeitet/gelöscht werden können.
- [ ] Nach Fertigstellung verifizieren: neuer Subtype landet in `localization__subtypes`, Autokorrektur-Dictionary (2.1) lädt passend zur dort gewählten Sprache.

## Phase 7 — Setup-Assistent legt automatisch einen Default-Subtype an (erledigt 2026-12-15, ungebaut/ungetestet)

Bisher: `SetupScreen.kt` fragt nie nach der Tastatursprache; `localization__subtypes` startet leer (`"[]"`), daher nutzt die App nur einen nicht gespeicherten Fallback (`Subtype.DEFAULT` = en-US) und zeigt die Warnung „English/QWERTY wird benutzt".

- [x] `SetupScreen.kt`, Schritt „FinishUp" (`onPrimary`): prüft jetzt `subtypeManager.subtypes.isEmpty()`, bevor zu `Routes.Settings.Home` navigiert wird.
- [x] Falls leer: Systemsprache über `FlorisLocale.default().language` ermittelt — bei `"de"` wird `FlorisLocale.from("de", "DE")` als `primaryLocale` verwendet, sonst Fallback `FlorisLocale.from("en", "US")` (heutiges Verhalten bleibt Rückfalloption, aber jetzt tatsächlich über `subtypeManager.addSubtype()` persistiert statt nur In-Memory-Fallback über `Subtype.DEFAULT`).
- [x] Nutzt denselben Mechanismus wie ein späterer manueller „Stil hinzufügen"-Flow: `SubtypeManager.addSubtype(Subtype(...))` (vergibt selbst eine neue `id`, prüft Duplikate, persistiert in `AppPrefs.localization.subtypes`).
- [ ] Nicht abgedeckt (bewusst außerhalb des Umfangs): nur `de`/`en` werden unterschieden, keine Regions-/Layout-Varianten (z. B. `en-UK` vs. `en-US`) anhand der Systemsprache ausgewählt — reicht für den Autokorrektur-Scope (DE/EN), deckt sich aber nicht mit allen `subtypePresets` aus `extension.json`. Betrifft nur den automatischen Erststart-Fall; manuelles Hinzufügen weiterer/genauerer Subtypes bleibt erst nach Phase 6 möglich.
- [ ] Noch zu verifizieren (nach Build): dass die gelbe Warnung „English/QWERTY wird benutzt" beim Erststart nicht mehr erscheint, wenn die Systemsprache de oder en ist, und dass die Autokorrektur-Dictionaries (2.1) korrekt zum neu angelegten Subtype passen.

## Offene Fragen an den Nutzer
- Wörterbuch-Quelle für DE/EN: bestehende offene Frequenzlisten nutzen oder eigene Listen liefern?
- Auto-Commit: klassische automatische Ersetzung bei Leertaste/Satzzeichen (mit Undo-Möglichkeit), oder zunächst nur Vorschlagsleiste zum Antippen?
- Persistenz der gelernten Touch-Offsets: dauerhaft oder nur pro Sitzung?
- Soll die Touch-Korrektur standardmäßig an oder aus sein, und Autocorrect ebenso?
- Welche Inhalte sollen unter `letheapp.de` für DriftLock konkret verlinkt werden (Datenschutz, Support, Landingpage)?
- Soll es einen Chatbot-Dropdown-Eintrag unter `/var/www/chatbot` für DriftLock geben (eigene History, wie bei den anderen Projekten)?
- Gilt die Touch-Korrektur nur für Tap-Eingabe oder auch für Glide-Typing?
- Soll der Sprachwechsel (bisher Spacebar-Wisch) nach Einführung des Cursor-Scrubbers komplett entfallen oder an anderer Stelle neu angeboten werden (Phase 4)?
- Konkrete Geschwindigkeits-/Beschleunigungskurve für das Cursor-Scrubbing: gibt es eine Wunschvorgabe, oder durch Ausprobieren/Tuning festlegen (Phase 4)?
- Übersetzungs-Backend (Phase 5): On-Device (z. B. ML Kit, offline, datenschutzfreundlicher) oder Cloud-Dienst (mehr Sprachen/Qualität, aber API-Key + Datenschutz-Abwägung)?
- Übersetzen-Funktion (Phase 5): nur DE↔EN oder von Anfang an mehrsprachig?
