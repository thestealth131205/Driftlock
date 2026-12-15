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
- [ ] Attribution für hermitdave/FrequencyWords (MIT) im Lizenz-/About-Screen ergänzen (siehe Phase 3).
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

- [ ] App-Anzeigename in Strings-Ressourcen auf „DriftLock" setzen (falls noch Reste von „FlorisBoard" als Anzeigename vorhanden sind).
- [ ] About-/Lizenz-Screen ergänzen: „DriftLock von Dennis Bassy (TheStealth), basiert auf FlorisBoard" + Link auf `letheapp.de`.
- [ ] Alle harten Links/Strings auf florisboard.org bzw. Original-Repo/Support-URLs finden und auf `letheapp.de`-Pendants umstellen (Datenschutz, Support, ggf. Changelog-Link) — vorher prüfen, welche Seiten unter `letheapp.de` dafür überhaupt existieren/erstellt werden müssen.
- [ ] Lizenztext/Copyright-Header der Originaldateien NICHT entfernen (rechtlich vermutlich bindend) — nur ergänzen, nicht ersetzen.
- [x] `applicationId`/Package-Name auf `de.letheapp.driftlock` umgestellt (2026-12-15, auf explizite Anweisung): Kotlin-Quellordner (`main`/`test`/`androidTest`) von `dev/patrickgold/florisboard` nach `de/letheapp/driftlock` verschoben, alle Package-Deklarationen/Imports, `app/build.gradle.kts` (`namespace`/`applicationId`), `AndroidManifest.xml`, `res/xml/method.xml`, `res/xml/spellchecker.xml`, `baseline-prof.txt`, Fastlane/Obtainium-Metadaten (`fastlane/obtainium/*.json`) und `utils/generate_spellcheck_config.py` angepasst. **Noch offen:** mit Gradle bauen/testen (noch nicht gemacht, siehe Arbeitsregeln — nur auf Anweisung), und beachten dass bestehende Installationen unter der alten ID (`dev.patrickgold.florisboard`) nicht automatisch aktualisiert werden, sondern als Neuinstallation behandelt werden (andere Package-ID = anderes App-Paket aus Android-Sicht).
- [x] Release-Signing + GitHub-Actions-Release-Workflow eingerichtet (2026-12-15, auf explizite Anweisung): Neuer Keystore `secrets/driftlock-release.jks` lokal generiert (Alias `driftlock`, RSA 4096, gültig 10000 Tage), Passwörter/Keystore liegen **nur lokal** unter `secrets/` (per `.gitignore` `/secrets/` vom Commit/Push ausgeschlossen, Doku in `secrets/release-keystore-secrets.md`). Als GitHub-Secrets im Repo `thestealth131205/Driftlock` hinterlegt: `RELEASE_KEYSTORE` (Base64), `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. `app/build.gradle.kts` liest diese über Umgebungsvariablen (`RELEASE_KEYSTORE_PATH` + die drei Passwort/Alias-Werte) für die `release`-SigningConfig — lokale Builds ohne diese Env-Vars bleiben unsigniert wie bisher (kein Bruch für bestehende Entwicklung). Neuer Workflow `.github/workflows/release.yml`: läuft bei Push eines Tags `v*` (oder manuell per `workflow_dispatch`), baut `assembleRelease` mit den Secrets, lädt die APK als Artifact hoch und veröffentlicht sie bei Erfolg automatisch als GitHub Release (`softprops/action-gh-release`). **Wichtig:** Keystore ist einmalig und nicht reversibel — geht `secrets/driftlock-release.jks` verloren, kann die App nie wieder mit derselben Signatur aktualisiert werden. Noch nicht getestet (noch kein Tag gepusht, wie vorgeschrieben nur auf Anweisung).

## Phase 4 — Leertaste als Cursor-Scrubber statt Sprachwechsel (neu beauftragt, 2026-12-15)

Bisher: Wischen auf der Leertaste wechselt die Tastatursprache (vermutlich in `TextKeyboardLayout.kt`/Gesten-Handling der Spacebar, noch zu verifizieren). Das soll ersetzt werden durch eine Cursor-Steuerung nach dem Vorbild von Gboard/iOS: Leertaste gedrückt halten, dann durch seitliches Ziehen den Cursor im Text bewegen.

- [ ] Verifizieren, wo aktuell der Sprachwechsel per Spacebar-Wisch implementiert ist (vermutlich `TextKeyboardLayout.kt` oder ein eigener Spacebar-Gesture-Handler) — dieser Code wird abgelöst, nicht nur ergänzt.
- [ ] Long-Press-Erkennung auf der Leertaste einbauen: Start der Cursor-Scrubbing-Geste erst nach kurzem Halten (nicht bei normalem Tippen auf Leerzeichen auslösen).
- [ ] Horizontale Verschiebung relativ zum Erstberührungspunkt (`deltaX = aktuellerX - startX`) während des Haltens laufend auswerten, Richtung (links = Cursor zurück, rechts = Cursor vorwärts) daraus ableiten.
- [ ] Geschwindigkeits-/Beschleunigungskurve: je weiter man vom Startpunkt wegschiebt, desto schneller soll der Cursor wandern (nicht linear 1:1 Pixel-zu-Zeichen, sondern z. B. gestufte oder quadratische Zunahme der Schrittrate über die Zeit, abhängig von `|deltaX|`) — konkrete Kurve/Schwellenwerte mit Nutzer abstimmen oder durch Ausprobieren tunen.
- [ ] Cursor-Bewegung über den bestehenden Editor-Zugriff (`ImeEditor`/`K3Content`-Cursor-APIs, die auch für normale Cursor-Platzierung genutzt werden) umsetzen, nicht über eine neue eigene Editor-Schnittstelle.
- [ ] Visuelles Feedback während der Geste klären (z. B. Spacebar hervorheben/Cursor-Symbol anzeigen, wie bei Gboard) — UX-Detail, mit Nutzer abstimmen.
- [ ] Alternative für den Sprachwechsel vorsehen, falls dieser nicht ersatzlos wegfallen soll (z. B. eigene Taste/Swipe-Geste an anderer Stelle) — mit Nutzer klären, ob Sprachwechsel komplett entfällt oder nur verlagert wird.

## Phase 5 — Übersetzen-Funktion (neu beauftragt, 2026-12-15, Vorbild: Screenshot einer mobilen Tastatur mit Übersetzen-Leiste)

Vorbild aus dem vom Nutzer gezeigten Screenshot: eine Übersetzen-Symbolleiste oberhalb der Tastatur mit Sprachauswahl (links: Quellsprache/"Sprache erkennen", rechts: Zielsprache, Tausch-Button dazwischen) und einem eigenen Eingabefeld "Zum Übersetzen hier tippen" — ähnlich der Gboard-Übersetzen-Funktion.

- [ ] Übersetzungs-Backend klären: On-Device-Modell (z. B. ML Kit Translate, offline, kein API-Key nötig) vs. externer Übersetzungsdienst (z. B. DeepL/Google-Translate-API, braucht API-Key + Netzwerk + Kosten/Datenschutz-Abwägung) — Empfehlung: On-Device bevorzugen, da eine Tastatur-App ohnehin schon datenschutzkritisch ist (sieht jede Eingabe) und ein Cloud-Dienst für Übersetzungstext zusätzliche Datenschutzfragen aufwirft.
- [ ] UI-Einstiegspunkt finden/festlegen: vermutlich ein neuer Eintrag in der Smartbar/Quick-Actions-Leiste (`ime/text/gestures` bzw. `ime/smartbar`-Verzeichnis, siehe bestehende Quick-Actions wie Zwischenablage/Emoji) der die Tastatur in den Übersetzen-Modus umschaltet.
- [ ] Übersetzen-Modus-Layout bauen: eigene Leiste oberhalb der normalen Tastatur mit Quellsprache/Zielsprache-Auswahl + Tausch-Button + Eingabefeld, analog zum Screenshot.
- [ ] Verhalten festlegen: Tippt man in das Übersetzen-Eingabefeld, wird in Echtzeit oder nach Bestätigung übersetzt — übersetztes Ergebnis dann entweder direkt in den Ziel-Editor einfügbar (Tippen auf Ergebnis) oder ersetzt den Originaltext.
- [ ] Sprachauswahl-Liste: welche Sprachen unterstützt werden sollen (mindestens Deutsch/Englisch passend zur Autokorrektur, ggf. mehr falls das gewählte Übersetzungs-Backend mehr abdeckt).
- [ ] Mit Nutzer klären: Soll die Übersetzen-Funktion nur für DE↔EN gelten (Konsistenz mit Autokorrektur-Scope) oder generell mehrsprachig sein?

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
