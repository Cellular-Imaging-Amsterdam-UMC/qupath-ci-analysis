# QuPath CI Analysis

Ontwikkelplan voor een QuPath 0.7-extensie waarmee je meetwaarden analyseert met een gewoon Python-script. Links staat het script, rechts verschijnen tekst, tabellen en plots. Vanuit een resultaatrij kun je de bijbehorende cel of annotatie opzoeken in de QuPath-viewer.

**Status** — ontwerp en technische voorproef met QuPath 0.7.0 Standalone Full. De extensie en de GUI zijn gepland.

## 1. Workflow en venster

**Extensions → CI Analysis → Open Analysis…** opent één breed, schaalbaar, niet-modaal JavaFX-venster met een versleepbare scheidingslijn. Gebruik de bestaande CI-stijl voor de werkbalk, knoppen en titelbalk, met een groen pictogram in dezelfde familie als CI Denoise, CI Deconvolve, CI DL Segmentation en CI Tools. Een tabel met een kleine grafiek kan als herkenbaar symbool dienen. Gebruik dezelfde titelbalkaanpak als de bestaande CI-extensies op Windows. [CI Tools](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-tools) · [CI Denoise](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-denoise) · [CI Deconvolve](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-deconvolve) · [CI DL Segmentation](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-dl-segmentation)

| Onderdeel | Gedrag |
| --- | --- |
| Bovenbalk | Kies **Huidig beeld** of **Meetbestand**. Toon de actieve bron en het aantal objecten of de bestandsnaam. Bij huidig beeld zijn **Annotaties**, **Detecties** of beide mogelijk, met **Alle** of **Geselecteerde** als bereik. |
| Links, **Script** | Kies een projectscript of gebruik **Nieuw**, **Importeren**, **Opslaan** of **Opslaan als**. Gebruik een editor met regelnummers en Python-syntaxkleuring. Gebruikers wijzigen de parameters bovenaan het `.py`-bestand. |
| Rechts, **Resultaat** | Drie tabs **Tekst**, **Tabellen** en **Plots**. Bij meerdere resultaten kiest de gebruiker het item in de betreffende tab. Een tabel kan worden gesorteerd en toont hoeveel rijen worden weergegeven. Context bij een resultaat vermeldt het script, de bron en het uitvoertijdstip. |
| Acties | **Uitvoeren** en tijdens een run **Stoppen**. Per resultaat **Opslaan…** en **Kopiëren**. Op een gekoppelde tabelrij is **Toon in viewer** beschikbaar. Via **AI-hulp** zijn **Kopieer prompt** en **Download skill** bereikbaar. |

**Scripts** worden als UTF-8 opgeslagen in `pythonscripts/` naast het `.qpproj`-bestand. Maak de map bij het eerste expliciete opslaan. Markeer wijzigingen in de editor en bied bij wisselen of sluiten **Opslaan**, **Verwerpen** of **Annuleren**. Een run gebruikt de exacte tekst in de editor, ook als die nog in concept staat. Zonder project kun je een meetbestand met een tijdelijk script testen. Om het script te bewaren kies je eerst een QuPath-project.

**Resultaten** blijven standaard in de sessie. **Opslaan…** biedt TXT voor tekst, CSV/TSV voor tabellen en PNG voor plots. **Kopiëren** zet tekst of tabelcellen als tekst (tabgescheiden bij tabellen) op het klembord en plots als afbeelding. De tabelpreview mag begrensd zijn. Een expliciete export van de tabel omvat alle geproduceerde rijen.

## 2. Meetwaarden en de QuPath-viewer

### Invoer

