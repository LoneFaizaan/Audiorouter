# Audio Router (root)
Routes ONE app's audio to a chosen output (e.g. Reels app -> phone speaker, everything else -> earbuds).

## Build
1. Open this folder in Android Studio, let Gradle sync, Build > Build APK(s).
2. ./build_module.sh <path-to-apk>   -> creates AudioRouter-magisk.zip
3. Magisk > Modules > Install from storage > pick the zip > reboot.

## Use
1. Connect earbuds, play music (default output = earbuds).
2. Open Audio Router, pick Instagram/Reels app, pick "Speaker", Start routing.
3. Force-stop and reopen the routed app if its audio doesn't move.

## If sync fails
- Bump versions of dev.rikka.hidden:stub / hiddenapibypass to the latest on Maven Central.
- If audiopolicy classes are missing from the stubs, call them via reflection instead.
