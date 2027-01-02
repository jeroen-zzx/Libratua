# Hoe Libratua in elkaar zit

Libratua haalt gegevens op drie plekken, bewaart ze op de telefoon en rekent daarmee uit hoe het met je gaat.

```mermaid
flowchart LR
  bandje[H59-bandje] -- Bluetooth --> app[(Libratua<br>op je telefoon)]
  schaal[Mi-weegschaal] -- Bluetooth --> app
  salustua[Salustua en andere apps] --> hc[Health Connect] --> app
  app -. alleen als je dat aanzet .-> hc
  app --> schermen[Vandaag · Gewicht · Slaap · Trends]
```

## Waar komt wat vandaan?

| Bron | Wat | Hoe |
|---|---|---|
| H59-bandje | Stappen, afstand, slaap, hartslag, hartslagvariatie, zuurstof, stress | Rechtstreeks. Bij het openen, en ongeveer elke twee uur als je dat wilt |
| Mi Body Composition Scale 2 | Gewicht en weerstand | Rechtstreeks, zolang de pagina Gewicht open is |
| Salustua | Trainingen | Via Health Connect |
| Andere apps | Alles hierboven, plus ademhaling, huidtemperatuur en calorieën | Via Health Connect |

Weten twee bronnen iets over dezelfde dag, dan gaat het bandje voor. Bij stappen en afstand telt het hoogste getal, want je
telefoon telt door als het bandje aan de lader ligt.

**Het bandje onthoudt een week**, maar stress alleen van vandaag. Libratua haalt niets op zolang een andere app, zoals
Gadgetbridge, met het bandje verbonden is. Die twee zouden elkaars antwoorden op de verkeerde dag zetten.

## Hoe wordt er gerekend?

- **Herstel**: hartslagvariatie (40), rusthartslag (25) en slaap (35), vergeleken met je eigen laatste vier weken. 75 is
  gewoon voor jou. Er zijn eerst minstens zeven dagen nodig.
- **Slaapscore**: duur tegenover je doel (50), vaste bedtijd (20), diepe slaap en droomslaap (20), weinig wakker (10).
- **Jouw normaal**: het bereik waar je de laatste vier weken bijna altijd in zat. Eén vreemde dag rekt dat niet op.
- **Gewichtslijn**: elke weging trekt de lijn een stukje mee, dus een glas water of een maaltijd valt nauwelijks op.
- **Doeldatum**: het tempo van de laatste vier weken doorgetrokken.
- **Vet, spier, water en bot**: schattingen uit gewicht, weerstand, lengte, leeftijd en geslacht, met de formules van openScale.

Weet de app te weinig, dan laat ze een onderdeel weg. Ze vult nooit zelf iets in.

## Vijf ideeën van andere apps

| Afgekeken van | In Libratua |
|---|---|
| Oura | Herstelscore die laat zien waar die uit bestaat |
| Withings | Rustige gewichtslijn met doel en verwachte datum |
| Samsung Health | Slaapscore met fasen, ritme en slaaptekort |
| Apple Health (Vitals) | Waarschuwing als iets buiten jouw normaal valt |
| Garmin Connect | Week- en maandrapport tegenover de periode ervoor |

## Privacy

- De app heeft geen toestemming voor internet. Er kan dus niets weg zonder dat jij het deelt.
- Alles staat in de eigen map van de app. Android neemt het niet mee in zijn reservekopie, dus maak er zelf af en toe een.
- De back-up is een gewoon bestand zonder wachtwoord. Bewaar het op een veilige plek.

## De code

Alles staat in `app/src/main/java/io/github/jeroenzzx/libratua`.

| Bestand | Doet |
|---|---|
| `Band.kt`, `BandLink.kt` | De taal van het bandje, en het gesprek ermee via Bluetooth |
| `Scale.kt` | Leest wat de weegschaal rondstuurt |
| `HealthStore.kt` | Lezen uit en schrijven naar Health Connect |
| `Days.kt` | Voegt alles samen tot dagen, nachten en trainingen |
| `Body.kt`, `Insight.kt` | De berekeningen |
| `Storage.kt` | Bewaren, instellingen en back-up |
| `Home.kt`, `WeighScreen.kt`, `SleepScreen.kt`, `TrendScreen.kt` | De vier pagina's |
| `SettingsScreen.kt`, `BandScreen.kt`, `Welcome.kt`, `Lock.kt` | Instellingen, bandje, welkom en vergrendeling |
| `Fold.kt`, `Materials.kt`, `Look.kt`, `Charts.kt` | Het uiterlijk, volgens het FOLD-ontwerp |
| `LookShare.kt` | Houdt het uiterlijk gelijk met Salustua, FotoSlide, Luxaeris en Lectaeris |

In `app/src/debug` zitten een verzonnen persoon en een nagemaakt H59-bandje, om te testen zonder echte gegevens. Die zitten
niet in de uitgebrachte app.

## Een nieuwe versie uitbrengen

1. Verhoog `versionCode` en `versionName` in `app/build.gradle.kts`.
2. Zet de wijziging op `main`.
3. Zet er een tag op die met `v` begint, zoals `v0.2.0`. GitHub test, ondertekent en publiceert dan, en Obtainium ziet het.
