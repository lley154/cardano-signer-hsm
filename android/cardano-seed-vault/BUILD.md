# Cardano Seed Vault - Build Guide

## Overview

Cardano Seed Vault is an Android app that generates and stores BIP39 mnemonics encrypted in the Android Keystore with biometric protection. It hands the seed to a host machine over **USB Open Accessory** (the same protocol Android Auto uses) for provisioning the [cardano-signer](../../cardano-signer/) container — no Developer Options or USB debugging required at runtime.

## Prerequisites

- **JDK 17** (Temurin recommended)
- **Android SDK** with:
  - Platform SDK 35 (`platforms;android-35`)
  - Build Tools 34.0.0 (`build-tools;34.0.0`)
  - Platform Tools (`platform-tools`)
- **Android device** (minSdk 28 / Android 9.0+) or emulator for instrumented tests. The floor is set by `KeyGenParameterSpec.Builder.setIsStrongBoxBacked(true)`.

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
cd android/cardano-seed-vault
echo "sdk.dir=$ANDROID_HOME" > local.properties
```

Or open the project in **Android Studio**, which handles this automatically.

## Build

### Debug APK

```bash
cd android/cardano-seed-vault
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

### Release APK

```bash
./gradlew assembleRelease
```

Note: Release builds require signing configuration. The default release build enables R8 minification and resource shrinking.

## Deploy to Android Device

> **Developer install vs runtime use:** the steps below are for *developers* who want to build and install the APK from source. They use ADB and require USB debugging. **End users do not need any of this** — once the app is installed (via the Play Store, a sideload, or the steps below), the runtime seed transfer flow uses USB Open Accessory and works without Developer Options.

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
cd android/cardano-seed-vault

# Build and install in one step
./gradlew installDebug
```

The app "Cardano Seed Vault" will appear in your app drawer.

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
| Android version | 9.0+ (API 28+) — required for `setIsStrongBoxBacked` and the AOA flow we rely on |
| Biometric hardware | Fingerprint sensor or face unlock enrolled |
| Biometric enrollment | At least one fingerprint/face must be registered in device settings |
| Screen lock | PIN, pattern, or password must be set (required for biometric) |
| USB | Standard USB connection — USB debugging must be **disabled** for the runtime transfer flow (it composes an `f_adb` interface alongside the AOA accessory and `adbd` interferes with the bulk pipe — `provision_key.py` will time out with `[Errno 110]`). USB debugging is only needed once during install via `./gradlew :app:installDebug`; turn it back off afterwards. |

To check biometric readiness: **Settings > Security > Fingerprint** (must show at least one registered fingerprint).

### Uninstall

```bash
adb uninstall com.seedvault
```

Or long-press the app icon on the device and tap **Uninstall**.

**Warning**: Uninstalling deletes the encrypted mnemonic from the device. Make sure you have a written backup of your 24 words before uninstalling.

## Test

### Unit tests (JVM)

Runs on the local JVM without a device. Includes tests for:
- `Bip39GeneratorTest` - Mnemonic generation, validation, word list
- `KeystoreManagerTest` - AES-256-GCM encrypt/decrypt round-trip
- `SecureStoreTest` (Robolectric) - SharedPreferences persistence
- `FramingTest` - Length-prefixed JSON frame round-trip, EOF, oversize, partial reads
- `AccessoryServerTest` (Robolectric) - AOA wire protocol: hello/ack, get_seed, replay → already_served, bad_request, EOF, mnemonic zeroization, JSON escaping
- `TransferViewModelTest` (Robolectric) - Init-block contract: pending USB accessory must NOT be consumed while state is IDLE (cold-start regression test); null pending is safe; setPassphrase without prior biometric goes to ERROR; cancel() resets state and consumes pending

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
- `AutoNavigateOnAccessoryAttachedTest` - Cold-start auto-navigation: when a USB accessory becomes pending while the user is on Home, jump to Transfer; never bounce from non-Home routes (e.g. mid-setup)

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
app/src/main/java/com/seedvault/
├── SeedVaultApp.kt                 # Application class
├── MainActivity.kt                 # Single-activity Compose host; sets FLAG_SECURE
│                                   # and routes USB_ACCESSORY_ATTACHED/DETACHED intents
├── navigation/
│   └── NavGraph.kt                 # Screen routing and ViewModel wiring
├── crypto/
│   ├── Bip39Generator.kt           # BIP39 mnemonic generation (CharArray)
│   ├── KeystoreManager.kt          # Android Keystore AES-256-GCM with biometric binding
│   ├── SecureStore.kt              # Encrypted blob persistence in SharedPreferences
│   └── accessory/
│       ├── AccessoryServer.kt      # One-shot seed delivery over USB Open Accessory
│       ├── Framing.kt              # Length-prefixed UTF-8 JSON framing (max 64 KiB)
│       └── AccessoryEvents.kt      # Activity ↔ ViewModel bridge for USB intents
├── biometric/
│   └── BiometricHelper.kt          # BiometricPrompt coroutine wrapper
├── ui/
│   ├── theme/                      # Material 3 theme (Color, Type, Theme)
│   ├── components/                 # Reusable UI: WordChip, WordGrid, SecureTextField
│   └── screens/                    # Welcome, MnemonicDisplay, MnemonicConfirm,
│                                   # PassphraseSetup, Home, Transfer
└── viewmodel/
    ├── SetupViewModel.kt           # Mnemonic generation and confirmation flow
    ├── HomeViewModel.kt            # Seed status and deletion
    └── TransferViewModel.kt        # Biometric → passphrase → AOA accessory state machine

app/src/main/res/xml/
└── accessory_filter.xml            # USB accessory match rules (manufacturer/model/version)
```

