# Play Protect says "Harmful app blocked": what is known and the plan

> **Solved in 1.17.2 (29 November 2026).** Play Protect blocked Noxa while it
> asked for both "install packages" (the one-tap update) and "see all apps".
> 1.17.2 dropped the first; the real release now installs as "This app looks
> safe". The rest of this page is the record of how that was found.

*Written 29 November 2026, for Noxa 1.17.*

## What happens

- When a Noxa APK from GitHub is installed, Google Play Protect shows
  **"Harmful app blocked. This app may be harmful."** with an *Install anyway*
  link. Seen on 1.16.1, 1.16.2, 1.16.3 and 1.17.
- About 12 hours after install, a notification says the app is harmful and
  offers to uninstall it. Seen on 23 and 24 November.
- A manual Play Protect scan (Play Store → profile → Play Protect → Scan)
  right after reports **no harmful apps**.
- VirusTotal: **0 detections** for the 1.16.3 file (24 November).
- The phone maker's own scanner (Xiaomi) passes it.
- Older versions installed without this warning (which was the last clean
  one is not recorded; see step 1).
- 29 November, 1.17, same phone, nothing changed in between: the Play Protect
  page showed **"Your device is at risk. 1 harmful app found: Noxa"** from
  its own check an hour earlier. Tapping the scan button gave **"No harmful
  apps found"**, with Noxa and Noxa TEST both in the list of scanned apps.
  So the scan of the installed file finds nothing; the red state comes from
  the other check (at install, and again by itself about every half day).

## What it is and is not

It is not a malware detection: nothing recognises the file as known malware,
Google's own engine on VirusTotal included. The wording ("may be harmful",
with *Install anyway*) is Play Protect's warning for an app from outside the
Play Store that its automatic checks distrust. Google does not say which
check fired, and the appeal form promises no answer.

The files are what they should be: each release is built by GitHub from the
public code and signed with the Noxa release key (checked after every
release: signature, version, checksum).

## Why it probably fires

Google gives no reason, so this is a ranked list of suspects, not a finding.

| # | Suspect | In Noxa since | Why a checker dislikes it |
|---|---|---|---|
| 1 | Device checks: is USB debugging on, added certificates, Private DNS, proxy | 1.16 (19 Nov) | Banking trojans read the same settings to see if they are being analysed |
| 2 | "Catch apps that use their own DNS": routes for 8.8.8.8, 1.1.1.1 and other public DNS addresses into Noxa's VPN | 1.16 (19 Nov) | Looks like DNS hijacking |
| 3 | One-tap update: the app downloads an APK and opens the installer (`REQUEST_INSTALL_PACKAGES`) | 1.14 (17 Oct) | The classic "installs other apps" pattern |
| 4 | Reads the list of all installed apps and their permissions (`QUERY_ALL_PACKAGES`; pop-up ad and spy-app checks) | 1.11 (3 Oct) | Looks like collecting an inventory; with the home report on, app names leave the phone |
| 5 | Package name `com.guardian.app` | always | Close to The Guardian newspaper's `com.guardian`; an impersonation check could match |
| 6 | Six releases in ten days | 19–29 Nov | Every release is a file Google has never seen, from a developer without history |
| 7 | Stays alive: boot start, 15-minute alarm, battery exemption; a VPN that rewrites DNS | early versions | Each is normal for a blocker; together they add to the score |
| 8 | A list of 525 spyware server names inside the APK | early versions | Could be mistaken for the spyware itself |

Suspects 1 and 2 arrived in 1.16, the first version known to be flagged.
That makes them the first to test. Suspects 3 and 4 were already in versions
that installed cleanly, so alone they did not trigger it.

## Done so far

- 24 Nov: appeal sent to Google through the Play Protect appeals form, with
  the package name, file checksum, signing certificate, source link and the
  reason for each permission. No reply is expected; the only sign would be
  the warnings stopping. They have not stopped as of 1.17.
