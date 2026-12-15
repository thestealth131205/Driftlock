# CLAUDE.md — DriftLock

## Branding / Attribution (verbindlich, ab 2026-12-15)

- **App-Name überall:** „DriftLock" (nicht mehr „FlorisBoard") — Anzeigename, Strings, About-Screen, Paketbeschreibungen.
- **Domain:** `letheapp.de` — überall dort einsetzen, wo FlorisBoard bisher auf eigene Domains/Repos/Datenschutz-/Support-Links verweist (z. B. `florisboard.org`, GitHub-Pages-Links, Privacy-Policy-URLs in Settings/About).
- **Entwickler/Herausgeber:** Dennis Bassy, alias **TheStealth** — als Entwickler/Autor in About-Screen, `build.gradle`-Metadaten (falls dort Autor/Vendor steht) und ggf. Impressum/Lizenzseite eintragen.
- **Basis-Attribution (Pflicht, nicht entfernen):** DriftLock **basiert auf FlorisBoard** (Open Source, Apache-2.0-Lizenz o.ä. — Lizenzbedingungen prüfen, bevor Original-Copyright-Hinweise entfernt werden). Der Hinweis „basiert auf FlorisBoard von patrickgold/florisboard-Team" muss im About-/Lizenz-Screen sichtbar bleiben — lizenzrechtlich vermutlich ohnehin verpflichtend, zusätzlich fairerweise gewünscht.
- Reihenfolge: Leichte Branding-Strings (App-Name, About-Text, Domain-Links) können früh und risikoarm umgesetzt werden. Tiefergehende Änderungen wie Signing und Store-Listing sind invasiver und werden separat mit dem Nutzer abgestimmt, bevor sie angefasst werden.
- **Erledigt (2026-12-15):** Package-ID/`applicationId` wurde von `dev.patrickgold.florisboard` auf **`de.letheapp.driftlock`** umgestellt (Quellordner verschoben, `namespace`/`applicationId` in `app/build.gradle.kts`, Manifest, Baseline-Profile, Fastlane/Obtainium-Metadaten, Spellchecker-Konfig angepasst). Noch nicht gebaut/getestet — vor dem ersten echten Gradle-Build sollte geprüft werden, ob Signing-Konfig oder bestehende Installationen (App-Update-Pfad, da sich die Package-ID änderte — Nutzer müssen die App neu installieren statt zu updaten) davon betroffen sind.

## Was ist das

**DriftLock** ist ein eigener Fork von **FlorisBoard** (Open-Source-Android-Tastatur, Kotlin + Jetpack Compose, `de.letheapp.driftlock`), geklont von `https://github.com/thestealth131205/Driftlock.git`.

Das Ziel ist **keine** komplette Neu-Tastatur, sondern ein gezielter Umbau: eine **adaptive Touch-Korrektur**, die lernt, wohin ein Nutzer *tatsächlich* tippt (vs. wo die Taste *visuell* gezeichnet ist), und die Tastenerkennung entsprechend pro Nutzer nachjustiert — ohne das Layout selbst zu verschieben.

## Kernidee (vom Nutzer als Beispielcode vorgegeben)

Drei Bausteine, noch nicht in den Code integriert, liegen als Konzept vor:

1. **`KeyOffsetStore`** — sammelt pro Zielzeichen (`Char`) eine Historie von Touch-Abweichungen (`OffsetVector = dx/dy` zwischen tatsächlichem Touch-Punkt und visuellem Tastenzentrum). Ab `minSamples` (Default 5) wird ein **Median** (robuster gegen Ausreißer als Mittelwert) über die letzten `maxHistory` (Default 25) Samples berechnet. Streut die Abweichung zu stark (MAD > 85% des Tastenradius), wird der Ausschlag gedämpft (×0.35) statt verworfen. Der aktive Offset wird zusätzlich auf `maxOffsetFraction` (30%) des Tastenradius geklemmt, damit keine Taste "wegwandert".

2. **`WordTouchAligner`** — ordnet eine Folge von `TouchSample`s (Rohtouches während der Worteingabe) nachträglich dem tatsächlich vom Nutzer gewählten Wort zu, auch wenn die Anzahl der Touches nicht mit der Wortlänge übereinstimmt (z. B. ausgelassener oder doppelter Buchstabe). Löst das über eine **Levenshtein-Edit-Distance-DP-Tabelle** + Backtracking, das nur echte 1:1-Zuordnungen (Match/Substitution) als Trainingspaare zurückgibt — Insertions/Deletions fließen nicht ins Training ein.

