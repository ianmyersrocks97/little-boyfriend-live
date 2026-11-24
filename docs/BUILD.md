# Build

Requirements: JDK 17+ (built with Temurin 21), Android SDK platform 37 + build-tools 36.0.0.

```bat
set JAVA_HOME=C:\myr5-work\world-bake\tools\jdk-21.0.12.1+1
rem local.properties:  sdk.dir=D\:\\Tools\\Android
gradlew.bat testDebugUnitTest assembleDebug   & rem app\build\outputs\apk\debug\app-debug.apk
gradlew.bat assembleRelease                   & rem unsigned, R8 + log stripping
```
Install: `adb install -r app\build\outputs\apk\debug\app-debug.apk`

## Release signing (keystore OUTSIDE the repo)
```bat
keytool -genkeypair -v -keystore D:\Keys\lbf-release.jks -alias lbf -keyalg RSA -keysize 4096 -validity 10000
D:\Tools\Android\build-tools\36.0.0\apksigner.bat sign --ks D:\Keys\lbf-release.jks --out lbf-release.apk app\build\outputs\apk\release\app-release-unsigned.apk
D:\Tools\Android\build-tools\36.0.0\apksigner.bat verify --verbose --print-certs lbf-release.apk
certutil -hashfile lbf-release.apk SHA256
```
The Gradle daemon plus the emulator together can run out of RAM; use `--no-daemon` if the daemon dies.