- 24 Nov: "Catch apps that use their own DNS" switched off on the owner's
  phone as a test. The install warning still came for 1.17 (the code is in
  the app whether the switch is on or off, so this does not clear suspect 2).

## Step 1 result (29 November)

The test build was installed on the same phone, minutes after it was built
from the 1.17 code: Play Protect said **"This app looks safe"**.

That file has the same code and the same permissions as the 1.17 release,
and was newer than any release. So:

- The code and the permissions, as Play Protect reads them in the file, are
  **not** the trigger. Suspects 1 to 4 and 7 to 8 don't trigger it on their
  own.
- "A file Google has never seen" is not the trigger either.
- What differs between the two files: the package name (`com.guardian.app`
  against `com.guardian.app.test`), the signing key, the app label, and that
  the one-tap update only ever runs in a release-signed copy.

One more difference, noted in the code check of 29 November: the test build
is a debug build (marked "debuggable"). Whether Play Protect treats such a
build more mildly is not known, so the comparison is strong but not perfect.
The same check compared the two files directly: Noxa's own code in the
release makes the same system calls as the test build.

A suspect missing from the table above: once a day Noxa reads which
accessibility services and device-admin apps are enabled and which apps may
draw over others (the spy-app and pop-up-ad checks). Since 1.11.

Two explanations remain:

- **A verdict that sticks to Noxa's identity.** At some point after 1.15.1,
  Google's system marked the pair "package `com.guardian.app` + Noxa's
  release key", and now every new file from that pair gets the warning,
  whatever is in it.
- **Something only the release copy does when it runs** (the one-tap update
  downloading and installing an APK), seen by Google's automatic analysis.

**Step 1b tells them apart, again without a new build:** tap an old release
file that used to install cleanly, for example
`https://github.com/popeye-mk/Noxa/releases/download/V1.15.1/noxa-V1.15.1.apk`.
Android refuses to put an older version over a newer one, so nothing can be
replaced; the question is only what Play Protect says about it now.

- "Harmful app blocked" for the old file too → the verdict sticks to the
  identity. The ways out: a new appeal with this evidence, or a new package
  name (fresh install for every user; decide before F-Droid accepts the
  app). F-Droid signs with its own key, so its copy has another identity.
- "Looks safe" → the newer release files themselves are judged. Then the
  one-tap update is the first thing to take out (see the table in step 2).

## Step 1c: the name test (prepared 29 November)

Step 1b gave nothing (Android refused the old file before Play Protect
spoke). The test build differs from the real app in four things at once:
package name, signing key, debug build, and the one-tap updater that only
runs in a release-signed copy. This step changes **one**: the name.

The release workflow has an option "name test". It builds `main` exactly
like a release, signed with the release key, but under the package name
`io.github.popeye_mk.noxa`, and puts the file on a pre-release called
`name-test` (a pre-release is never offered to installed copies as an
update). It installs next to the real Noxa.

- Play Protect says "looks safe" (or says nothing) → the name
  `com.guardian.app` is what carries the warning. The fix is the new name.
- "Harmful app blocked" → the warning follows the release key, or something
  only a release-signed copy does. Then: a new name and a new key together,
  and the one-tap update comes out.

Watch it for a day: the first warning for the real app also came again about
half a day after install. Uninstall the name-test copy afterwards; it gets no
updates.

**Result (29 November):** "Harmful app blocked" for the name-test file too,
on the first tap, for a package name Google had never seen. So the name
`com.guardian.app` is **not** what carries the warning, and a new name alone
fixes nothing.

Flagged and safe files now differ in two things only: the signing key, and
that the safe one is a debug build.

## Step 1d: the key test

The same code as a release-type build (not a debug build), signed with the
public TEST key, package name `io.github.popeye_mk.noxa.keytest`. Built by
the normal build workflow next to "Noxa TEST":
`https://github.com/popeye-mk/Noxa/raw/test-apk/noxa-KEYTEST.apk`

- "Looks safe" → the warning follows the release key. The fix is a new key,
  and with it a new package name (Android never lets a new key update an
  installed app).
