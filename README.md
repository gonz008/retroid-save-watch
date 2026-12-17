# Retroid Save Watch

A small root tool for the Retroid Pocket Classic. It watches one game's RetroArch save file and logs every change, so you can see whether in-game saves actually reach disk.

Every second it records:

- the save file's size, time, fingerprint (md5) and real data bytes (non-0xFF)
- whether the first 512 bytes changed, which separates new save data from the same data re-padded
- which process had the file open when it changed
- RetroArch starting and stopping
- changes to the game's save states
- RetroArch log lines about saving (turn on Settings → Logging → Log to File)

The log shows on screen and is also written to `RetroArch/vrwatch.log`.

## Install

Sideload `RetroidSaveWatch.apk` from the **latest** release. Every push to `main` rebuilds it. All builds share one signing key, so a new build installs over the old one.

Requires root (Magisk). Approve the prompt the first time you press Start.

## Use

1. Set the game name (the save file name without `.srm`) and folders. Defaults are V-Rally 3 on mGBA.
2. Press **Start**, then play in RetroArch.
3. Come back to read the log. **Stop** ends it; it also stops by itself after the set minutes.

The watcher is `app/src/main/assets/vrwatch.sh`; the same script runs from Termux as root.
