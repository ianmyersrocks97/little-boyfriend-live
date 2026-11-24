# Little Boyfriend PWA — physical phone checklist (Ian)

Page: https://mominc.online/little-boyfriend/app/ (or the staging URL you are given). Run once on **iPhone (Safari)** and once on **Android (Chrome)**.
Tick `[x]` and note anything odd. Nothing in the web app has been proven on a real phone yet (all automated proof is desktop Chromium with a fake camera).

## A. First open
- [ ] iPhone: page loads, Coach frame (purple strip lights moving) around a 9:16 window, 5 buttons under it
- [ ] Android: same
- [ ] Nothing sits under the notch / Dynamic Island / status bar; bottom buttons clear of the home bar
- [ ] Camera permission prompt appears; tap Allow; live picture appears (rear camera)
- [ ] The tilt-shift / miniature look is visible and moving smoothly (no stutter)

## B. Permission denial and recovery
- [ ] Deny the camera on first prompt: message "Camera is blocked..." with phone-specific steps and a Retry button; Gallery/Settings still open
- [ ] Allow it in the phone settings (steps in the message), come back, tap Retry: live picture returns without reloading
- [ ] Mic denied: Record still works, toast says the video will be silent

## C. Motion
- [ ] iPhone: first tap asks for Motion & Orientation access; Allow; tilting the phone moves the scene (parallax)
- [ ] iPhone: if you Deny, Settings > Camera > "Enable motion" can ask again (or reload the page); app still works without parallax
- [ ] Android: tilting moves the scene with no prompt

## D. Render stability
- [ ] Run 10 minutes continuously on the live view: no freezing, no black screen, picture stays smooth
- [ ] Note phone temperature after 10 minutes: cool / warm / hot (hot = report): ______
- [ ] Battery % at start ____ and after 10 minutes ____
- [ ] Settings > Diag shows fps (note it): ______ (60 = good, lower is fine if it stepped down quality)

## E. Controls (Coach rail)
- [ ] Frame button: cycles colours, frame metal changes (9 colours), long-press opens Settings > Scene
- [ ] Strip button: Strip -> Strip tint -> Strip off -> back; lights match
- [ ] Gear opens settings; tabs: Look, Motion, Voice, Scene, Camera, Presets, Output, Diag; Close works
- [ ] Look: Intensity, Grain, B&W change the live picture
- [ ] Motion: Extreme 8 Live and the other cadences change the motion rhythm
- [ ] Scene: choose each frame (dollhouse, birdhouse, jar, box); Color button changes the material colour
- [ ] Camera tab: Flip camera works (if the phone has more than one)

## F. Photo
- [ ] Tap Photo: flash, "Photo saved to gallery"
- [ ] Open Gallery: the photo is there and shows the filter (tilt-shift, grain, frame), without buttons or UI in it
- [ ] Share/Export the photo to Photos/Files

## G. Video with processed audio
- [ ] Tap Record: red REC clock counts up; record 10 seconds talking; tap again to stop
- [ ] In Gallery: video plays with the filter and with sound
- [ ] Settings > Voice: turn Miniature Voice ON, record 10 seconds talking: voice is high-pitched (headphones at LOW volume), picture unaffected
- [ ] Voice OFF again: normal voice
- [ ] iPhone: the video saves and plays in Photos (it is .mp4); Android: plays (.webm or .mp4)
- [ ] Record, then switch to another app mid-recording: the part recorded so far is saved (not lost)

## H. Gallery persistence
- [ ] Close the tab / swipe the app away, reopen: photos and videos are still in Gallery
- [ ] Restart the phone, reopen: still there
- [ ] Memory Universe opens from the Gallery and flies

## I. Offline and install
- [ ] Open once online, then airplane mode, close and reopen the page: it still starts (camera and recording work, no network needed)
- [ ] iPhone: Share > Add to Home Screen; Android: menu > Install app (or the Install link in Settings)
- [ ] Open from the home-screen icon: full screen, no browser bar, icon is the Coach housing with purple lights, name "Little Boyfriend"
- [ ] Installed app is also portrait-locked and safe-area correct (nothing under the notch)
- [ ] Installed app: camera permission still works; gallery contents are the same as the browser (iPhone: may be separate, note it)

## J. Background and return
- [ ] Lock the phone for 30 seconds, unlock: live picture comes back by itself
- [ ] Open another app (camera app) for a minute, come back: live picture returns (or the Retry button appears and works)
- [ ] Take a phone call or notification banner while live: afterwards picture resumes
- [ ] Update: after a new version is published, reopen: "New version ready — tap to reload" bar appears; tap it; app reloads on the new version

## K. APK still fine
- [ ] "Android? Get the APK" link (Settings footer) opens https://mominc.online/games/lilboyfriend/
- [ ] The APK download there still installs and runs on Android (camera, record, gallery as before)
- [ ] Installing the web app does not change or replace the APK

Notes / bugs:
