# TikTok gate (G0) — status: NOT VERIFIED (needs Ian)

The APK cannot appear as a camera inside the TikTok app. The only supported live route is **direct RTMPS**
with a server URL + stream key that TikTok issues to *your* account.

## Ian's check (2 min, on the account you'll go live from)
1. Open https://livecenter.tiktok.com/producer (LIVE Center → LIVE Producer / streaming software).
2. If it shows a **Server URL** and **Stream key**, route A is available. Don't paste the key into any chat or agent; type it into the app's LIVE dialog only.
3. If there's no option, or it's gaming-only, TikTok LIVE is **blocked** for this content. The app still records locally. No gaming screen-share workaround.

## Before any public test
- Test against the local receiver first (DEVICE_TESTS.md).
- Real TikTok test = Phase 4: only with Ian's explicit go, on the authorized account.
- "SENDING" in the app means bytes are leaving the phone, not that TikTok published the LIVE. Confirm in LIVE Center.