- **Huidig beeld.** Neem bij **Uitvoeren** een leesmomentopname van het actieve `ImageData`, inclusief actuele, nog niet opgeslagen wijzigingen. Lees de meetwaarden via QuPaths `ObservableMeasurementTableData`, inclusief passende afgeleide meetkolommen. Lever annotaties en detecties als twee aparte tabellen wanneer beide zijn gekozen. Behoud QuPath-kolomnamen, eenheden en beschikbare object-ID's. Schrijf numerieke waarden met de door de API geleverde precisie. Een ontbrekende waarde blijft leeg of wordt in Python `NaN`. Een lege selectie geeft een duidelijke melding. [QuPath-meetmodel](https://github.com/qupath/qupath/blob/v0.7.0/qupath-gui-fx/src/main/java/qupath/lib/gui/measure/ObservableMeasurementTableData.java)
- **Meetbestand.** Accepteer CSV, TSV en tabgescheiden `.txt` uit de standaard QuPath-meettabel of Measurement Exporter. Ondersteun UTF-8 met en zonder BOM en bied bij twijfel een keuze voor komma, tab of puntkomma met een korte kolompreview. Behoud de meegeleverde kolommen, lege waarden en ID's. Meld lege of dubbelzinnige headers en onleesbare bestanden vóór uitvoering. Een bestand kan ook gegevens uit meerdere beelden bevatten. [QuPath-exportdocumentatie](https://qupath.readthedocs.io/en/stable/docs/tutorials/exporting_measurements.html)

### Terug naar het beeld

OMERO.Analysis koppelt resultaten aan een geverifieerde beeldbron voor ZarrViewer. Gebruik dat principe hier met de native **QuPath-viewer**. Het Analysis-venster blijft open terwijl de gebruiker in het beeld zoomt, kanalen bekijkt of classificatie-overlay en objectgrenzen inspecteert.

