# Cardano Seed Carrier - Build Guide

## Overview

Cardano Seed Carrier is an Android app that generates and stores BIP39 mnemonics encrypted in the Android Keystore with biometric protection. It serves the seed to a host machine via a one-shot localhost HTTP server for provisioning the [cardano-signer](../../cardano-signer/) container.

## Prerequisites

- **JDK 17** (Temurin recommended)
- **Android SDK** with:
  - Platform SDK 35 (`platforms;android-35`)
  - Build Tools 34.0.0 (`build-tools;34.0.0`)
  - Platform Tools (`platform-tools`)
- **Android device** (minSdk 26 / Android 8.0+) or emulator for instrumented tests

### Install via SDKMAN (Linux/macOS)

```bash
# Install SDKMAN
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"

# Install JDK 17
sdk install java 17.0.13-tem
```

### Install Android SDK (command-line)

```bash
export ANDROID_HOME="$HOME/android-sdk"
mkdir -p "$ANDROID_HOME/cmdline-tools"

# Download command-line tools (Linux)
wget -q "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -O /tmp/cmdtools.zip
unzip -qo /tmp/cmdtools.zip -d "$ANDROID_HOME/cmdline-tools"
mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"

# Accept licenses and install required SDK components
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
  "platforms;android-35" \
  "build-tools;34.0.0" \
  "platform-tools"
```

### Configure SDK path

Create `local.properties` in the project root:

```bash
cd android/cardano-seed-carrier
echo "sdk.dir=$ANDROID_HOME" > local.properties
```

Or open the project in **Android Studio**, which handles this automatically.

## Build

### Debug APK

```bash
cd android/cardano-seed-carrier
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

### Release APK

```bash
./gradlew assembleRelease
```

Note: Release builds require signing configuration. The default release build enables R8 minification and resource shrinking.

## Deploy to Android Device

### 1. Enable Developer Options and USB Debugging

On your Android device:

1. Go to **Settings > About phone**
2. Tap **Build number** 7 times until you see "You are now a developer!"
3. Go back to **Settings > Developer options**
4. Enable **USB debugging**

### 2. Connect via USB

Plug the device into your computer with a USB cable. When prompted on the phone with "Allow USB debugging?", tap **Allow** (check "Always allow from this computer" for convenience).

Verify the connection:

```bash
adb devices
```

You should see output like:

```
List of devices attached
XXXXXXXXXXXXXX    device
```

If it shows `unauthorized` instead of `device`, unplug and replug the cable, then accept the prompt on the phone.

**USB mode**: If the device doesn't appear, pull down the notification shade, tap the USB notification, and select **File Transfer (MTP)** instead of "Charge only".

### 3. Install the debug APK

```bash
cd android/cardano-seed-carrier

# Build and install in one step
./gradlew installDebug
```

The app "Cardano Seed Carrier" will appear in your app drawer.

To build the APK without installing:

```bash
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk

# Install manually
adb install app/build/outputs/apk/debug/app-debug.apk
```

### 4. First launch setup

1. Open the app on the device
2. Tap **Generate New Seed** - a 24-word BIP39 mnemonic is generated
3. **Write down the 24 words** on paper - this is your only backup
4. Check the acknowledgment box and tap **Continue to Verification**
5. Tap the words in the correct order (1-24) to prove you backed them up
6. Optionally enter a **passphrase** (25th word) - this is NOT stored on the device, you must remember it
7. Authenticate with your **fingerprint** to encrypt and store the mnemonic
8. You'll land on the Home screen showing "Seed Securely Stored"

### 5. Device requirements

| Requirement | Details |
|---|---|
| Android version | 8.0+ (API 26+) |
| Biometric hardware | Fingerprint sensor or face unlock enrolled |
| Biometric enrollment | At least one fingerprint/face must be registered in device settings |
| Screen lock | PIN, pattern, or password must be set (required for biometric) |

To check biometric readiness: **Settings > Security > Fingerprint** (must show at least one registered fingerprint).

### Uninstall

```bash
adb uninstall com.seedcarrier
```

Or long-press the app icon on the device and tap **Uninstall**.

**Warning**: Uninstalling deletes the encrypted mnemonic from the device. Make sure you have a written backup of your 24 words before uninstalling.

## Test

### Unit tests (JVM)

Runs on the local JVM without a device. Includes tests for:
- `TokenGeneratorTest` - Token format, uniqueness, URL-safe characters
- `SeedServerTest` - HTTP routing, auth, one-shot behavior, zeroization, timeout
- `KeystoreManagerTest` - AES-256-GCM encrypt/decrypt round-trip
- `SecureStoreTest` (Robolectric) - SharedPreferences persistence
- `Bip39GeneratorTest` - Mnemonic generation, validation, word list

```bash
./gradlew testDebugUnitTest
```

Results: `app/build/reports/tests/testDebugUnitTest/index.html`

### Instrumented tests (device/emulator)

Compose UI tests that run on a connected Android device. Includes tests for:
- `WelcomeScreenTest` - Welcome screen states and navigation
- `MnemonicDisplayScreenTest` - Word display, checkbox, continue button
- `MnemonicConfirmScreenTest` - Word selection, error display, reset
- `PassphraseSetupScreenTest` - Field display, store/skip actions
- `HomeScreenTest` - Status display, transfer, delete confirmation
- `TransferScreenTest` - All transfer states (idle, biometric, passphrase, serving, complete, error)

```bash
# Connect device via USB with USB debugging enabled
adb devices   # Should show your device as "device"

