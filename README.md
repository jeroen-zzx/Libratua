<h1 align="center">Libratua</h1>

<p align="center"><b>Your band, your scale and your training in one place. On your phone, without an account.</b><br>
<i>Libra tua</i> is Latin for "your scales".</p>

<p align="center">
  <img src="docs/images/hero.jpg" alt="Libratua with the recovery of today, a night on an unfolded phone, and a weighing" width="100%">
</p>

<p align="center">
  <a href="https://github.com/jeroen-zzx/Libratua/releases/latest"><b>Download</b></a> ·
  <a href="#installing"><b>Install with Obtainium</b></a> ·
  <a href="#everything-it-does"><b>Everything it does</b></a> ·
  <a href="docs/overzicht.md"><b>How it is built (Dutch)</b></a>
</p>

- **Reads your band itself**: steps, sleep, heart rate, variability, oxygen and stress of an H59, without another app.
- **Reads your scale itself**: step on a Xiaomi Mi Body Composition Scale 2 and it is there. Nothing to pair.
- **Knows your training** from [Salustua](https://github.com/jeroen-zzx/salustua), and what other apps put in Health Connect.
- **Yours alone**: no account, no ads, no tracking. The app has no access to the internet at all.
- **Made for folding phones**, and just as good on any other with Android 14 or later.

## A look inside

<table>
  <tr>
    <td width="33%"><img src="docs/images/today.jpg" alt="Recovery with the parts it is made of, and the steps and sleep of today"></td>
    <td width="33%"><img src="docs/images/sleep.jpg" alt="The score and the phases of a night"></td>
    <td width="33%"><img src="docs/images/weight.jpg" alt="A weighing and the line through all weighings"></td>
  </tr>
  <tr>
    <td valign="top"><b>How are you today?</b><br>Your recovery, and exactly what it is made of.</td>
    <td valign="top"><b>How did you sleep?</b><br>Phases, rhythm, and what you are short of this week.</td>
    <td valign="top"><b>Where is your weight going?</b><br>A line without the ups and downs, and when you reach your goal.</td>
  </tr>
  <tr>
    <td><img src="docs/images/report.jpg" alt="The averages of a week against the week before"></td>
    <td><img src="docs/images/trends.jpg" alt="Steps per day over a month"></td>
    <td><img src="docs/images/band.jpg" alt="The settings of the band"></td>
  </tr>
  <tr>
    <td valign="top"><b>What changed?</b><br>A week or month against the one before.</td>
    <td valign="top"><b>Look back</b><br>Everything that is measured, up to a year.</td>
    <td valign="top"><b>Your band, your choice</b><br>What it measures by itself, and how often.</td>
  </tr>
</table>

<sub>The person in these pictures is made up.</sub>

## Installing

- **With updates**: add `https://github.com/jeroen-zzx/Libratua` to [Obtainium](https://github.com/ImranR98/Obtainium).
- **By hand**: take the APK from the [latest release](https://github.com/jeroen-zzx/Libratua/releases/latest).

Needs Android 14 or later. In English and Dutch.

**Is your band in Gadgetbridge?** Disconnect it there first. A band talks to one app at a time, and Libratua does not fetch
anything while another app is connected: the two would mix up each other's answers.

## Everything it does

**Every day**
- Recovery out of a hundred, from heart rate variability, resting heart rate and sleep, against your own last four weeks.
- A word when resting heart rate, variability, oxygen, breathing or skin temperature is outside your own usual range.
- Steps and sleep against your goals, heart rate through the day, stress, and your latest workouts.

**Sleep**
- A score with its parts: duration, rhythm, deep and dream sleep, and interruptions.
- The phases of the night, how much sleep you are short of this week, and when you usually go to bed.

**Weight**
- Weigh with the page open. The app sees a weight that is not yours, and asks before it keeps it.
- A line through your weighings, the pace per week, and the day you reach your goal if you go on like this.
- Estimates of fat, muscle, water, bone and more from the resistance the scale measures.
- With clothes on? Take them off the number. Without a scale you can type a weight in.

**Looking back**
- A report of a week or a month against the one before, which you can share as text.
- Charts of a month, three months or a year.

**Your band**
- Fetches up to a week back when you open the app, and about every two hours in the background if you want.
- Choose what it measures by itself, measure your heart rate now, or let it vibrate to find it.
- Something wrong? The report shows what the band answered. Nothing is sent until you share it.

**Your data**
- Passes weight, and what the band measures, on to Health Connect if you want, for apps such as Salustua.
- Backups in one file. Opening one adds what is missing and overwrites nothing.
- A lock with a fingerprint, face or the phone's own lock.
- The same look as Salustua, FotoSlide, Luxaeris and Lectaeris: change it in one and it changes in all, unless you switch that off.

## Please note

This is a hobby project, made for one person's phone, band and scale. It is unfinished, comes without support or warranty,
and may change or stop at any time.

- It is **not a medical device**. A cheap wrist sensor can be wrong; never base health decisions on it.
- The scores are rules of thumb. When you do not feel well, do not go by them.
- Fat, muscle, water and bone are estimates by a formula. How they change says more than the number itself.
- Reading the band is new. It follows what Gadgetbridge knows about the H59 and was tried against an imitation of one, not
  yet on every real band.
- Not in it: alarms, vibrating for calls and messages, and the band's own count of calories.
- Not affiliated with Gadgetbridge, Xiaomi, Samsung or any other brand named here.

## Building

`./gradlew :app:testDebugUnitTest :app:assemblePreview`, with JDK 17 and the Android SDK. A tag that starts with `v` makes
GitHub build, sign and publish a release.

## Security

Every build, and once a week without one, looks up all libraries in the app at [osv.dev](https://osv.dev): a known flaw
stops the release. A new or changed library also stops it, until it is accepted in `app/gradle.lockfile`. Another check
looks for keys, passwords and personal data in the repository. Actions are pinned to an exact version, and the job that
publishes runs none of the project's code.

## Credits and licence

[AGPL-3.0](LICENSE). The protocol of the band was worked out from
[Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge) (AGPL-3.0), and the formulas for the body come from
[openScale](https://github.com/oliexdev/openScale) (GPL-3.0 or later). The icons follow [Lucide](https://lucide.dev) (ISC).
The typeface is [Outfit](https://github.com/Outfitio/Outfit-Fonts) ([OFL](third_party/outfit/OFL.txt)), the blur behind the
dock is [Haze](https://github.com/chrisbanes/haze) (Apache-2.0).