- Bij een snapshot van het huidige beeld bewaart de extensie lokaal de bron en de zichtbare object-ID's van die run. Een uitvoertabel kan een koppeling aanbieden met een bronverwijzing (`annotations` of `detections`) en een `Object ID` per rij. De voorbeeldscripts behouden dat ID bij filteren, rangschikken en sorteren. Een gegroepeerde tabelrij krijgt pas een link als hij werkelijk één object vertegenwoordigt.
- **Toon in viewer** valideert het bronbeeld en zoekt het object op ID op in de actuele hiërarchie. Selecteer het object en gebruik `centerROI` voor de beeldpositie en het bijbehorende Z- en T-vlak. Is een ander beeld actief, toon dan welk bronbeeld terug geopend moet worden. Toon een melding als het betreffende object inmiddels is verwijderd. [QuPathViewer 0.7-broncode](https://github.com/qupath/qupath/blob/v0.7.0/qupath-gui-fx/src/main/java/qupath/lib/gui/viewer/QuPathViewer.java)
- Een geïmporteerd meetbestand is direct bruikbaar voor analyse. Een bestand zonder verifieerbare herkomst krijgt in v0.1 een gewone tabelweergave. Een `Object ID` of beeldnaam op zichzelf is onvoldoende voor automatische navigatie. Onderzoek daarna een expliciete koppeling met een projectbeeld, ook voor samengestelde exports.
- Breid de viewer na de eerste versie desgewenst uit met **Bekijk uitsnede** in de resultaatkolom. Laat QuPath lokaal een begrensde PNG rond de ROI renderen in het bestaande beeld en met expliciete weergavekanalen. Dezelfde **Opslaan…**- en **Kopiëren**-acties gelden hiervoor. Koppeling met plotpunten of een galerij volgt alleen als celinspectie daarom vraagt.

## 3. Python-uitvoering

**Keuze voor v0.1** — start per run één nieuw CPython-proces met Java `ProcessBuilder`. Gebruik eerst de runtime die Standalone Full aanbiedt via `QUPATH_FULL_PYTHON`. Een instelbare interpreter kan dat overschrijven en biedt uitkomst bij een losse QuPath-installatie. Gebruik de door Full ingestelde runtimepaden voor de Conda-DLL's en voeg in Instellingen **Test Python** toe met interpreterpad, versie en importchecks voor NumPy, pandas en Matplotlib.

| Optie | Afweging |
| --- | --- |
| **CPython als proces** | Sluit aan op het procesmodel van CI Deconvolve en de Python-route van CI Denoise. De bestaande interpreter kan wetenschappelijke pakketten draaien. Een run krijgt een schone processtatus en een gewone Python-traceback. Bestanden houden de Java–Python-koppeling inspecteerbaar. |
| **Appose** | Goede vervolgmogelijkheid voor een eigen beheerde omgeving, een herbruikbare worker of gedeeld geheugen. QP-CAT laat zien dat Appose met Pixi in een QuPath-extensie past. Voor tijdelijke meettabellen voegt het nu een extra runtime- en pakketlaag toe, terwijl Full de benodigde pakketten al levert. Vergelijk het met CPython als koude start of kopieerkosten de gebruikservaring aantoonbaar beperken. [Appose](https://github.com/apposed/appose) · [QP-CAT](https://github.com/uw-loci/qupath-extension-cell-analysis-tools) |
| **uv** | Geschikt als latere éénknopsinstallatie voor losse QuPath-installaties. Bouw dan een aparte, vastgelegde analyseomgeving en blijf de resulterende interpreter rechtstreeks starten. Installatie en analyse zijn afzonderlijke handelingen. [uv locking en syncing](https://docs.astral.sh/uv/concepts/projects/sync/) |
| **Aptoide / Apptainer** | Aptoide is een Android-appplatform. Als Apptainer bedoeld was, dan past het eerder bij Linux/HPC dan bij de Windows-desktopbundel. [Aptoide](https://en.aptoide.com/company/about-us) · [Apptainer-installatie](https://apptainer.org/docs/admin/latest/installation.html) |

### Klein scriptcontract

1. De extensie maakt per run een tijdelijke map met `script.py`, `request.json`, `input/` en `output/`. `request.json` bevat `version: 1` en per beschikbare bron (`annotations`, `detections`, `file`) het relatieve pad, scheidingsteken en de encoding. Het script krijgt het pad naar dit JSON-bestand als eerste argument. Een starter laat met `pathlib` en `pandas.read_csv` zien hoe dit werkt. Analyseparameters blijven gewone Python-variabelen bovenaan.
2. `stdout` en `stderr` komen in **Tekst**. Het script kan CSV/TSV-tabellen en PNG-plots in `output/` schrijven, met Matplotlib `Agg` als standaardbackend. `output/results.json` is optioneel voor titel en tabelkoppeling, bijvoorbeeld `{"version":1,"items":[{"path":"filtered.csv","title":"Gefilterde cellen","source":"detections","object_id_column":"Object ID"}]}`. Bestandsnamen uit het manifest worden binnen `output/` gevalideerd.
3. Lees procesuitvoer en verwerk bestanden buiten de JavaFX-thread. Begrens previews en logweergave, en behoud expliciet exporteerbare volledige tabellen. Toon bij een mislukte run de Python-fout met regelnummer. **Stoppen** beëindigt ook subprocessen. Sluiten of vervangen van het resultaat ruimt tijdelijke bestanden op zodra het proces gestopt is. Laat na een crash bij een volgende start alleen achtergebleven CI Analysis-runmappen opruimen.
4. Een script draait met de rechten van de huidige gebruiker. Importeren toont het script in de editor. **Uitvoeren** start de gekozen code expliciet. De extensie zelf verzendt geen beelden of meetwaarden en schrijft geen analyse-uitkomsten terug naar de objecthiërarchie.

## 4. AI-hulp voor schrijven, aanpassen en uitvoeren

Neem van OMERO.Analysis de twee handelingen over die voor een externe AI-chat het meeste opleveren. **Download skill** geeft een kleine, versiegebonden Agent Skill met `SKILL.md`, het scriptcontract en één getest voorbeeld. De skill beschrijft hoe je scripts maakt of wijzigt, kolomnamen en eenheden controleert tegen het meegeleverde schema, parameters bovenaan zet, een plot of tabel toont en waar passend object-ID's behoudt voor viewerlinks. Documenteer ook hoe de gebruiker het script importeert, uitvoert en een traceback teruggeeft. [Agent Skills-specificatie](https://agentskills.io/specification)

**Kopieer prompt** kopieert standaard alleen de opdracht en contractversie. Een optionele knop **Voeg kolomschema toe** toont eerst de bronsoorten, kolomnamen, typen voor zover bekend en eventueel eenheden. Die kopie bevat geen meetrijen, beeldpixels, object-ID's, projectpaden of geheimen. Houd in het dialoogvenster onderscheid tussen de tekst om te plakken en een optioneel schema waarvan de gebruiker de inhoud kan beoordelen.

> Gebruik de bijgevoegde QuPath CI Analysis-skill om een gewoon Python-script te maken of aan te passen voor mijn analyse. Zet instellingen als Python-variabelen bovenaan. Gebruik alleen de opgegeven bronnen en gecontroleerde kolomnamen. Geef een korte tekstsamenvatting, een tabel of een PNG-plot waar dat bij de onderzoeksvraag past. Behoud de originele object-ID's als het resultaat per cel of annotatie is, zodat ik die in de QuPath-viewer kan opzoeken. Geef het volledige `.py`-bestand terug. Ik bekijk het in CI Analysis en voer het daar uit.

| Route | Besluit |
| --- | --- |
| **Claude of ChatGPT via prompt + skill** | v0.1. Werkt ook met een gewone chat. De AI schrijft of wijzigt het script en de gebruiker importeert de versie, controleert de wijzigingen en start de run. |
| **Lokale codeclient via bestanden** | Een codeclient met toegang tot de projectmap kan een geautoriseerd `.py`-bestand onder `pythonscripts/` maken of wijzigen. CI Analysis kan het bestand opnieuw laden na een expliciete keuze. Bij onopgeslagen wijzigingen blijft het concept beschikbaar. |
| **Lokaal MCP voor Claude Code of Codex** | Verken na v0.1 als herladen en handmatig starten in de praktijk te veel stappen blijken. Hergebruik dezelfde functies voor dataschema, scripts en runstatus. Een lokaal stdio-adapter kan een scriptvoorstel of startverzoek aan de open QuPath-sessie doorgeven. De QuPath-GUI toont de voorgestelde code en blijft de plek waar de gebruiker de run bevestigt. Maak het opt-in per sessie en beperkt tot het actieve project. [Claude Code MCP](https://code.claude.com/docs/en/mcp) · [Codex MCP](https://developers.openai.com/codex/mcp) |
| **HTTP-API of ChatGPT custom MCP** | Houd v0.1 lokaal. Een remote ChatGPT-koppeling vraagt extra infrastructuur, toegangsbeheer en beheer van klinische beeldcontext. De prompt met skill blijft de standaardroute. [OpenAI over custom MCP](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) |

## 5. Bouwvolgorde en acceptatie

| Stap | Klaar wanneer |
| --- | --- |
| **1. Extensie en venster** | QuPath 0.7.0 Standalone Full laadt de JAR. Menu, groen pictogram, twee panelen, focus, schaling en licht/donker zijn gecontroleerd naast de bestaande CI-vensters. Een projectscript blijft na sluiten en heropenen aanwezig. |
| **2. Metingen naar Python** | Hetzelfde starterscript draait op annotaties, detecties, beide en QuPath-CSV/TSV/TXT. Test actuele edits, geselecteerde objecten, lege invoer, een pad met spaties/Unicode, ontbrekende metingen en een groot synthetisch bestand. Vergelijk snapshots met QuPath en meet exporttijd, Python-starttijd en geheugengebruik. |
| **3. Resultaten en viewer** | Een run toont tekst, een tabel en een plot met onafhankelijke opslag- en kopieeracties. Een gefilterde resultaatrij springt naar het juiste object en Z/T-vlak. Test beeldwissel, verwijderd object, bestand zonder herkomst, scriptfout, stopactie en tijdelijke opslag. |
| **4. AI en distributie** | Laat met synthetische data in zowel Claude als ChatGPT een starterscript maken en aanpassen. Controleer de import, handmatige run en viewerlink. Bouw voor v0.1 naar dezelfde JAR-installatieroute als de CI-extensies en test met een proefproject bij QuPath 0.7.0 Standalone Full. |

### Technische voorproef

De QuPath 0.7.0 Standalone Full-CLI op Windows las één synthetische annotatie en twee detecties in een actief scriptbeeld. Het native meetmodel leverde de meetkolommen. Het eigen TSV-snapshot behield Unicode, ontbrekende waarden en de precisie die QuPath beschikbaar stelde. Het standaard QuPath-`.txt`-exportbestand bevatte in deze proef dezelfde detectie-ID's en rondde de gemeten waarde verder af. Vanuit QuPath startte `ProcessBuilder` de gebundelde CPython 3.12.13. Met pandas 3.0.3 en Matplotlib 3.11.0 las het proces de bestanden en schreef het een CSV en een geldige PNG. De proef gebruikte synthetische data en controleerde de gegevensroute. Viewerbediening, GUI, AI-flow en pakketdistributie staan in de acceptatie voor de implementatie.
