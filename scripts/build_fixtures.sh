#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_TOOLS="/opt/android/sdk/build-tools/36.0.0"
PLATFORM_JAR="/opt/android/sdk/platforms/android-36/android.jar"
AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

WORK="$ROOT_DIR/.tmp-fixtures"
TEST_OUT="$ROOT_DIR/app/src/test/resources/fixtures"
ASSET_OUT="$ROOT_DIR/app/src/main/assets/selftest"
KEYSTORE="$ROOT_DIR/debug.keystore"

rm -rf "$WORK"
mkdir -p "$WORK" "$TEST_OUT" "$ASSET_OUT"

if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

# ── 1. Compile tiny real Java classes to DEX with d8 ──────────────────────────
mkdir -p "$WORK/java/com/demo/notes" "$WORK/classes" "$WORK/dex_base" "$WORK/dex_feat"
cat > "$WORK/java/com/demo/notes/MainActivity.java" <<'EOF'
package com.demo.notes;
public class MainActivity {
    public static final String AUTH = "com.demo.notes.provider";
    public static final String TAG = "NotesSampleApp";
}
EOF
cat > "$WORK/java/com/demo/notes/ExtraFeature.java" <<'EOF'
package com.demo.notes;
public class ExtraFeature {
    public static final String FEATURE = "notes_extra_feature";
}
EOF
javac --release 11 -d "$WORK/classes" "$WORK/java/com/demo/notes/MainActivity.java" "$WORK/java/com/demo/notes/ExtraFeature.java"
"$D8" --min-api 24 --output "$WORK/dex_base" "$WORK/classes/com/demo/notes/MainActivity.class"
"$D8" --min-api 24 --output "$WORK/dex_feat" "$WORK/classes/com/demo/notes/ExtraFeature.class"

# ── 2. Build real minimal ELF64 arm64 .so files (16KB aligned & 4KB aligned) ─
python3 - "$WORK/libdemo_16k.so" "$WORK/libdemo_4k.so" <<'PYEOF'
import struct, sys

