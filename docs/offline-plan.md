# Offline-Modus (Fork Saarpit/kitshn)

Stand: 28.11.2026, Branch `feat/offline-rezepte`.

## Ausgangslage

- **Upstream schon offline-fähig:** Einkaufsliste (Room-Repository mit Warteschlange für
  Änderungen ohne Netz), Lebensmittel, Einheiten, Supermärkte (`repo/`, `db/`, `SyncableRepo`).
- **Fehlte:** Rezepte, Essensplan, Rezeptbücher, Startseite. Ohne Server blendete die App diese
  Reiter aus (`AppDestinations.offlineReady`).
- **Upstream geplant:** Rezepte als Repositories (aimok04/kitshn#390, #328, jonsch318 „in the middle
  of this“ seit April 2026, kein PR). Ein Nachbau davon würde mit dem späteren Upstream-Stand
  kollidieren.

## Ansatz

Nicht jede Ansicht umbauen, sondern **auf Anfrageebene** ansetzen:

1. **Antwort-Speicher** (`offline/OfflineRequests.kt`, `cachedGet`): Erfolgreiche GET-Antworten
   von Rezepten, Essensplan, Rezeptbüchern, Stichwörtern, Kochprotokoll, Benutzer- und
   Servereinstellungen werden gespeichert (`OfflineCachePolicy`). Ist der Server nicht
   erreichbar, kommt die Antwort aus dem Speicher. Bei bekanntem Offline-Zustand wird gar nicht
   erst gewartet. Einkaufsliste/Lebensmittel bleiben bei den Upstream-Repositories.
2. **Eigene Datenbank** `kitshn-offline-cache.db` (`OfflineCacheDatabase`), getrennt von
   `AppDatabase`: reiner Cache (destruktive Migration erlaubt), Upstream-Schema bleibt unberührt.
3. **Ausschneiden statt exakter Treffer** (`OfflineResponseSynthesizer`):
   - Essensplan-Ansichten fragen Fenster ab „heute“ ab → ein breiter Bereich (−14/+42 Tage) wird
     gespeichert, offline wird das angefragte Fenster daraus geschnitten.
   - Rezeptsuche offline über die gespeicherten Rezepte: Name, Beschreibung, Stichwörter
     (ohne Akzente: „creme“ findet „Crème“), Stichwortfilter (oder/und), Sortierung, Seiten.
     Unbekannte Filter (z. B. `rating=5`) liefern eine leere Liste statt falscher Daten.
4. **Hintergrund-Download** (`OfflinePrefetcher`): Solange online, höchstens alle 6 h: alle
   Rezepte (nur geänderte, per `updated_at`), Kochprotokoll-Vorschau, Titel- und Schrittbilder in
   Coils Bild-Cache, Essensplan-Bereich, Rezeptbücher mit Einträgen. Er stellt dieselben
   Anfragen wie die Ansichten, damit der Speicher trifft.
5. **Zurück online:** Die Sitzung prüft offline alle 15 s `/server-settings/current/`.
6. **Bedienung:** Einstellungen → Verhalten → „Rezepte offline verfügbar“ (Standard: an).
   Debug-Einstellungen → „Simulate offline“ zum Testen ohne Netzänderung am Gerät.
   Abmelden löscht den Offline-Speicher.

## Speicherbedarf (gemessen, 47 Rezepte)

| | |
|---|---|
| Rezeptdaten | 1,4 MB (≈ 31 KB/Rezept) |
| Titelbilder (Original) | 8,9 MB (≈ 188 KB/Bild) |
| zusammen | ≈ 10 MB, ≈ 0,2 MB pro Rezept |

Bilder liegen in Coils Disk-Cache (Grenze 2 % des Speichers, max. 250 MB). Verkleinern der Bilder
wurde erwogen und verworfen (10 MB unkritisch, deutlich mehr Code).

## Geprüft

- Unit-Tests `OfflineResponseSynthesizerTest` (Suche, Filter, Sortierung, Seiten, Essensplan-
  Fenster, Regeln, URL-Dekodierung).
- Xiaomi 11T, Tandoor 2.7.2: Download 47 Rezepte in 91 s; offline (simuliert) Bücher mit Bild und
  Essensplan sichtbar.
- Lokal gegen den echten Server (JVM, nur lesend, simuliert offline): Suche „nachtisch“ → 8,
  „crepes“ → Crêpes, Rezept 17 vollständig, Essensplan 20.–26.11. → 2 Einträge.
- 29.11.2026, kitshn+ (R8-Release, `assemblePlus`) auf dem Xiaomi: Start ohne Absturz, erster
  Download 48 Rezepte in gut 2 min (ein abgebrochener Lauf setzt beim nächsten fort). Offline
  (simuliert): Bücher, Buch KW48, Rezept mit Bild, Essensplan (deckt sich mit dem Server), Suche
  „nachtisch“ → 8. „App weitergeben“ öffnet das Teilen-Menü mit der APK.
- Wer offline schaltet, solange der erste Download noch läuft, sieht bei fehlenden Daten die übliche
  Fehlermeldung „Fehlerhafte Anfrage“.

## Offen / bewusst nicht gemacht

- Schreiben offline (Essensplan anlegen, „Heute gekocht“, Rezepte bearbeiten) → Fehlermeldung wie
  bisher. Nur die Einkaufsliste puffert Änderungen (Upstream).
- Kaltstart ohne Netz: Die ersten Anfragen warten noch einmal das Timeout ab, danach greift der
  Speicher sofort.
- Startseiten-Bereiche mit Filtern, die offline nicht auswertbar sind (Bewertung, „neu“,
  Kochhäufigkeit) bleiben offline leer.
- Rezeptbücher mit gespeichertem Filter (`filter=`) bleiben offline leer.
- Wenn upstream die Repository-Lösung für Rezepte liefert, diesen Ansatz zurückbauen.
- iOS: Code für die Offline-Datenbank ist angelegt, aber nicht gebaut oder getestet (wird nicht genutzt).