- "Harmful app blocked" → it is not the key either. Play Protect judges the
  code itself and only lets debug builds through. Then step 2 below: take
  the suspects out one at a time, with builds like this one (no release
  needed for any of them).

**Result (29 November):** "Harmful app blocked" for the key-test file too.
So it is not the release key either.

What is now known: every release-type build of today's code is flagged,
under any package name and any key. The debug build of the same code is not.
Play Protect judges what is in the file (code, permissions), and lets debug
builds pass. No change of name or key will help; the thing it dislikes has to
be found.

## Step 2, first round: which version started it?

**29 November, on the owner's phone:** the real 1.15.1 release file, which
installed without a warning when it came out (9 November), is now "Harmful
app blocked" too. So the trigger is not something added in 1.16 or later:
Google's judgement changed, about something that was already in the app.

Seven files, each a release-type build with the TEST key and its own test
package name, built by the temporary workflow `pp-bisect.yml` and put on the
`pp-test` branch:

| File | What it is |
|---|---|
| `noxa-PP-v13.apk` | Noxa 1.3 (15 Sep): the blocker, boot start, battery exemption |
| `noxa-PP-v191.apk` | Noxa 1.9.1 (2 Oct): plus tile and tunnel |
| `noxa-PP-v110.apk` | Noxa 1.10 (2 Oct): plus the "see all apps" permission |
| `noxa-PP-v1146.apk` | Noxa 1.14.6 (26 Oct): plus the one-tap update |
| `noxa-PP-noinstall.apk` | today's code without the "install packages" permission |
| `noxa-PP-noquery.apk` | today's code without the "see all apps" permission |
| `noxa-PP-nolists.apk` | today's code with every bundled list emptied (is it something in the block lists?) |

Download: `https://github.com/popeye-mk/Noxa/raw/pp-test/<file>`

Going up the ladder, the first version that is flagged names what was added
there; a "today's code without X" file that comes out safe names X.

