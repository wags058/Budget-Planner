# Budget Planner for Android

Requires Android 7.0 (API 24) or later. Built against Android SDK 35.

## Build

Install Android platform 35, compatible Android build tools, Java, and the Eclipse ECJ compiler (3.40.0). Set `ANDROID_JAR` to the platform jar, `BUILD_TOOLS` to the build-tools directory, and `ECJ_JAR` to the compiler jar. Create your own signing key with alias `budget-planner` and store it outside the repository. Set `SIGNING_KEY` to its location and `SIGNING_PASSWORD` in your environment.

Run `bash build.sh`. The signed APK is written to `out/Budget Planner.apk`.

## Use

Install the APK. Copy the empty example JSON from the repository root into your own Google Drive folder as `budget-data.json`. Tap **Connect Google Drive**, select that file, and grant read/write access. A desktop installation can use the same JSON file in Google Drive for desktop.

For future builds, increase the version code/name and sign with the same key. Upload the new APK to your own Drive and link it through **Update**. Android's installer verifies the update and prompts for approval. The public Android package uses a generic identifier and its own signing key.
