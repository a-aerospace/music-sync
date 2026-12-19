MUSIC SYNC  |  HOME WI-FI

Once set up, download purchases in iTunes and leave your PC awake and signed in. The PC signals the paired Android player as soon as new songs are ready. The player listens on local Wi-Fi with a silent service notification. No cable, USB debugging or open player screen is required. Open the updated player once after installation. The Wi-Fi screen has a Synchro immédiate switch to turn the listener off or back on.

FIRST SETUP

1. Put the phone and PC on the same trusted home network. A wired PC works too. Guest isolation and VPN settings that block LAN access can prevent pairing.
2. Install MusicSyncPlayer.apk from the latest Android release on GitHub (Android 8 or later). Allow music access. Tap the Wi-Fi symbol, then Jumeler le PC and allow Android 8 storage access if prompted. Leave the code visible.
3. On 64-bit Windows extract the ZIP. Keep MusicSync.exe and MusicUsb.dll together. Run MusicSync.exe without a phone plugged in. If already running, right-click the blue note in the tray and choose Pair or disconnect Wi-Fi.
4. Type the four groups shown on the phone into the Windows pairing box. Spaces are optional. Pairing times out after three minutes.
5. Double-click the Windows tray icon to see Status. Compare its eight-character confirmation with the phone prompt. Only tap Jumeler if they match. Wait for the first download.
6. Open Albums, Titres (songs) or Recherche (search). Tap a cover for its tracks or the mini player for full controls. Tap the Wi-Fi symbol and Synchroniser to check immediately.

ABOUT YOUR FILES

Music Sync copies downloaded, unprotected Apple purchases one way into Music/Apple Purchases/Artist/Album on the phone. It looks first in iTunes under your Windows Music folder, then in Apple Music. Matching catalog IDs are offered once per scan. Classic iTunes files are sent unmodified. Apple Music copies may have missing tags filled in where possible. Songs that are only in the cloud, subscription tracks and custom library locations are not supported.

Windows source folders
  iTunes\iTunes Media\Music
  Apple Music\Media\Apple Music
  Apple Music\Media\Music

Each new wireless transfer is verified with SHA-256 before publication. An existing file at the same path with the same byte count is skipped. A different size is reported as a conflict and left untouched. Songs removed only from the phone can return on the next sync. A renamed folder or file may create a second copy.

USB FALLBACK

To add USB, unlock the phone, choose File transfer and select Pair USB phone in the tray. USB pairing is separate. Use the same phone for both. The first phone storage containing a Music folder is used for USB. Wi-Fi uses primary storage. Avoid syncing to different storage volumes.

PRIVACY AND REMOVAL

The PC uses IPv4 discovery over UDP 43827 and TLS over TCP 43827. A separate authenticated change signal uses UDP 43829. No track names are sent in either UDP message. Keep automatic date and time enabled on both devices because signals expire after two minutes. Only the change listener needs to stay active between transfers. No cloud service is used. To change phones disconnect Wi-Fi on the PC and unpair on the phone, then repeat setup. To stop all automatic Windows startup, use Forget phone and disable startup, then remove %LOCALAPPDATA%\MusicSync. This folder contains the app, USB helper, optional phone.txt and status.txt, protected wifi.bin pairing data and wifi-status.txt. Uninstall the Android app from phone settings to stop its jobs.

To update Windows, exit the old tray app before running the extracted new app. Update Android with an APK signed by the same key. This is a local test build, tested on Android 8.1. Newer Android storage and power-management behavior still needs physical-device testing.


Automatic MP3 sync
Right-click the Windows tray icon and enable “Sync all iTunes MP3s” to include current and future MP3 files anywhere under iTunes Media\Music. This setting is saved per PC. Disabling it leaves existing phone copies intact and restores the following list mode.
Only MP3s explicitly listed in %LOCALAPPDATA%\MusicSync\extra-tracks.txt are included. Use UTF-8 and one Artist\Album\File.mp3 path per line, relative to iTunes Media\Music. Update both apps before using this feature. Removing an entry stops future copies and leaves existing tracks intact. The list and sample albums stay on this PC and are not bundled with the apps.
Update both apps for Wi-Fi progress. The French Android player counts only missing tracks, giving each new track equal weight. It excludes existing files and size conflicts. The bar stays hidden when nothing needs copying.

Real-time Windows library monitoring
While Music Sync runs, it watches the supported music folders and extra-tracks.txt. It groups rapid file changes, waits for newly written files to settle and retries locked downloads. The eligible list is rebuilt at startup and rechecked every five minutes in case an event is missed. Double-click the tray icon to see the eligible count. The latest scan time is in %LOCALAPPDATA%\MusicSync\library-status.txt.

A change requests an immediate sync with a paired USB phone. Wi-Fi sends a change signal immediately and retries briefly. The player also checks when Wi-Fi reconnects, on opening the player and through an Android job scheduled every 15 minutes. Deep sleep, battery restrictions and network isolation can delay delivery. If you force-stop Music Sync, reopen it to resume. Tap Synchroniser on the Wi-Fi screen to check manually.