**Result of the first round (29 November, owner's phone):**

| File | Play Protect |
|---|---|
| 1.3, 1.9.1, 1.10, 1.14.6 | not flagged |
| today's code without "install packages" | not flagged |
| today's code without "see all apps" | not flagged |
| today's code with the lists emptied | **flagged** |

So:

- The block lists have nothing to do with it.
- Today's code is flagged only while it asks for **both** `REQUEST_INSTALL_PACKAGES`
  (the one-tap update) and `QUERY_ALL_PACKAGES` (see all apps). Take either
  away and the warning is gone.
- 1.14.6 had both permissions and passes (see the second round for 1.15.1).

## The fix (1.17.2)

`REQUEST_INSTALL_PACKAGES` is removed, and with it the in-app download and
install of updates. The update notice now opens the release's APK in the
browser; the browser downloads it and Android's installer checks that it is
signed with Noxa's key. Two more taps for the user; one audit item ("update
file swap") closed.

"See all apps" stays: the spy-app watch, the pop-up-ad check and naming
apps in the statistics need it.

**Second round (29 November):**

| File | Expected | Play Protect |
|---|---|---|
| `noxa-PP-fix1172.apk`: the 1.17.2 code as a release-type test build | clean | **"This app looks safe"** |
| `noxa-PP-v1151.apk`: 1.15.1 as the same kind of build (both permissions) | flagged | "This app looks safe" |

The fix holds: the 1.17.2 code is judged safe.

The control did not come out as predicted, and that says something too.
1.15.1 under a test name and the TEST key is safe, while the real 1.15.1
release file (same code, `com.guardian.app`, release key) was flagged the same
day. So two things are at work:

1. **What is in the file.** Code from 1.16 on, together with both
   permissions, is flagged under any name and any key. 1.17.2 fixes this.
2. **The real app's record.** Old files of the real app are flagged now
   although their content alone is not. Most likely a file inherits the
   verdict of the app it belongs to (same package name and key), and the app
   has been "harmful" since 1.16.

Whether (2) clears once a clean version is out can only be seen with the real
thing: the 1.17.2 release under `com.guardian.app` and the release key.

- 1.17.2 installs without a warning → solved.
- Still flagged → the record sticks to the real identity for now. Then, in
  this order: wait some days and try again (the record may follow the newest
  file); the "name test" option of the release workflow with the 1.17.2 code
  (new name, release key) to see whether a new name alone is enough; a new
  appeal with these results.

**Result, 29 November, 10:19:** the real 1.17.2 release (`com.guardian.app`,
release key), installed over 1.17.1 on the owner's phone: **"This app looks
safe"**. The app's record did not stick; the content was the whole problem.

Still to watch: the earlier warnings also came back by themselves about half
a day after install. If none comes for 1.17.2 within a day or two, this is
closed.

For later releases: asking for `REQUEST_INSTALL_PACKAGES` together with
`QUERY_ALL_PACKAGES` is what Play Protect blocked. Don't bring the first one
back.

The test scaffolding is gone again: the "name test" option of the release
workflow, the build switches `-PnoxaNameTestId` / `-PnoxaKeyTestId`, the
`name-test` pre-release and the `pp-test` branch. All of it is in the history
(commits of 29 November) if such a test is ever needed again.

The temporary workflow `pp-bisect.yml` was removed after this round (it is in
the history: commit "1.17.2: remove the 'install packages' permission").

## The plan (as written before the cause was found)

One step at a time; each answers one question.

**Step 1. Is it the code, or Noxa's identity? (no new build needed)**
Install the test build that already exists:
`https://github.com/popeye-mk/Noxa/raw/test-apk/noxa-TEST.apk`
It is the same 1.17 code under another package name (`com.guardian.app.test`)
and another key, and installs next to the real app.

- Play Protect warns about it too → the code or permissions trigger it. Go
  to step 2.
- No warning → the trigger is tied to the identity: the package name
  (suspect 5) or the release key's reputation (suspect 6). Go to step 3.

Also useful if they are still at hand: which old version was the last to
install without the warning.

**Step 2. Which part of the code?**
Test builds, each with one suspect removed, installed one after another
(test builds don't use up release versions):

1. without the 1.16 device checks (suspect 1) and the public-DNS routes
   (suspect 2);
2. if still flagged: without the one-tap update and its permission
   (suspect 3);
3. if still flagged: without the installed-apps scans (suspect 4).

The first build that installs cleanly names the trigger. The fix then goes
into the real app:

| Trigger | Fix | Cost |
|---|---|---|
| Device checks | Remove them from the check-up, or move them behind a switch that is off by default | The check-up loses four rows |
| Public-DNS routes | Remove the feature | Apps with their own DNS are not caught |
| One-tap update | The update notice opens the release page in the browser instead | Updating takes two more taps; also closes the "update file swap" item from the audit |
| Installed-apps scans | Narrow what is read; keep app names for the statistics | Pop-up ad and spy-app checks get weaker |

**Step 3. If it is the identity**

- Package name: change it (for example to one under `io.github.popeye_mk`).
  Android treats that as a different app: every user installs it fresh and
  restores a backup. **F-Droid's review uses the package name, so this must
  be decided before F-Droid accepts the app.**
- Key reputation: nothing to change; it improves as files age and installs
  accumulate. Fewer releases help.

**Meanwhile**

- No release unless something is broken. Each new file starts from zero.
- Tell users plainly (README, release notes): Android may show a Play
  Protect warning because Noxa is installed from outside the Play Store;
  the file can be checked against the published checksum.
- F-Droid, when accepted, builds and signs Noxa itself. Play Protect still
  scans apps installed from F-Droid, so this alone is not a fix.

## What will not be done

- Hiding or disguising behaviour to get past the check. If a feature is the
  trigger, it is removed or made optional in the open.
- Removing the VPN, the boot start or the app names in the statistics: they
  are what Noxa is.