3. **`DynamicKeyResolver`** — ersetzt die starre Rechteck-/Hitbox-Zuordnung durch eine **normalisierte Distanzsuche** über alle Tasten: für einen Touch-Punkt `(x,y)` wird die Taste gewählt, deren *verschobenes* Zentrum (`visualCenter + offsetStore.getOffset(char)`) die kleinste normalisierte quadrierte Distanz hat (`((x-cx)/radiusX)² + ((y-cy)/radiusY)²`). Dadurch verschieben sich Tastengrenzen weich mit, es gibt keine Lücken oder Überlappungen wie bei festen Rechtecken.

**Zusammenspiel:** Der Nutzer tippt → `DynamicKeyResolver` bestimmt laufend die wahrscheinlichste Taste pro Touch (nutzt dabei die *aktuellen* Offsets) → nach Wortabschluss liefert `WordTouchAligner` die "Wahrheit" (welcher Touch gehörte zu welchem Zielzeichen, basierend auf dem vom Nutzer bestätigten/gewählten Wort) → diese Zuordnung füttert `KeyOffsetStore.recordSample()` → die Offsets verbessern sich schrittweise, die nächste Erkennung wird treffsicherer.

## Wo das in FlorisBoard andockt (erste Einschätzung, noch nicht verifiziert im Detail)

- **Touch-/Key-Erkennung:** `app/src/main/kotlin/de/letheapp/driftlock/ime/text/keyboard/TextKeyboardLayout.kt` — hier sitzt aktuell vermutlich die bestehende (statische) Tastenerkennung, die durch/um `DynamicKeyResolver` ergänzt werden müsste.
- **Gesten:** `ime/text/gestures/SwipeGesture.kt` und `GlideTypingGesture.kt` — bestehende Gesten-Logik, die von der neuen Touch-Korrektur unterschieden werden muss (Korrektur ist pro-Tipp, nicht pro-Swipe).
- **Wortwahl/Vorschläge:** Die Stelle, an der ein vorgeschlagenes/korrigiertes Wort vom Nutzer final bestätigt wird (Tippen auf Vorschlag, Leerzeichen, Satzzeichen), ist der richtige Trigger-Punkt für `WordTouchAligner.align()` — muss noch lokalisiert werden.

Diese Zuordnung ist eine erste Vermutung aus der Verzeichnisstruktur, **keine verifizierte Analyse** — vor dem ersten echten Umbau muss der tatsächliche Touch-Handling-Pfad in `TextKeyboardLayout.kt` gelesen und verstanden werden.

## Arbeitsregeln (wie in den anderen `/opt/*`-Projekten)

- **Nicht bauen/deployen ohne explizite Anweisung.** Dieses Projekt hat (noch) kein CI/Deploy-Skript — Gradle-Builds sind wie bei allen Android-Projekten auf diesem Pi nur auf Anweisung auszuführen.
- Vor jeder Code-Änderung den tatsächlichen Upstream-Code lesen statt zu raten — FlorisBoard ist eine große, gewachsene Codebase, die Konzept-Snippets des Nutzers sind containerisiert/eigenständig und noch nicht an die echten FlorisBoard-Typen (`TextKeyboardLayout`, `Key`, `KeyboardManager` o.ä.) angepasst.
- Deutsch für alle nutzerseitigen Antworten (Projektvorgabe über alle `/opt/*`-Projekte hinweg).
- Committen/Pushen nur auf Anweisung, wie überall sonst.

## Offene Fragen (vor dem ersten Umbau zu klären)

1. Welche Klasse in FlorisBoard hält aktuell die Tastengeometrie (`KeyDefinition`-Äquivalent)? Gibt es schon ein Modell mit `visualCenterX/Y` + Radius, oder nur Rechtecke/Bounds?
2. Wo genau wird ein getipptes Wort "final" (vom Nutzer akzeptiert) — Leertaste, Satzzeichen, Tippen auf Vorschlagsleiste? Das ist der Trigger für `WordTouchAligner`.
3. Soll der Offset-Store pro Nutzer persistiert werden (DataStore/Room, wie in anderen Projekten dieses Nutzers üblich) oder nur In-Memory pro Sitzung?
4. Betrifft die Korrektur nur normale Tap-Eingabe, oder auch Glide-Typing (`GlideTypingGesture.kt`)? Vermutlich nur Tap, da Glide eine eigene Pfad-basierte Erkennung hat.

Siehe `memory.md` für Kontext-Notizen und `TODO.md` für die konkrete Schrittfolge.