def make_elf64(path, p_align):
    # Minimal valid ELF64 header (64B) + 1 PT_LOAD program header (56B) padded to 4096B
    e_ident = b'\x7fELF' + bytes([2, 1, 1, 0]) + bytes(8) # 64-bit, LE, v1
    ehdr = struct.pack('<16sHHIQQQIHHHHHH',
        e_ident, 3, 183, 1, 0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
    phdr = struct.pack('<IIQQQQQQ',
        1, 5, 0, 0, 0, 128, 128, p_align)
    data = ehdr + phdr + b'\x00' * (512 - len(ehdr) - len(phdr))
    with open(path, 'wb') as f:
        f.write(data)

make_elf64(sys.argv[1], 0x4000) # 16384 = 16KB
make_elf64(sys.argv[2], 0x1000) # 4096 = 4KB
PYEOF

# ── 3. Generate valid raster PNG icons & vector/adaptive drawables ────────────
mkdir -p "$WORK/res_base/values" "$WORK/res_base/values-ar" "$WORK/res_base/drawable" \
         "$WORK/res_base/mipmap-xxhdpi" "$WORK/res_base/mipmap-anydpi-v26" "$WORK/res_base/xml"

python3 - "$WORK/res_base/mipmap-xxhdpi/ic_launcher.png" "$WORK/res_base/mipmap-xxhdpi/ic_launcher_round.png" <<'PYEOF'
import struct, zlib, sys

def write_png(path, w, h, rgba):
    raw = bytearray()
    row = b'\x00' + rgba * w
    for _ in range(h):
        raw.extend(row)
    def chunk(tag, data):
        return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data) & 0xffffffff)
    ihdr = struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw))
    with open(path, 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', ihdr) + chunk(b'IDAT', idat) + chunk(b'IEND', b''))

write_png(sys.argv[1], 48, 48, bytes([0x22, 0xD3, 0xEE, 0xFF]))
write_png(sys.argv[2], 48, 48, bytes([0x8B, 0x5C, 0xF6, 0xFF]))
PYEOF

cat > "$WORK/res_base/values/strings.xml" <<'EOF'
<resources>
    <string name="app_name">Notes Sample</string>
    <string name="launcher_title">Notes Launcher</string>
    <string name="alias_title">Notes Quick Alias</string>
    <color name="ic_bg">#121A3E</color>
</resources>
EOF

cat > "$WORK/res_base/values-ar/strings.xml" <<'EOF'
<resources>
    <string name="app_name">نموذج الملاحظات</string>
    <string name="launcher_title">مشغل الملاحظات</string>
</resources>
EOF

cat > "$WORK/res_base/drawable/ic_fg.xml" <<'EOF'
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:fillColor="#FFFFFF" android:pathData="M34,34h40v40h-40z"/>
</vector>
EOF

cat > "$WORK/res_base/mipmap-anydpi-v26/ic_launcher.xml" <<'EOF'
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_bg"/>
    <foreground android:drawable="@drawable/ic_fg"/>
</adaptive-icon>
EOF

cat > "$WORK/res_base/mipmap-anydpi-v26/ic_launcher_round.xml" <<'EOF'
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_bg"/>
    <foreground android:drawable="@drawable/ic_fg"/>
</adaptive-icon>
EOF

cat > "$WORK/res_base/xml/file_paths.xml" <<'EOF'
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <files-path name="notes" path="com.demo.notes/exports/" />
</paths>
EOF

cat > "$WORK/AndroidManifest_base.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.demo.notes"
    android:versionCode="42"
    android:versionName="4.2.0"
    android:sharedUserId="com.demo.shared">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35" />

    <permission-group android:name="org.shared.group.NOTES" android:label="@string/app_name" />
    <permission
        android:name="org.shared.permission.READ_VAULT"
        android:permissionGroup="org.shared.group.NOTES"
        android:protectionLevel="signature" />
    <uses-permission android:name="android.permission.CAMERA" />
    <uses-permission android:name="org.shared.permission.READ_VAULT" />
    <uses-permission-sdk-23 android:name="android.permission.POST_NOTIFICATIONS" />

    <instrumentation
        android:name=".NotesInstrumentation"
        android:targetPackage="com.demo.notes" />

    <application
        android:label="@string/app_name"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:backupAgent=".NotesBackupAgent"
        android:manageSpaceActivity=".ManageSpaceActivity"
        android:process=":app"
        android:taskAffinity="com.demo.notes.main">

        <activity
            android:name=".MainActivity"
            android:label="@string/launcher_title"
            android:parentActivityName=".RootActivity"
            android:process=":ui"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <activity-alias
            android:name=".AliasLauncher"
            android:targetActivity=".MainActivity"
            android:label="@string/alias_title"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity-alias>

        <provider
            android:name=".NotesProvider"
            android:authorities="com.demo.notes.provider;shared.notes.auth"
            android:permission="org.shared.permission.READ_VAULT"
            android:exported="false">
            <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths" />
        </provider>

        <meta-data android:name="com.android.vending.splits.required" android:value="true" />
        <meta-data android:name="com.android.vending.derived.apk.id" android:value="99" />
    </application>
</manifest>
EOF

"$AAPT2" compile --dir "$WORK/res_base" -o "$WORK/res_base.zip"
"$AAPT2" link \
  --manifest "$WORK/AndroidManifest_base.xml" \
  -I "$PLATFORM_JAR" \
  -o "$WORK/base_linked.apk" \
  "$WORK/res_base.zip" \
  --min-sdk-version 24 \
  --target-sdk-version 35

python3 - "$WORK/base_linked.apk" "$WORK/dex_base/classes.dex" "$WORK/libdemo_16k.so" "$WORK/sample_universal_raw.apk" <<'PYEOF'
import zipfile, sys

with zipfile.ZipFile(sys.argv[1], 'r') as zin, zipfile.ZipFile(sys.argv[4], 'w') as zout:
    for info in zin.infolist():
        data = zin.read(info.filename)
        zi = zipfile.ZipInfo(info.filename)
        zi.compress_type = zipfile.ZIP_STORED if info.filename == "resources.arsc" else zipfile.ZIP_DEFLATED
        zout.writestr(zi, data)
    with open(sys.argv[2], 'rb') as f:
        zout.writestr("classes.dex", f.read(), zipfile.ZIP_DEFLATED)
    with open(sys.argv[3], 'rb') as f:
        zi = zipfile.ZipInfo("lib/arm64-v8a/libdemo.so")
        zi.compress_type = zipfile.ZIP_STORED
        zout.writestr(zi, f.read())
    zout.writestr("META-INF/services/com.demo.notes.Plugin", b"com.demo.notes.MainActivity\n", zipfile.ZIP_DEFLATED)
PYEOF

"$ZIPALIGN" -P 16 -f 4 "$WORK/sample_universal_raw.apk" "$WORK/sample_universal_aligned.apk"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --ks-key-alias androiddebugkey \
  --key-pass pass:android \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$TEST_OUT/sample_universal.apk" \
  "$WORK/sample_universal_aligned.apk"

# Also copy lightweight copy to assets/selftest/sample_app.apk
cp "$TEST_OUT/sample_universal.apk" "$ASSET_OUT/sample_app.apk"

# ── 4. Build real Split Bundle (base + arm64 config + feature split with ARSC & DEX) ──
cat > "$WORK/AndroidManifest_split_base.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.demo.notes"
    android:versionCode="42"
    android:versionName="4.2.0"
    android:isSplitRequired="true">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35" />
    <application
        android:label="@string/app_name"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round">
        <activity android:name=".MainActivity" android:label="@string/launcher_title" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <meta-data android:name="com.android.vending.splits.required" android:value="true" />
        <meta-data android:name="com.android.vending.derived.apk.id" android:value="12" />
    </application>
</manifest>
EOF

"$AAPT2" link \
  --manifest "$WORK/AndroidManifest_split_base.xml" \
  -I "$PLATFORM_JAR" \
  -o "$WORK/split_base_linked.apk" \
  "$WORK/res_base.zip"

python3 - "$WORK/split_base_linked.apk" "$WORK/dex_base/classes.dex" "$WORK/split_base_raw.apk" <<'PYEOF'
import zipfile, sys
with zipfile.ZipFile(sys.argv[1], 'r') as zin, zipfile.ZipFile(sys.argv[3], 'w') as zout:
    for info in zin.infolist():
        zi = zipfile.ZipInfo(info.filename)
        zi.compress_type = zipfile.ZIP_STORED if info.filename == "resources.arsc" else zipfile.ZIP_DEFLATED
        zout.writestr(zi, zin.read(info.filename))
    with open(sys.argv[2], 'rb') as f:
        zout.writestr("classes.dex", f.read(), zipfile.ZIP_DEFLATED)
    zout.writestr("META-INF/services/com.demo.notes.Plugin", b"com.demo.notes.MainActivity\n", zipfile.ZIP_DEFLATED)
PYEOF
"$ZIPALIGN" -P 16 -f 4 "$WORK/split_base_raw.apk" "$WORK/split_base_aligned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
  --out "$WORK/base-master.apk" "$WORK/split_base_aligned.apk"

# Config ABI split (split="config.arm64_v8a")
cat > "$WORK/AndroidManifest_split_abi.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.demo.notes"
    android:versionCode="42"
    split="config.arm64_v8a"
    android:isFeatureSplit="false">
    <uses-sdk android:minSdkVersion="24" />
    <application android:hasCode="false" />
</manifest>
EOF
"$AAPT2" link --manifest "$WORK/AndroidManifest_split_abi.xml" -I "$PLATFORM_JAR" -o "$WORK/split_abi_linked.apk"
python3 - "$WORK/split_abi_linked.apk" "$WORK/libdemo_16k.so" "$WORK/split_abi_raw.apk" <<'PYEOF'
import zipfile, sys
with zipfile.ZipFile(sys.argv[1], 'r') as zin, zipfile.ZipFile(sys.argv[3], 'w') as zout:
    for info in zin.infolist():
        zout.writestr(info, zin.read(info.filename))
    with open(sys.argv[2], 'rb') as f:
        zi = zipfile.ZipInfo("lib/arm64-v8a/libdemo.so")
        zi.compress_type = zipfile.ZIP_STORED
        zout.writestr(zi, f.read())
PYEOF
"$ZIPALIGN" -P 16 -f 4 "$WORK/split_abi_raw.apk" "$WORK/split_abi_aligned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
  --out "$WORK/split_config.arm64_v8a.apk" "$WORK/split_abi_aligned.apk"

# Feature split with its own resource + DEX + <activity>
mkdir -p "$WORK/res_feat/values"
cat > "$WORK/res_feat/values/strings.xml" <<'EOF'
<resources>
    <string name="feature_extra_title">Extra Feature</string>
</resources>
EOF
cat > "$WORK/AndroidManifest_split_feat.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.demo.notes"
    android:versionCode="42"
    split="extra_feature"
    android:isFeatureSplit="true">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35" />
    <application>
        <activity android:name="com.demo.notes.ExtraFeatureActivity" android:label="@string/feature_extra_title" android:exported="false" />
    </application>
</manifest>
EOF
"$AAPT2" compile --dir "$WORK/res_feat" -o "$WORK/res_feat.zip"
"$AAPT2" link --manifest "$WORK/AndroidManifest_split_feat.xml" -I "$PLATFORM_JAR" --package-id 0x80 -o "$WORK/split_feat_linked.apk" "$WORK/res_feat.zip"
python3 - "$WORK/split_feat_linked.apk" "$WORK/dex_feat/classes.dex" "$WORK/split_feat_raw.apk" <<'PYEOF'
import zipfile, sys
with zipfile.ZipFile(sys.argv[1], 'r') as zin, zipfile.ZipFile(sys.argv[3], 'w') as zout:
    for info in zin.infolist():
        zi = zipfile.ZipInfo(info.filename)
        zi.compress_type = zipfile.ZIP_STORED if info.filename == "resources.arsc" else zipfile.ZIP_DEFLATED
        zout.writestr(zi, zin.read(info.filename))
    with open(sys.argv[2], 'rb') as f:
        zout.writestr("classes.dex", f.read(), zipfile.ZIP_DEFLATED)
PYEOF
"$ZIPALIGN" -P 16 -f 4 "$WORK/split_feat_raw.apk" "$WORK/split_feat_aligned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
  --out "$WORK/extra_feature.apk" "$WORK/split_feat_aligned.apk"

# Pack bundletool-style .apks (splits/ folder!) and XAPK (manifest.json!)
python3 - "$WORK" "$TEST_OUT/sample_bundle.apks" "$TEST_OUT/sample_bundle.xapk" "$ASSET_OUT/sample_splits.apks" <<'PYEOF'
import zipfile, json, os, sys

work, out_apks, out_xapk, out_asset_apks = sys.argv[1:5]
with zipfile.ZipFile(out_apks, 'w') as z:
    z.write(os.path.join(work, "base-master.apk"), "splits/base-master.apk")
    z.write(os.path.join(work, "split_config.arm64_v8a.apk"), "splits/base-arm64_v8a.apk")
    z.write(os.path.join(work, "extra_feature.apk"), "splits/extra_feature-master.apk")
    # Also include a nested unused standalone to test ArchiveDetector/SplitMerger distinction
    z.writestr("toc.pb", b"\x08\x01")

with zipfile.ZipFile(out_asset_apks, 'w') as z:
    z.write(os.path.join(work, "base-master.apk"), "splits/base-master.apk")
    z.write(os.path.join(work, "split_config.arm64_v8a.apk"), "splits/base-arm64_v8a.apk")

xapk_manifest = {
    "xapk_version": 2,
    "package_name": "com.demo.notes",
    "name": "Notes Sample",
    "version_code": "42",
    "version_name": "4.2.0",
    "split_apks": [
        {"file": "com.demo.notes.apk", "id": "base"},
        {"file": "config.arm64_v8a.apk", "id": "config.arm64_v8a"}
    ]
}
with zipfile.ZipFile(out_xapk, 'w') as z:
    z.write(os.path.join(work, "base-master.apk"), "com.demo.notes.apk")
    z.write(os.path.join(work, "split_config.arm64_v8a.apk"), "config.arm64_v8a.apk")
    z.writestr("manifest.json", json.dumps(xapk_manifest, indent=2))
PYEOF

# Also create unaligned 4KB ELF fixture for ELF alignment check
python3 - "$WORK/sample_universal_raw.apk" "$WORK/libdemo_4k.so" "$TEST_OUT/sample_elf4k.apk" <<'PYEOF'
import zipfile, sys
with zipfile.ZipFile(sys.argv[1], 'r') as zin, zipfile.ZipFile(sys.argv[3], 'w') as zout:
    for info in zin.infolist():
        if info.filename == "lib/arm64-v8a/libdemo.so":
            with open(sys.argv[2], 'rb') as f:
                zi = zipfile.ZipInfo("lib/arm64-v8a/libdemo.so")
                zi.compress_type = zipfile.ZIP_STORED
                zout.writestr(zi, f.read())
        else:
            zout.writestr(info, zin.read(info.filename))
PYEOF

rm -rf "$WORK"
echo "Fixtures built successfully in:"
ls -lh "$TEST_OUT" "$ASSET_OUT"
