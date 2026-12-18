# Music Sync for Android

Install MusicSyncPlayer.apk on an Android 8 or newer phone. Open Music Sync and allow music access. Android 8 calls this permission access to photos, media and files. The app reads the Android music index for the Music folder, including Music/Apple Purchases. Optional Wi-Fi sync uses the local network. See ../README.txt for pairing. The Windows app is not required for playback.

The player is in French. See ../Guide-fr.txt for album browsing, song search and playback controls. Use the phone volume buttons for volume. The app remembers the last selected song. It follows Android font size and displays embedded artwork. Newly indexed songs are picked up automatically. Android schedules periodic checks and the player checks on resume. The phone verifies each new download before publishing it.

This APK uses the original local test signing key for compatibility with existing phones. Keep .android-build/player-test.jks private and backed up. See [updates](../Updates.md) for publishing. Never upload the keystore.

To rebuild on this PC, run Player/Build.ps1 with PowerShell 7. It uses the local Microsoft JDK 17, Android API 36 platform and Windows build tools 36 in .android-build. The Java source uses the native Android APIs without third-party runtime libraries.


WifiListener is a connected-device foreground service for paired devices. It waits on UDP 43829 for an authenticated Windows library-change event and invokes the existing TLS transfer path. The Wi-Fi screen can disable this listener independently of the scheduled job.
