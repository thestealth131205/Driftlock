# memory.md — DriftLock

## Herkunft
- Repo: `https://github.com/thestealth131205/Driftlock.git`, eigener Fork von FlorisBoard (Keyboard, `de.letheapp.driftlock`), Stand beim Klonen (2026-12-15): Commit `d92cf488` ("Merge pull request #3384 from florisboard/fix/multiline-web-editor-state-quirks").
- Lokal angelegt unter `/opt/DriftLock` am 2026-12-15, auf Anweisung des Nutzers.

## Projektidee, in eigenen Worten
Der Nutzer will eine **adaptive, pro-Nutzer lernende Touch-Korrektur** für die Tastatur bauen: Jeder Mensch tippt leicht systematisch daneben (z. B. immer 2px zu weit links-oben bei "A"). Statt das als Rauschen zu ignorieren, soll die Tastatur das pro Taste lernen und die *Erkennungszone* (nicht das sichtbare Layout) entsprechend verschieben. Das ist konzeptionell ähnlich zu dem, was Gboard/SwiftKey intern tun, hier aber als eigenständige, einsehbare Implementierung für eine quelloffene Tastatur.

Der Nutzer hat dafür bereits fertigen, funktionsfähig wirkenden Kotlin-Beispielcode geliefert (drei Klassen: `KeyOffsetStore`, `WordTouchAligner`, `DynamicKeyResolver`) — das ist **Konzeptcode**, der zeigt, wie es funktionieren soll, aber noch nicht an die echten FlorisBoard-internen Typen angepasst ist. Siehe CLAUDE.md für die Detailbeschreibung der drei Bausteine.

## Wichtige Design-Entscheidungen aus dem Beispielcode (nicht selbst erfunden, vom Nutzer vorgegeben)
- **Median statt Mittelwert** für die Offset-Berechnung — explizit vom Nutzer im Kommentar begründet: robuster gegen Ausreißer.
- **MAD-basierte Streuungsprüfung** vor der Offset-Übernahme — verhindert, dass ein paar chaotische Touches (z. B. Autokorrektur-Fehlgriffe) den gelernten Offset kaputt machen.
- **Clamping auf 30% des Tastenradius** — harte Sicherheitsgrenze, damit die Korrektur nie so stark wird, dass eine Taste "unsichtbar" an einer ganz anderen Stelle landet.
- **Levenshtein-Alignment statt Positions-1:1** beim Wort-Abgleich — wichtig, weil beim Tippen ständig Zeichen fehlen/doppelt sind; ohne das würde ein einziger Ausrutscher die gesamte Trainingszuordnung für den Rest des Wortes verschieben.

## Praxis-Hinweise vom Nutzer (2026-12-15, zusätzlich zum Beispielcode)
- **Case-Normalisierung:** Offsets für Buchstaben in `KeyOffsetStore` auf `lowercaseChar()` ablegen, damit „e" und „E" denselben Lernverlauf teilen — außer es soll bewusst zwischen Groß-/Kleinschreibung getrennt werden (dann wäre das eine explizite spätere Design-Entscheidung, kein Versehen).
- **Sicherheit vor Fehllernen:** Wird ein getipptes Wort nicht aktiv über die Vorschlagsleiste bestätigt, sondern per Backspace wieder gelöscht, muss der Touch-Puffer dieses Worts verworfen werden, statt ihn als Trainings-Treffer in `WordTouchAligner`/`KeyOffsetStore` einfließen zu lassen — sonst lernt die Korrektur aus Tipp-Fehlern, die der Nutzer selbst korrigiert hat.
- **Layout-Wechsel:** Für Querformat/Hochformat und für die Zahlen-/Sonderzeichen-Ebene jeweils eine **eigene** `KeyOffsetStore`-Instanz pro Layout-Zustand führen — ein gemeinsamer Store würde falsche Offsets zwischen inkompatiblen Tastenlayouts vermischen (andere Tastengrößen/-positionen).

## Noch nicht erledigt / Stand der Dinge
- Es wurde noch **kein** Code geschrieben oder geändert — nur Repo-Klon + Doku (CLAUDE.md, memory.md, TODO.md).
- Die genaue Andockstelle in FlorisBoards Touch-Handling (`TextKeyboardLayout.kt`) ist noch nicht gelesen/verstanden worden, nur die Datei lokalisiert.
- Kein Chatbot-Dropdown-Eintrag für DriftLock in `/var/www/chatbot` ist bislang verlangt worden (anders als bei anderen `/opt/*`-Projekten wie PassVault Next oder Lethe Browser) — falls der Nutzer das will, analog zu den anderen Projekten in `index.php` + `includes/history_lib.php` eintragen (braucht `sudo`, gehört `www-data`).

## Auftrag 2026-12-15: Autokorrektur DE/EN + Rebranding
Nutzer hat beauftragt, Autokorrektur für Deutsch und Englisch umzusetzen (Details/Plan siehe TODO.md Phase 2) UND im selben Zug das Rebranding mit aufzunehmen: App-Name überall „DriftLock", Domain `letheapp.de`, Entwickler „Dennis Bassy alias TheStealth", mit expliziter Attribution „basiert auf FlorisBoard" (siehe CLAUDE.md „Branding / Attribution"). Noch nicht umgesetzt — nur Plan steht, Code-Änderungen stehen aus und sind nicht ohne weitere Anweisung zu bauen/deployen.

## Bezug zu anderen Projekten dieses Nutzers
Kein funktionaler Bezug zu Lethe, Healthy, PassVault Next oder Lethe Browser — eigenständiges Projekt. Arbeitsweise (nicht bauen ohne Anweisung, Deutsch antworten, committen nur auf Anweisung) folgt aber demselben Muster wie bei allen anderen `/opt/*`-Projekten dieses Nutzers.