## Security Notes

- Mnemonics are held as `CharArray` (not `String`) and explicitly zeroized after use
- Android Keystore key prefers StrongBox (dedicated secure element) and falls back to TEE
- Keystore key requires biometric authentication on every use (timeout = 0)
- `FLAG_SECURE` is set on the activity window in `MainActivity.onCreate`, so every screen is protected from screenshots / screen recorders / accessibility-style readers
- `android:allowBackup="false"` prevents seed backup to Google
- The app does **not** request `android.permission.INTERNET` — there is no network code path
- The seed transfer uses USB Open Accessory (AOA), not TCP loopback. The OS routes the bulk endpoints to the app only after the user taps Allow on the app-scoped system consent dialog AND completes the biometric prompt.
- Frame size on the bulk pipe is bounded to 64 KiB to prevent OOM from a buggy or malicious peer.

## Seed Transfer Usage

After installing the app and generating a seed:

> **Before you start:** turn USB debugging back off in Settings → Developer options. It's needed for `installDebug` but interferes with the runtime AOA flow because the gadget composes an `f_adb` interface alongside `f_accessory`, and `adbd` and the bulk pipe contend for USB controller bandwidth. The script will detect ADB in the descriptor and refuse to continue with a clear error if you forget.

1. On the host: plug the phone in via USB, unlock it, and run `python scripts/provision_key.py`. The script drives the AOA handshake, prints a numbered phone-side checklist, then **blocks on a keypress prompt** ("press ENTER to fetch the seed") with no USB I/O happening at all. Take as long as you need.
2. On the phone: tap **Allow** on the system *"Use Cardano Seed Vault with this USB accessory?"* dialog. Do **not** check "Use by default" — you want this prompt to appear every time, so a future malicious cable cannot reuse your last decision.
3. The app launches and auto-navigates from Home directly to the Transfer screen (no manual tap needed). If you happened to be mid-setup, the auto-nav is suppressed so it doesn't clobber mnemonic generation — open the Transfer screen yourself once setup is done.
4. Tap **Authenticate & Transfer** → approve the biometric prompt → enter your passphrase (or leave it empty) → tap **Continue**. The screen now shows "Transferring seed…" — the app has opened the bulk endpoint and is draining the pipe.
5. Return to the host terminal and **press ENTER**. The script immediately writes the hello frame against the already-draining pipe, reads the seed, then delivers it to the signer's unix socket and verifies provisioning.

The reliability mechanism is two parts: (a) the keypress sync, and (b) a *two-phase* AOA session. After the handshake the host immediately drops its USB device handle — **no `claim_interface`** — so there's nothing for Linux USB autosuspend to park during the long human-driven wait. When you press ENTER, the host re-finds the device, claims interface 0, opens the bulk endpoints, and fires the hello frame in a single tight burst (microseconds between claim and write). If the cable genuinely drops during the wait, the post-keypress re-discovery fails with a clear error and you can simply rerun the script. The seed is never written to disk on the host and is zeroized on the phone after delivery.

See the project root README for the full host-side flow.

## Toolchain Versions

| Component | Version |
|---|---|
| Gradle | 8.9 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.20 |
| Compose BOM | 2025.05.00 |
| compileSdk | 35 |
| minSdk | 28 |
| targetSdk | 34 |
| JDK | 17 |