./gradlew connectedAndroidTest
```

Results: `app/build/reports/androidTests/connected/debug/index.html`

### Run all tests

```bash
./gradlew testDebugUnitTest connectedAndroidTest
```

## Project Structure

```
app/src/main/java/com/seedcarrier/
├── SeedCarrierApp.kt              # Application class
├── MainActivity.kt                 # Single-activity Compose host
├── navigation/
│   └── NavGraph.kt                 # Screen routing and ViewModel wiring
├── crypto/
│   ├── Bip39Generator.kt          # BIP39 mnemonic generation (CharArray)
│   ├── KeystoreManager.kt         # Android Keystore AES-256-GCM with biometric binding
│   └── SecureStore.kt             # Encrypted blob persistence in SharedPreferences
├── biometric/
│   └── BiometricHelper.kt         # BiometricPrompt coroutine wrapper
├── server/
│   ├── SeedServer.kt              # NanoHTTPD one-shot localhost server on port 8730
│   └── TokenGenerator.kt          # 256-bit SecureRandom token generation
├── ui/
│   ├── theme/                      # Material 3 theme (Color, Type, Theme)
│   ├── components/                 # Reusable UI: WordChip, WordGrid, SecureTextField
│   └── screens/                    # Welcome, MnemonicDisplay, MnemonicConfirm,
│                                   # PassphraseSetup, Home, Transfer
└── viewmodel/
    ├── SetupViewModel.kt           # Mnemonic generation and confirmation flow
    ├── HomeViewModel.kt            # Seed status and deletion
    └── TransferViewModel.kt        # Biometric → passphrase → server state machine
```

## Security Notes

- Mnemonics are held as `CharArray` (not `String`) and explicitly zeroized after use
- Android Keystore key requires biometric authentication on every use (timeout = 0)
- `FLAG_SECURE` blocks screenshots on mnemonic display and transfer screens
- `android:allowBackup="false"` prevents seed backup to Google
- Network security config restricts cleartext HTTP to `127.0.0.1` only
- NanoHTTPD binds to `127.0.0.1:8730` (localhost only, not reachable externally)
- Bearer token uses constant-time comparison (`MessageDigest.isEqual`)
- Server serves exactly once (atomic one-shot), then auto-stops

## Seed Transfer Usage

After installing the app and generating a seed:

```bash
# 1. On the app: tap "Start Seed Transfer", authenticate with biometric,
#    enter passphrase, and note the displayed token

# 2. On the host machine:
adb forward tcp:8730 tcp:8730

# 3. Fetch the seed and provision the signer container:
curl -s -H "Authorization: Bearer <TOKEN>" http://127.0.0.1:8730/seed | \
  curl -s -X POST -H "Content-Type: application/json" \
    -d @- http://localhost:8932/provision
```

## Toolchain Versions

| Component | Version |
|---|---|
| Gradle | 8.9 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.20 |
| Compose BOM | 2025.05.00 |
| compileSdk | 35 |
| minSdk | 26 |
| targetSdk | 34 |
| JDK | 17 |
