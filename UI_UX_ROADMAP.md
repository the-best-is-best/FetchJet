# خارطة تطوير واجهات FetchJet

مراجعة سورس ٣ ديسمبر ٢٠٢٦، واتحدّثت الأولويات ١٧ ديسمبر ٢٠٢٦. خط الأساس هو 2.3.0 المنشور، والشغل الحالي على فرع `release-2.4.0`. تطبيق Windows وLinux وmacOS بيستخدم Slint مع C++ host وKotlin/Native. SwiftUI هو واجهة iPhone وiPad. مشروع Xcode الحالي بيستهدف iOS وiOS Simulator، وMac Catalyst مقفول. تشغيل نسخة iOS على Mac يفيد كاختبار إضافي، وبناء macOS الرسمي له مسار Slint مستقل. Android بيستخدم Jetpack Compose.

الملاحظات الجاية مبنية على الكود ومكوّنات الشاشات ومسارات عرضها. البنود المكتوب فيها «راجع» محتاجة تجربة فعلية قبل اعتبارها عيب. مرجع الألوان والتفاعل هو [DESIGN_GUIDELINES.md](DESIGN_GUIDELINES.md)، ومعاه قواعد الإتاحة والتركيز والرجوع واستقرار التخطيط من مهارة `ui-ux-pro-max`.

## أولوية الـroadmaps الحالية

| الأولوية | الارتباط بخطة الإصدار |
| --- | --- |
| 2.3.0 | منشور وخلص. أي إصلاح عاجل بعده يبقى إصدار تصحيحي منفصل عند الحاجة. |
| 2.4.0 P0 | تسليم طلب المتصفح مرة واحدة حتى لو الرد اتأخر أو ضاع، وبعده سلامة الاستئناف والقطع عند تغيّر الـETag أو تلف الـmanifest. واجهة حالة الطلب تعتمد على القرار المسجل من مسار التسليم، وأي فقد ملفات قابل لإعادة الإنتاج يتصلح بأولوية. |
| 2.4.0 P1 | لصق رابط بديل للمهمة الحالية بعد سلامة الاستئناف، ثم إعادة التقاطه من المتصفح بعد تثبيت التسليم والاستبدال، ثم قياسات الأداء على سيرفرات مقيّدة قبل أي ضبط اتصالات جديد. |
| 2.4.0 قوائم | قوائم انتظار باسم وعضوية وترتيب ثابتين، وحدود تزامن مستقلة لكل قائمة، وسقف تنزيل عام، وجدولة تشغيل وإيقاف لكل قائمة. تبدأ بعد بوابة الاعتمادية P0. |
| مراحل المتصفح | الأساس اللي اتبنى في 2.3.0 هو التسليم والتعافي والرجوع للصفحة والتمرير. نقل المدخل لـ«إضافة تحميل» يتبني على الأساس ده. التبويبات والتاريخ والمفضلة والخصوصية ليها مراحل في الخطة المشتركة وميعادها يتحدد بعد اختبار الأساس. |
| 2.5.0 | Hugging Face للنماذج العامة، اختيار نسخة أو quantization، تجميع الملفات وإظهار التحقق لو الـSHA-256 متاح. مؤجل لحد ما يتقرر بعد 2.4.0. |

