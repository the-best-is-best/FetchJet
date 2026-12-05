# TODO: FetchJet 2.3.0 - ترتيب تنفيذ الخطوات

## المرحلة 1: تجهيز builds للقياس (قبل Step 1)

### 1.1 بناء 2.2.1 من master
- [ ] `.\gradlew.bat :desktopNative:linkReleaseSharedMingwX64 -Pfetchjet.nativeDesktop=true` على الفرع `master`.
- [ ] `.\desktopNative\packaging\build-release.cmd` عشان نخرج portable release.
- [ ] نتأكد إن المجلد الناتج اسمه `build/fetchjet-2.2.1-test/` أو شبيه.

### 1.2 تجهيز fixture للتجربة
- [ ] نختار ملف صغير مباشر (مثلاً من `tools/testserver/` أو أي fixture موجود).
- [ ] نتأكد إن الملف ده متاح على network وبيرد ETag قوي + Range responses صح.

---

## المرحلة 2: قياس الأداء (Step 1 من Windows baseline في PLAN.md)

### Step 1. Compare a small direct file on both builds with cold host tuning
- [ ] نشتغل `build/fetchjet-2.3.0-test/run-test.cmd` مع fixture الصغير.
- [ ] نشتغل build اللي بنهيه دلوقتي (2.2.1) بنفس fixture.
- [ ] نتأكد إن كلا builds هما:
  - على نفس الـ host.
  - نفس الإعدادات (`settings.gradle.kts` أو ملف settings).
  - fresh fixture request key لكل run.
- [ ] نرسل نفس الطلب على كل build ونسجل:
  - completion time (median + spread).
  - first-byte time و merge time.
  - peak memory.
  - active connections.
  - refused requests.
  - final SHA-256 (مهم جداً!).

### معيار النجاح لـ Step 1:
- كلا builds هما يوصلوا لنفس الـ SHA-256.
- الفرق في الوقت و memory قابل للقياس والتكرار.

---

## المرحلة 3: باقي Steps من Windows baseline (بعد نجاح Step 1)

- [ ] Step 2. Large direct file with cold host tuning.
- [ ] Step 3. Large file + maxconn=1 + cold host tuning.
- [ ] Step 4. Same as Step 3 لكن مع host limit اللي اتعلمه من session.

---

## ملاحظات مهمة:

### عن مقارنة 2.2.1 و 2.3.0:
- ROADMAP بيقل إن `master` هو 2.2.1 و `release-2.3.0` هو الفرع الجاي للنشر.
- نحتاج نبني release من `master` عشان نقارنه مع `release-2.3.0`.
- المقارنة دي هتكون على نفس الـ host، نفس الملفات، نفس الإعدادات.

### عن "تسليم طلب المتصفح" و "سلامة الاستئناف":
- قبل ما نبدأ قياس الأداء، ROADMAP بيقل إن هنكمل:
  - تسليم طلب المتصفح (browser handoff).
  - سلامة الاستئناف (resume integrity).
  - استبدال الرابط (link replacement).
- لكن PLAN.md بيقل إن Step 1 هي "Compare a small direct file" مباشرة.
- **قرار:** نبدأ بـ Step 1 أول، ولو لقيت أي issue مع resume/handoff نرجع له بعد.

---

## الخطوة الجاية:

**بناء 2.2.1 من master.**

المطلوب قبل البناء:
- تأكد إن `master` عندنا على commit `540253f` (إصدار 2.2.1).
- تأكد إن `release-2.3.0` عندنا على commit `3d955e7`.

عشان تبني من master:
```powershell
git checkout master
.\gradlew.bat :desktopNative:linkReleaseSharedMingwX64 -Pfetchjet.nativeDesktop=true
.\desktopNative\packaging\build-release.cmd
```

بعد البناء، نتأكد إن المجلد الناتج موجود في `build/`.