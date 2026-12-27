# Android build runbook

Run these commands in PowerShell from the repository root. Each new PowerShell
window needs this first:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:Path += ";$env:LOCALAPPDATA\Android\Sdk\platform-tools"
```

Release builds always use the production API. They ignore the API address in
`local.properties`.

## One-time setup

Create the signing key and choose a password (letters and digits):

```powershell
mkdir C:\keys
& "$env:JAVA_HOME\bin\keytool" -genkeypair -keystore C:\keys\leaseting-parking-terminal.jks -alias parking-terminal -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Leaseting"
```

Create `keystore.properties` in the repository root. Git ignores it. Use `/` in
the path:

```properties
storeFile=C:/keys/leaseting-parking-terminal.jks
storePassword=your-password
```

**Back up the `.jks` file and its password** in the team's password manager.
Android only accepts an update signed with the same key. If the key is lost, the
app has to be uninstalled from every handheld before a new version installs.
This repository is public, so never commit either one.

Sign in to GitHub:

```powershell
gh auth login
```

## Release a new version

1. In `app/build.gradle.kts`, add 1 to `versionCode` and raise `versionName`.
   Commit and push. Skip this for the first release.

2. Run the tests and build the APK:

   ```powershell
   .\gradlew testDebugUnitTest assembleRelease
   ```

3. Install it on an H10S, sign in, and check that the app opens normally:

   ```powershell
   adb install -r app\build\outputs\apk\release\leaseting-parking-terminal-release.apk
   ```

   `INSTALL_FAILED_UPDATE_INCOMPATIBLE` means a debug build is installed. Remove
   it with `adb uninstall com.leaseting.parkingterminal`, then try again.

4. Publish it. Change the version and the notes:

   ```powershell
   gh release create v1.0 app\build\outputs\apk\release\leaseting-parking-terminal-release.apk --title "Parking Terminal 1.0" --notes "First release"
   ```

The download button on <https://docs.leaseting.com/parking-terminal> always gets
the latest release, so the docs need no change. Don't rename the APK: the button
looks for that exact file name.