المراجع بالترتيب [خطة الإصدارات المشتركة](.dev/docs/final-roadmap.md)، [ترتيب تنفيذ الاعتمادية](ROADMAP-2.4.0.md#implementation-order)، [قوائم الانتظار](ROADMAP-2.4.0.md#240-queue-scope). تحسينات الشكل المستقلة تتنفذ بعد بوابات الاعتمادية أو في دفعات صغيرة مع عزل اختباراتها عن الإصلاحات الحرجة.

## جرد الشاشات

اختصارات المسارات في الجرد والخطة

- **D/** = `desktopNative/ui/`.
- **I/** = `iosApp/iosApp/SwiftUI/`.
- **A/** = `androidUi/src/commonMain/kotlin/com/michelle/raouf/fetch_jet/`.
- **AN/** = `androidUi/src/androidMain/kotlin/com/michelle/raouf/fetch_jet/`.

### Desktop · Slint على Windows وLinux وmacOS

| الشاشة | الملفات والملاحظة |
| --- | --- |
| الرئيسية والتنقل والبحث | D/app.slint وD/layout/TopBar.slint وD/layout/Sidebar.slint وD/layout/Rail.slint وD/layout/StatusBar.slint. الواجهة بتغيّر طريقة عرض التفاصيل حسب العرض. راجع وصول الكيبورد للإضافة والفلاتر عند الانتقال للشريط الضيق. |
| قائمة التحميلات والصفوف والمجموعات | D/pages/Tasks/Page.slint وD/pages/Tasks/components/TaskRow.slint. التقدّم والسرعة موجودين. راجع ثبات أعمدة الأرقام مع التحديث وإتاحة الاسم العربي الطويل من الكيبورد. |
| تفاصيل التحميل | D/pages/Details/Page.slint وD/app.slint. لوحة أو sheet حسب المساحة. افحص وضوح الخطأ والإجراء وقراءة القطع والتورنت مع العرض الضيق. |
| إضافة رابط | D/pages/AddDownload/Page.slint. الحقل فيه لصق وإعدادات الجدولة والاتصالات ظاهرة ضمن النموذج. كثرة الحقول تستاهل ترتيب حسب الأولوية مع إبقاء الإعدادات النشطة واضحة. |
| ميديا وجودات وترجمات وPlaylist | D/pages/AddDownload/components/Media.slint. راجع تمييز اختيار الجودة والحجم المجهول، والاختيار المتعدد، وحالة فشل الفحص. |
| روابط متعددة وGrabber | D/pages/AddDownload/components/Links.slint. راجع وضوح عدد المختار ونتيجة محاولة كل صف مع القائمة الطويلة. |
| إضافة تورنت | D/pages/AddDownload/components/Torrent.slint. راجع الفرق بين جلب البيانات، صفر ملفات مختارة، وخطأ تحميل البيانات. |
| الإعدادات | D/pages/Settings/Page.slint. راجع التسلسل داخل الأقسام، والوحدات، وحالة الحفظ أو التطبيق في الشبكة والسرعة والمجلدات والإعدادات المتقدمة. |
| الأجهزة والإقران | D/pages/Devices/Page.slint. راجع تمييز البحث والانتظار والرفض من غير فقد اختيار الملف أو الجهاز. |
| الاختصارات | D/pages/Shortcuts/Page.slint. راجع الوصول من الكيبورد وإظهار مفاتيح النظام المناسبة. |
| التحديث | D/pages/Update/Page.slint. راجع الفرق بين فحص الإصدار وتنزيله وتثبيته والفشل. |
| التأكيدات والأخطاء | D/pages/ChoiceDialogs/Page.slint وD/components/Alerts.slint. راجع عودة التركيز، والإلغاء، والفصل بين حذف المهمة وحذف الملف. |
| المشغل | D/pages/Player/Page.slint. راجع الوصول لشريط الزمن والطابور والترجمات من الكيبورد، وثبات الموضع مع فتح وإغلاق الألواح. |
| قارئ PDF | D/pages/PdfReader/Page.slint. راجع إعلان رقم الصفحة والتكبير، والوصول لإعادة المحاولة والفتح الخارجي. |
| ضغط الصوت | D/pages/AudioCompress/Page.slint. راجع وضوح حجم الهدف وحالات المعالجة واسم الناتج. |
| قص الفيديو | D/pages/VideoCut/Page.slint. راجع إدخال البداية والنهاية بالكيبورد بجانب السحب، وإظهار سبب النطاق المرفوض. |
| دمج الفيديو | D/pages/VideoMerge/Page.slint. راجع ترتيب المصادر ببديل للسحب وفصل مرحلة التحضير عن التصدير. |
| تنزيل الترجمات | D/pages/Subtitles/Page.slint. راجع تمييز اللغة والمصدر والاختيار وحالة تعذّر التنزيل. |

### Android · Jetpack Compose

| الشاشة | الملفات والملاحظة |
| --- | --- |
| الرئيسية والبحث والفلاتر | A/App.kt وHomeNavigation.kt وui/AddFab.kt. اختبر ترتيب التركيز وبقاء زر الإضافة متاح مع الكيبورد والاتجاهين. |
| قائمة التحميلات والتحديد والمجموعات | A/TaskList.kt وui/TaskRows.kt وTaskRowMenu.kt وPlaylistGroupUi.kt. راجع بديل ظاهر للضغط المطوّل وثبات التمرير أثناء تحديث السرعات. |
| تفاصيل التحميل والقطع والتورنت | A/TaskDetails.kt وui/PiecesBar.kt وTorrentDetailsSection.kt. راجع قراءة السرعة وحالة الخطأ ووصف القطع من TalkBack. |
| إضافة رابط وميديا وPlaylist وتورنت وروابط متعددة | A/ui/AddDownloadModalDialog.kt وAddDownloadSections.kt وAddDownloadMedia.kt وAddDownloadLinkList.kt وAddDownloadTorrent.kt وAudioConvertSection.kt وPlaylistScheduleUi.kt. زر اللصق بيستخدم emoji. راجع ظهور الحقل وخطأ الفحص والإجراء الرئيسي فوق الكيبورد والاختيارات الكتيرة مع تكبير الخط. |
| المزيد والمتصفح | A/SettingsContent.kt وui/MorePage.kt وAN/ui/InAppBrowser.android.kt. مدخل المتصفح في المزيد. الالتقاط بيرسل الطلب ويقفل المتصفح، ورجوع النظام يمشي في تاريخ الصفحة أولًا. |
| إعدادات عامة وتنزيلات وسرعة وملفات وأجهزة وتورنت وإضافة المتصفح | A/ui/FdmSettingsPanel.kt وSettingsPages.kt وBrowserInstallSection.kt وSpeedPresetUi.kt وTrafficLimitSelector.kt. راجع كثافة الأقسام وإظهار القيم والوحدات والفرق بين توفر الإضافة وحالة اتصالها. |
| الشبكة وأدوات الميديا والتقرير والتحديث | A/ui/NetworkSettingsUi.kt وSettingsMediaToolsPage.kt وSettingsReportPage.kt وUpdateUi.kt. راجع خطأ البروكسي، حالة جاهزية الأدوات، وحدات التقرير، وتنزيل التحديث. راجع ظهور التقرير حسب إعدادات المنتج. |
| اختيار المجلد والجدولة والطابور وما بعد الانتهاء | A/ui/DirectoryPickerDialog.kt وTimeRangePickerDialog.kt وQueueUi.kt وWhenDoneUi.kt. راجع عرض المسار كاملًا عند الطلب، وإظهار الحدود المختارة والأوقات غير الصالحة. |
| الملفات المخفية والحماية | A/ui/HiddenUi.kt وPatternPad.kt وAN/ui/SecureWindow.android.kt. راجع الإتاحة لمسار الاستعادة مع الحفاظ على الحماية الحالية. |
| إرسال للأجهزة وتسجيل دخول المواقع | A/ui/DeviceSendDialog.kt وAN/ui/SiteSignIn.android.kt. راجع توضيح الفرق بين انتظار اتصال الجهاز وانتظار تسجيل الدخول. |
| تنبيهات وصلاحيات وحذف وملف مفقود واختصارات | A/HomeDialogs.kt وui/RemoveConfirmationDialog.kt وDuplicateDownloadDialog.kt وFileOverwriteDialog.kt وMissingFileDialog.kt وShortcutsDialog.kt وStartupUi.kt. راجع وضوح الإجراء المتوقع وعودة التركيز عند الإغلاق. |
| المشغل والطابور والترجمات | AN/ui/MediaPlayerScreen.android.kt وPlayerSubtitleSheet.android.kt وA/ui/PlayerTimeline.kt. راجع عناصر التحكم اللي بتختفي، وقيمة موضع التشغيل، ومطابقة الحالة بعد الرجوع من الخلفية. |
| قارئ PDF | AN/ui/PdfReaderScreen.android.kt. راجع الوصول لرقم الصفحة والتحكم في التكبير من غير الاعتماد على الإيماءات وحدها. |
| ضغط صوت وقص ودمج وترجمات | A/ui/AudioCompressDialog.kt وVideoCutDialogs.kt وVideoMergeDialog.kt وSubtitlesDialog.kt وAN/ui/VideoTrimScreen.android.kt. راجع حدود القص، وترتيب الملفات، وحالة الانتظار والإلغاء، وقراءة خيارات الصيغة واللغة. |

### iOS وiPadOS · SwiftUI

| الشاشة | الملفات والملاحظة |
| --- | --- |
| الرئيسية والتنقل والقائمة والتحديد | I/Core/FJRoot.swift وI/Tasks/TaskListScreen.swift وTaskRowView.swift. راجع بديل ظاهر للضغط المطوّل، وثبات الفلتر والتمرير بعد الرجوع من المودال. |
| التفاصيل والتورنت والقطع | I/Tasks/TaskDetailsScreen.swift وTaskTorrentDetailsSection.swift وTaskPiecesBar.swift. راجع ترتيب VoiceOver وإظهار حالة القطع كملخص مقروء. |
| إضافة رابط وميديا وGrabber وتورنت وجدولة | I/Add/AddDownloadSheet.swift وAddSections.swift وAddMediaSection.swift وAddGrabSection.swift وAddTorrentSection.swift وAddScheduleSection.swift وAddSheetDialogs.swift. زر اللصق بيستخدم emoji. راجع ازدحام النموذج والكيبورد والنص الكبير عند عرض الجودة والجدولة. |
| المزيد والمتصفح | I/Settings/MoreScreen.swift وI/Core/FJPageBrowser.swift. المتصفح بيقفل بعد نجاح الإرسال والـWebView بيتوقف عند اختفاء الشاشة. زر الإغلاق المرسوم 36 pt، وبعض أزرار التصفح أيقونات داخل أزرار من غير تسمية صريحة في الكود. |
| عامة وتنزيلات وسرعة وملفات | I/Settings/SettingsScreen.swift وSettingsGeneralPage.swift وSettingsDownloadsPage.swift وSettingsOtherPages.swift. راجع التفاف وصف الإعدادات ووضوح الوحدات وتعقيب الحفظ. |
| متصفح وأجهزة وشبكة وميديا وتورنت وتحديثات وتقرير | I/Settings/SettingsScreen.swift وSettingsNetworkPage.swift وSettingsOtherPages.swift وSettingsReportPage.swift. راجع وصف حالة الأدوات والأجهزة والاتصال، وحالات الصفحات المحكومة بتوفر الميزة. |
| تسجيل دخول وإرسال وإقران وتنبيهات | I/Settings/FJSiteSignIn.swift وI/Devices/DeviceSendSheet.swift وI/Dialogs/AppDialogsHost.swift وFJDialogs.swift. راجع الأولوية بين المودالات المتزامنة وعرض الإلغاء والخطأ. |
| الملفات المخفية | I/Hidden/HiddenScreen.swift وHiddenKit.swift. راجع الإتاحة ومراحل القفل والاستعادة مع نفس حماية البيانات. |
| المشغل والترجمات | I/Core/FJPlayer.swift وFJPlayerSubtitles.swift. راجع قراءة الأزرار وزمن التشغيل، والعودة من الخلفية، وتفاعل قائمة الترجمات مع عناصر التحكم. |
| قارئ PDF | I/Core/FJPdfReader.swift. راجع الوصول للصفحة والتكبير والفتح الخارجي مع النص الكبير. |
| قص ودمج وضغط صوت وتنزيل ترجمات | I/Tasks/VideoCutSheet.swift وVideoMergeSheet.swift وAudioCompressSheet.swift وSubtitlesSheet.swift وFJTrimView.swift وFJTrimTimeline.swift. راجع أزرار بديلة للسحب ورسائل المدى الخاطئ وحالة الإلغاء. |

## أوامر التحقق

من جذر المشروع، استخدم الأمر المشار إليه في كل خطوة. اختبارات corehost بتفحص العقود والحالة، وتجربة الواجهة الفعلية مطلوبة للتركيز والكيبورد والمقاسات.

| الرمز | الأمر |
| --- | --- |
| **A** | Windows: `.\gradlew.bat :androidApp:assembleDebug`. على Mac/Linux استخدم `./gradlew :androidApp:assembleDebug`. |
| **K** | Windows: `.\gradlew.bat :sharedLogic:jvmTest`. على Mac/Linux استخدم `./gradlew :sharedLogic:jvmTest`. |
| **I** | Apple Silicon Mac: `bash scripts/ios-dev-build.command all`. بيبني SharedLogic للمحاكي، وبعده Xcode بمشروع `iosApp/iosApp.xcodeproj` وscheme `iosApp`. اختبر WebKit وShare وتشغيل الخلفية على iPhone كمان. |
| **W** | `.\gradlew.bat :desktopNativeCore:linkReleaseSharedMingwX64 -Pfetchjet.nativeDesktop=true`، ثم `cmake -S desktopNative -B desktopNative/build-release -A x64 -DFJ_CORE_KIND=releaseShared -DSLINT_DIR=E:/tools/slint`، ثم `cmake --build desktopNative/build-release --config Release`. مسار SDK مثال من CI. |
| **M** | على Apple Silicon Mac: `bash desktopNative/packaging/mac/make-dmg.sh` مع `FJ_SLINT_DIR` إذا الـSDK في مسار مختلف. |
| **L** | `./gradlew :desktopNativeCore:linkReleaseSharedLinuxX64 -Pfetchjet.nativeDesktop=true`، ثم `cmake -S desktopNative -B desktopNative/build-linux -DCMAKE_BUILD_TYPE=Release -DFJ_CORE_KIND=releaseShared -DSLINT_DIR="$FJ_SLINT_DIR"`، ثم `cmake --build desktopNative/build-linux`. جهّز مكتبات الـhost والـSDK حسب CI. |
| **D** | شغّل **W + M + L** حسب الأنظمة المتأثرة. بناء Slint في المشروع ده بـCMake، مع Gradle لكور Kotlin/Native. |

أوامر `python desktopNative/tests/corehost/test_*.py` تستخدم كور المنصة. اضبط `FJ_TEST_RELEASE=1` لو بتستخدم كور Release. للاختبارات اللي بتحتاج HTTP محلي، شغّل `bash desktopNative/tools/testserver/servers.sh start` حسب [دليل السيرفر](desktopNative/tools/testserver/README.md). تفاصيل الكور والأدوات الوهمية في [corehost.py](desktopNative/tests/corehost/corehost.py). لباقي التحقق اليدوي راجع [TESTING.md](TESTING.md).

## مراحل التنفيذ

### Phase 0 · بوابة الاعتمادية 2.4.0

| المنصة | الملفات والتعديل المقترح | أمر التحقق وقبول الـState |
| --- | --- | --- |
| Desktop وAndroid · تسليم خارجي | `extension/background.js` و`extension/test/capture.sim.js` و`BridgeServer.kt` و`ExtensionBridgeServer.kt` و`ExternalDownloadBridge.kt`. نفّذ دفعات 1A–1C. اربط الاستجابة بمعرّف الطلب وقرار القبول، واعرض إعادة المحاولة عند نتيجة غير محسومة من غير إنشاء مهمة تانية. | `node extension/test/capture.sim.js` و**D + A + K** و`python desktopNative/tests/corehost/test_bridge.py`. افتح التطبيق من متصفح، جرّب pairing، فقد الرد والتكرار، وتأكد من مهمة واحدة. |
| كل المنصات · استئناف | `HttpChunkDownloader.kt` و`HttpChunkLayout.kt` و`HttpChunkWorkers.kt`. نفّذ بوابة سلامة الاستئناف قبل واجهة الاستبدال. اعرض حالة فشل واضحة من نموذج المهمة الحالي عند تعذّر الاستئناف. | **K + D + A + I** و`python desktopNative/tests/corehost/test_robust.py` و`python desktopNative/tests/corehost/test_integrity.py`. قارن SHA-256 بعد وقف وقتل العملية، وجرّب أجزاء ناقصة وRange غير صالح ومهمة من إصدار قديم. |
| كل المنصات · استبدال رابط | D/pages/Details/Page.slint وA/TaskDetails.kt وI/Tasks/TaskDetailsScreen.swift مع `HttpChunkSource.kt` و`QueueManagerRepository.kt` و`TaskCache.kt`. اعرض لصق رابط بديل للمهمة HTTP المتوقفة أو الفاشلة، مع فحص ثم تأكيد ورسالة سببية. نفّذ إعادة الالتقاط بعد المرحلتين السابقتين واربطها بهوية المهمة. | **K + D + A + I** و`python desktopNative/tests/corehost/test_details_links.py` و`python desktopNative/tests/corehost/test_integrity.py`. اختبر اللينك غير الصالح والإلغاء، وثبات ID والوجهة والقطع الصالحة، ورفض ملف تاني بنفس الحجم. |
| Desktop مع تدقيق المنصات المتأثرة · قياسات | `desktopNative/tools/testserver/` و`desktopNative/tests/corehost/test_slowtail.py` و`test_slots.py` في نفس المجلد. سجّل السرعة والذاكرة والطلبات المرفوضة والـSHA-256 بحدود زمنية متطابقة قبل اعتماد أي ضبط. | **W** و`python desktopNative/tests/corehost/test_slowtail.py` و`python desktopNative/tests/corehost/test_slots.py`. كرّر بملف صغير وكبير وبحد مضيف بارد ومتعلّم. |

### Phase 1 · تحسينات واجهة صغيرة ومستقلة

| المنصة | الملفات والتعديل المقترح | أمر التحقق وقبول الـState |
| --- | --- | --- |
| Desktop | D/theme.slint وD/widgets/Buttons.slint وTextField.slint وD/pages/ChoiceDialogs/Page.slint وD/components/Alerts.slint وD/pages/Shortcuts/Page.slint. اضبط لون الزر الفاتح من `#0284C7` لـ`#0369A1` بعد مراجعة الاستخدامات، وأضف مؤشّر تركيز ظاهر وترتيب Tab منطقي وإعادة التركيز بعد الإغلاق. | **D** و`python desktopNative/tests/corehost/test_keys.py`. جرّب Enter وEsc والتنقل في نافذة ضيقة، وقِس تباين النص في الثيمين. |
| Android | A/ui/AddDownloadSections.kt وFetchJetTextField.kt وSettingsKit.kt وAddFab.kt وAN/ui/InAppBrowser.android.kt. استبدل emoji اللصق بأيقونة، واحفظ تسمية النص، واضبط أهداف اللمس 48dp وأسماء أزرار المتصفح. | **A**. اختبر لصق ومسح وكتابة رابط وتكبير الخط مع TalkBack والكيبورد. |
| iOS | I/Core/FJPageBrowser.swift وFJTheme.swift وI/Add/AddSections.swift وAddKit.swift. كبّر مساحة لمس الإغلاق إلى 44pt، سمِّ الرجوع والتقديم وإعادة التحميل لـVoiceOver، ووصّل أيقونة التنزيل بلون `onPrimary` المناسب، واستبدل emoji اللصق. | **I**. اختبر VoiceOver وDynamic Type والوضع الداكن، وتأكد إن رجوع الصفحة وإرسال رابطها شغالين زي المسار الحالي. |

### Phase 2 · الإضافة والمتصفح

| المنصة | الملفات والتعديل المقترح | أمر التحقق وقبول الـState |
| --- | --- | --- |
| Android | A/App.kt وSettingsContent.kt وui/MorePage.kt وAddDownloadModalDialog.kt وAN/ui/InAppBrowser.android.kt. بعد ثبات التسليم، أضف «رابط / متصفح» في الإضافة اليدوية، والافتراضي رابط. اعرض مراجعة الالتقاط من جلسة المتصفح وارجع لنفس الـWebView عند الإلغاء. انقل مدخل التصفح العام من المزيد عند جاهزية المسار. | **A + K**. جرّب رابط مباشر وميديا وRedirect وجلسة دخول، ثم إلغاء وتكرار وإضافة خارجية وAndroid Back. تأكد من استعادة الرابط والصفحة والتمرير. |
| iOS | I/Core/FJRoot.swift وFJPageBrowser.swift وI/Add/AddDownloadSheet.swift وI/Settings/MoreScreen.swift. نسّق تقديم شاشة الإضافة والمتصفح والمراجعة بحالة تنقّل واحدة للمسار اليدوي، وأجّل إنهاء جلسة WebKit لحد الخروج منها. انقل مدخل التصفح العام بعد تجربة المسار. | **I + K**. اختبر Share وdeep link وSafari extension حيث مدعومة، وVoiceOver، وإلغاء المراجعة وتبديل التطبيق والرجوع. اختبر جلسة دخول على iPhone. |
| Desktop | D/pages/AddDownload/Page.slint وD/pages/AddDownload/components/Media.slint وD/pages/AddDownload/components/Torrent.slint وD/pages/AddDownload/components/Links.slint. حافظ على الإضافة المباشرة وخلّي خيار استعادة الفحص جنب الخطأ. اجمع الحقول المتقدمة مع ملخص ظاهر لأي اختيار نشط، بعد بوابة الاعتمادية. | **D** و`python desktopNative/tests/corehost/test_add.py` و`python desktopNative/tests/corehost/test_media.py` و`python desktopNative/tests/corehost/test_links.py` و`python desktopNative/tests/corehost/test_torrent.py`. جرّب الطلب الخارجي والـplaylist والوجهة والجدولة. |
| كل المنصات · بوستات الصور | D/pages/AddDownload/components/Media.slint وD/pages/AddDownload/components/Links.slint وA/ui/AddDownloadMedia.kt وAddDownloadLinkList.kt وI/Add/AddMediaSection.swift وAddGrabSection.swift. اعرض الصور المكتشفة بقائمة اختيار وحالة فاضية واضحة، وثبّت مكان المعاينة. | **D + A + I + K** و`python desktopNative/tests/corehost/test_media.py`. جرّب بوست صورة واحدة وأكتر من صورة وفشل جزئي حسب قائمة المواقع المدعومة. |

### Phase 3 · وضوح القوائم والتفاصيل والأدوات

| المنصة | الملفات والتعديل المقترح | أمر التحقق وقبول الـState |
| --- | --- | --- |
| Desktop · القائمة والإعدادات | D/pages/Tasks/Page.slint وD/pages/Tasks/components/TaskRow.slint وD/pages/Details/Page.slint وD/layout/TopBar.slint وD/pages/Settings/Page.slint وD/pages/Devices/Page.slint وD/pages/Update/Page.slint. ثبّت عرض الأرقام، وأتح إظهار الاسم الكامل، واربط حالة الإعداد أو الإقران أو التحديث بنص وإجراء. | **D** و`python desktopNative/tests/corehost/test_home.py` و`python desktopNative/tests/corehost/test_settings.py` و`python desktopNative/tests/corehost/test_devices.py`. جرّب التحديد مع تغيّر العرض والفلتر والسرعة. |
| Android · القائمة والإعدادات | A/TaskList.kt وTaskDetails.kt وui/TaskRows.kt وFdmSettingsPanel.kt وSettingsPages.kt وNetworkSettingsUi.kt وSettingsMediaToolsPage.kt وSettingsReportPage.kt وUpdateUi.kt وDeviceSendDialog.kt. ثبّت مساحة السرعة والوقت وأضف وصفًا للحالة، وقرّب الرسائل من القيمة أو الإجراء المتأثر. | **A**. جرّب قائمة كبيرة، بحث وفلتر وتحديد، إعداد محفوظ بعد إعادة فتح التطبيق، وإقران فاشل مع TalkBack. |
| iOS · القائمة والإعدادات | I/Tasks/TaskListScreen.swift وTaskRowView.swift وTaskDetailsScreen.swift وTaskPiecesBar.swift وI/Settings/SettingsScreen.swift وSettingsNetworkPage.swift وSettingsOtherPages.swift وSettingsReportPage.swift وI/Devices/DeviceSendSheet.swift. اعرض الحالة كنص وأيقونة، ثبّت موضع الأرقام، واجمع الإحصاءات في قراءة VoiceOver مفهومة. | **I**. جرّب iPhone وiPad في الاتجاهين وRTL، وعود من التفاصيل لنفس التحديد والفلتر والتمرير. |
| Desktop · إخفاء وتأكيد | D/pages/ChoiceDialogs/Page.slint وD/components/Alerts.slint وD/widgets/PatternPad.slint. وضّح الفرق بين إخفاء المهمة وحذف الملف، واعرض خطأ استعادة قابل للقراءة مع رجوع التركيز. | **D** و`python desktopNative/tests/corehost/test_hidden.py` و`python desktopNative/tests/corehost/test_hidden_recovery.py` و`python desktopNative/tests/corehost/test_delete_original.py`. |
| Android · تنبيهات وحماية ومجلدات | A/HomeDialogs.kt وui/HiddenUi.kt وRemoveConfirmationDialog.kt وDirectoryPickerDialog.kt وAN/ui/SiteSignIn.android.kt. افصل صياغة الإزالة عن حذف الملف، اعرض المسار الكامل عند الطلب، وضّح إلغاء تسجيل الدخول واستعادة الملف المخفي من غير كشف بياناته. | **A**. جرّب الإلغاء ورفض الصلاحية واختيار مجلد، ووقف التطبيق أثناء الإخفاء أو الاستعادة، وراجع الملفات بعد إعادة التشغيل. |
| iOS · تنبيهات وحماية | I/Dialogs/AppDialogsHost.swift وFJDialogs.swift وI/Hidden/HiddenScreen.swift وHiddenKit.swift وI/Settings/FJSiteSignIn.swift. خفّف تزاحم التنبيهات، وسمِّ الأفعال بوضوح، واحفظ سياق القائمة بعد الإلغاء أو الرجوع من تسجيل الدخول. | **I**. جرّب تنبيهين متتابعين وVoiceOver، ووقف التطبيق أثناء الإخفاء أو الاستعادة، ثم راجع الملفات بعد إعادة التشغيل. |
| Desktop · أدوات الملفات | D/pages/Player/Page.slint وD/pages/PdfReader/Page.slint وD/pages/VideoCut/Page.slint وD/pages/VideoMerge/Page.slint وD/pages/AudioCompress/Page.slint وD/pages/Subtitles/Page.slint. أضف بديل كيبورد للسحب، ووحد الوصف المرئي للتحميل والمعالجة والإلغاء. | **D** و`python desktopNative/tests/corehost/test_player_resume.py` و`python desktopNative/tests/corehost/test_pdf_reader.py` و`python desktopNative/tests/corehost/test_cut.py` و`python desktopNative/tests/corehost/test_merge.py` و`python desktopNative/tests/corehost/test_compress.py` و`python desktopNative/tests/corehost/test_subtitles.py`. |
| Android · أدوات الملفات | AN/ui/MediaPlayerScreen.android.kt وPlayerSubtitleSheet.android.kt وPdfReaderScreen.android.kt وVideoTrimScreen.android.kt وA/ui/AudioCompressDialog.kt وVideoMergeDialog.kt وSubtitlesDialog.kt. أضف تسميات للزمن وحدود القص والصفحة، وبديل لمسار السحب، وحالة واضحة للإلغاء. | **A**. اختبر استرجاع موضع الفيديو والخلفية والترجمة، وصفحة PDF، وقص ودمج وضغط مع الإلغاء وإعادة الفتح. |
| iOS · أدوات الملفات | I/Core/FJPlayer.swift وFJPlayerSubtitles.swift وFJPdfReader.swift وI/Tasks/FJTrimTimeline.swift وVideoCutSheet.swift وVideoMergeSheet.swift وAudioCompressSheet.swift وSubtitlesSheet.swift. أضف إجراءات قابلة للقراءة لضبط الزمن وصفحة PDF وترتيب الملفات، واستعمل حالات تحميل ثابتة. | **I**. جرّب VoiceOver وتكبير النص وتعطيل الحركة، والطابور والخلفية على الجهاز، والناتج بعد القص والدمج. |

### Phase 4 · القدرات المرتبطة بالإصدارات التالية

| المنصة | الملفات والتعديل المقترح | أمر التحقق وقبول الـState |
| --- | --- | --- |
| Android وiOS · المتصفح الموسّع | AN/ui/InAppBrowser.android.kt وA/App.kt وI/Core/FJPageBrowser.swift وFJRoot.swift. بعد اعتماد الأساس، ابدأ بشريط تبويبات واستعادة الجلسة، ثم تاريخ ومفضلة. نفّذ عزل الجلسات الخاصة وحذف بياناتها بعد اختبار إمكانيات كل WebView حسب الخطة المشتركة. | **A + I**. اختبر تبديل التبويبات وقت الفحص، قتل WebView، استعادة التمرير، وعزل cookies وstorage على جهاز فعلي. |
| Desktop · قوائم 2.4 | D/layout/Sidebar.slint وD/layout/Rail.slint وD/pages/Tasks/Page.slint وD/pages/Settings/Page.slint. اعرض أسماء القوائم وعدد المهام ومؤشر الحد العام، وحرّر الجدول في صفحة إدارة واضحة. | **D + K** و`python desktopNative/tests/corehost/test_automation.py` و`python desktopNative/tests/corehost/test_slots.py`. جرّب ترحيل القوائم القديمة وتداخل الجداول وحد التنزيل العام. |
| Android · قوائم 2.4 | A/ui/QueueUi.kt وSettingsPages.kt وTimeRangePickerDialog.kt وA/TaskList.kt. أضف اختيار القائمة ونقل المهمة وحالة تشغيل الجدول، وحافظ على اكتمال التحديد أثناء التحديث. | **A + K**. اختبر ترتيب المهام وإعادة فتح التطبيق داخل نافذة الجدولة وخارجها. |
| iOS · قوائم 2.4 | I/Tasks/TaskListScreen.swift وI/Settings/SettingsDownloadsPage.swift وI/Add/AddScheduleSection.swift. أضف اختيار القائمة وتحرير ترتيبها وحدودها بأسلوب SwiftUI، واعرض الموعد القادم. | **I + K**. اختبر ترحيل مهام قديمة، وتداخل الجداول، وعودة التطبيق من الخلفية. |
| كل المنصات · Hugging Face 2.5 | D/pages/AddDownload/components/Links.slint وA/ui/AddDownloadLinkList.kt وI/Add/AddGrabSection.swift. بعد اعتماد تمثيل ملفات النموذج، اعرض الإصدار أو quantization والحجم الكلي وقائمة الملفات ونتيجة SHA-256 لما تكون متاحة. | **D + A + I + K** و`python desktopNative/tests/corehost/test_links.py`. غطِّ اختيار مجموعة وإلغاءها، وتكرار تأكيدها، وتطابق ملفات وحجم المجموعة. |

## بوابة المراجعة قبل دمج أي دفعة

- الإتاحة تشمل نص عادي 4.5:1، وحدود وأيقونات دالّة وتركيز 3:1، وأهداف لمس 48dp على Android و44pt على iOS. جرّب الثيمين، وRTL، وأكبر خط، وReduce Motion، وVoiceOver وTalkBack والكيبورد على Desktop.
- اختبر الحالة من نقطة الدخول المعتادة ومع مسارات قادمة من برّه. قارن ID المهمة والوجهة والفلتر والتمرير والجودة والاختيار قبل وبعد الرجوع أو إعادة الفتح، حسب الشاشة.
- جرّب موبايل صغير وتابلت في الوضعين، ونافذة Desktop ضيقة وموسّعة، وقائمة بتتحدّث أثناء التمرير. قِس أثر التحسين قبل تغيير معدل تحديث الحالة.
- وثّق نتيجة اختبارات الدفعة في قائمة الإصدار وحدّث الخطوة الجاية في الخارطة المشتركة عند التنفيذ. أوامر البناء والاختبارات هنا خطة قبول مستقبلية.


## اعتماد اتجاه الواجهة — 2026-12-26

اتجاه التصميم الذي اتفق عليه مالك المشروع: تطبيق Desktop وAndroid وإضافة المتصفح بواجهة عملية بسيطة تشبه أدوات النظام الأصلية، بدون كروت أو تدرجات أو زخارف مبالغ فيها. نحافظ على هوية FetchJet الزرقاء الحالية ونستفيد من بساطة Free Download Manager (ترتيب الإعدادات، عناصر أصغر، حدود خفيفة، وقوائم سياقية واضحة)، دون نسخ واجهته أو تغيير وظائفنا. لا نضيف أزرارًا أو إعدادات بلا وظيفة، ولا نحذف وظيفة قائمة لمجرد تحسين الشكل.

- ألوان التصميم من DESIGN_GUIDELINES.md: نفس الهيكل في الوضع الفاتح والداكن. لون أساسي واحد، ألوان الحالات فقط للنجاح والتحذير والخطأ، وحجم خط وأزرار مريح بدون مبالغة. الالتزام بالتباين وRTL وإمكانية الوصول الموجودة في خطة الاختبار.
- Phase 1 + Phase 3: القائمة الرئيسية Desktop (بحث، الفلاتر، حالة التحميل، الأعمدة، إجراءات الصف، السرعة، الأولوية)، تزيل أي عنصر رمادي بلا معنى من التصور وتحافظ على الأفعال الأصلية؛ تصور Light وDark معروض للمالك، لا يعتبر تنفيذًا أو اختبارًا.
- Phase 2: تصور Add Download الذي وافق عليه المالك، يحافظ على Direct/Media وفتح ملفات torrent واستيراد روابط النص، فحص الرابط، وقت البدء، الاتصالات، اسم الملف، checksum ومجلد الحفظ كما في الكود. لا يغيّر المسار أو يضيف خيارات وهمية.
- Phase 3: تفاصيل التحميل والإعدادات والأدوات تحافظ على الأقسام والنصوص الحالية؛ لوحة التفاصيل تتحول حسب العرض وفق سلوك التطبيق الفعلي؛ التصميمات الأولية مرجعية وليست تغييرًا في الوظائف. تبقى إعدادات المتصفح في Phase 2 وتتملك المجموعة/العناوين/الوصف الواضح لكل خيار موجود وحالة الاتصال، مع واجهة صغيرة متسقة مع الهوية.
- لا صور إضافية مطلوبة لتطبيقات Desktop/Android الآن. استكمال تنفيذ الواجهات في المراحل الحالية بعد بوابة الاعتمادية Phase 0، مع حفظ سلوك التحميل، الإلغاء، الاستئناف، قوائم الانتظار والخصوصية. التحقق من actual runtime لكل منصة لازم قبل اعتماد أي دفعة. لا تعديل لإصدار أو ترتيب البنود الوظيفية الأخرى.

الصور المرجعية السابقة للمراجعة، أسماء الملفات وبصماتها (Mockups فقط؛ ليست بيانات تحميل فعلية أو إثبات تنفيذ):
- FetchJet-Desktop-Main-Concept-v2.png — d5880df7bdc3a008e058585d66e6f9b74fb5ec8b71f5fe3f41b471f66c959c01.
- FetchJet-Desktop-Main-Concept-Dark.png — 485f69225d2732b80086d6b8d9ad59725435806953342f1016d9fb19c319bde4.
- FetchJet Desktop Download Details concept — f0505681c98b7c865519c08aea4d6c2660be85b7531e6f6501af41f9b0cd2336.
- FetchJet-Desktop-Add-Download-Concept.png — 66ef3c6ef9612ccd6c346530ab46a8118fc6a21a03d5458a47bde04db4009ba7.
- FetchJet Desktop Settings General concept — bf8c34deff5d43d0fdc8819cda5bc343bccc174e409b01420a84fc9cf58420f8.

التصاميم مرجع للمراجعة والتنفيذ من مكونات Slint/Compose الفعلية وحسب الحجم، وليست نسخًا آلية حرفية. المرجع العام لسلوك FDM: https://www.freedownloadmanager.org/landing.htm?lang=en ولقطات الإعدادات الرسمية، للاستفادة من الأسلوب فقط.


### اعتماد نهائي للرئيسية المضغوطة وإعدادات الإضافة — 23:45، 2026-12-26

- التصميم الرئيسي Desktop المعتمد: FetchJet-Desktop-Compact-Concept.png، SHA-256 6b114893016e1e1c65dbf2e611b6976bfa49b88ee3fd1a3d663c325b5c554dec. يخلف التصورات السابقة من حيث كثافة التوزيع البصري: الصفوف والأزرار والخطوط أصغر، سطح محايد وحدود خفيفة، نفس هوية FetchJet الزرقاء وكل وظائف القائمة بدون عناصر إضافية. نفس الكثافة والهيكل في الداكن.
- تصميم إعدادات إضافة المتصفح معتمد أيضًا: SHA-256 85402e890a2a833998e4720c85f37fcd10e4b010bb024585acb532607b2bd9e4. تجميع الاتصال، التقاط التحميل، اكتشاف الوسائط، الخصوصية، استثناءات المواقع وأنواع الملفات والاختصارات؛ حالة الاتصال منفصلة عن المفاتيح، وصف واضح لكل خيار. الحفاظ على كل معرفات الإعدادات والقيم الافتراضية ومعالجة Save وReset والأذونات الحالية، 15 ترجمة فاعلة وRTL وLight/Dark. تنفيذ مرشح معزول اختُبر بعدد 13/13 باختبار DOM/API اصطناعي فعلي لملف options.js؛ القبول في Chrome/Edge/Firefox والحجم والكيبورد والإتاحة الفعلية ما زال مفتوحًا، ولا دمج أو نشر من هذا التحديث.
- نحفظ هذه البنود في Phase 1/2/3 القائمة ولا نعدّل ترتيب اعتمادية 2.4.0. الصور مرجع معتمد وليست إثبات تنفيذ أو قبول.
