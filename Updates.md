# Updating Music Sync

## Android through Google Play

Use PowerShell 7.4 or later with the SDK layout in README.md. Save Google's [bundletool 1.18.3](https://github.com/google/bundletool/releases/tag/1.18.3) as .android-build/bundletool.jar. Run `pwsh -File Player/Build.ps1 -Play`. The script checks the tool hash and signs and validates MusicSyncPlayer.aab. Keep .android-build/play-upload.p12 and play-upload.dpapi private. The latter requires the same Windows account and machine. Back up the upload key and its password separately in secure storage. On a new machine recover the password from the original account and protect it again with Windows DPAPI before rebuilding. Never commit these files.

In [Play Console](https://play.google.com/console/) create the app, enable Play App Signing with a Google-generated app signing key, create an internal test release, upload the AAB and complete any account and app checks. Add your grandfather's Google account as a tester, roll out the internal test and use the opt-in link on his phone. Install from Play, allow audio access, pair once and enable automatic updates in Play. Delivery timing depends on Google Play.

The Play package ca.musicsync.player.play is separate from the development APK ca.musicsync.player. Disable the old listener to avoid two players syncing. Check playback and pairing before removing the old app. For subsequent releases increment --version-code and update --version-name in Player/Play.ps1, rebuild with the same upload key and roll out the new AAB to the same track. No Play credentials go to GitHub.

## Windows through private GitHub Releases

Exit the old tray app before installing this version once. In Updates choose Set GitHub read token. Use a dedicated fine-grained token for only a-aerospace/music-sync with Contents read only. It grants read access to private source as well as releases, so only use this on a trusted PC. Renew it before expiry. The PC stores it with current-user DPAPI in %LOCALAPPDATA%\MusicSync\github.dpapi. Disable automatic checks to delete it and revoke it in GitHub if retiring the PC.

After startup and every six hours, Music Sync checks the latest stable release. Check now requests an immediate check. Reopen Updates to see the result. The updater trusts repository publishers and GitHub's SHA-256 digest. It checks the executable version and stages only the EXE and DLL under %LOCALAPPDATA%\MusicSync\versions. Sign out and back in to activate. Disabling checks leaves an already staged version scheduled. To roll back, exit the tray app, run a known good previous pair of files and disable checks. Forget phone and disable startup before removing the whole MusicSync directory.

## Publishing from the GitHub plugin

Commit Windows changes first. For a new release use the GitHub plugin to update windows.version on main to a higher major.minor.patch with a commit message beginning `Release Windows v` followed by the version. The Windows workflow builds and tests on GitHub Actions and publishes MusicSync.zip with the built-in workflow token. Existing tags with releases are skipped. The initial setup commit only builds. A manual workflow dispatch on main can also publish the current version. Check the workflow result before announcing the release. Do not use the ChatGPT browser for releases.
