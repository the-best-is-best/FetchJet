# مقارنة FetchJet وEzoo

٣ ديسمبر ٢٠٢٦ · مراجعة سورس وملفات بناء محلية · Android وDesktop

**الخلاصة.** في FetchJet، 74.6% من APK الـ arm64 المحلي مكتبات native، وأكبر بندين Python وlibtorrent. Ezoo بيشحن APK واحد فيه ABIين، وR8 عنده مقفول. السورس بيورّي فروق واضحة في اختيار المكتبات وضغطها ونطاق FFmpeg، لكن مفيش APK لـ Ezoo في المرجع عشان نثبت حجم الفرق أو ننسب وفر محدد لكل بند.

المراجعة مبنية على شجرة FetchJet الحالية بما فيها التعديلات المحلية، وعلى سورس Ezoo 1.0.14 في نسخة مرجعية محلية. أرقام FetchJet من قراءة جدول ZIP في الحزم الموجودة. تحليل الذاكرة والخيوط مبني على الكود. مفيش rebuild أو قياس تشغيل. مرجع Desktop لـ Ezoo بيغطي Windows، ومراجعة FetchJet بتغطي مسارات Windows وLinux وmacOS وكود JVM التطويري.

## ١. حجم APK الواحد

| حزمة FetchJet Release المحلية | الحجم MiB |
| --- | ---: |
| arm64-v8a | 60.02 |
| armeabi-v7a | 48.34 |
| x86 | 53.82 |
| x86_64 | 55.32 |

تفصيل APK الـ arm64 حسب حجم الـ ZIP entries الفعلي، قبل احتساب التوقيع والمحاذاة وباقي بيانات ZIP.

| البند | MiB | الملاحظة |
| --- | ---: | --- |
| كل مكتبات native | 44.77 | كل الـ entries دي Stored |
| ↳ Python slim | 20.67 | أرشيف مضغوط جوه الحزمة |
| ↳ libtorrent4j | 15.11 | مكتبة مستقلة للـ ABI |
| ↳ FFmpeg وFFprobe ومكتبات av/sw | 6.92 | ٨ ملفات، منها libavcodec حوالي 3.83 MiB |
| موارد `res/` | 7.06 | منها 17 خط TTF بحجم 6.87 MiB مضغوط |
| `classes.dex` | 4.57 | مضغوط |
| `assets/` | 2.86 | منها yt-dlp حوالي 2.80 MiB مضغوط |
| `resources.arsc` | 0.55 | Stored |

- FetchJet بيوزّع APK منفصل لكل ABI. Ezoo بيجمع arm64 وarmv7 في نفس APK، فبيشحن مكتبات المعماريتين مع نسخة واحدة من الـ DEX والموارد المشتركة. المقارنة العادلة لازم تُظهر حجم التحميل لنفس الجهاز، وحجم APK الموحّد لو اتبنى للاتنين، والمساحة بعد التثبيت.
- Ezoo بيضم محرك Rust وlibrqbit في `libezoo.so`، بينما FetchJet بيشحن libtorrent4j كمكتبة مستقلة. المقارنة لازم تحسب حجم محرك Ezoo. عنده كمان فرق وظيفي في Android، حيث إعداد librqbit بيسيب HTTPS trackers خارج البناء. الاتنين بيستخدموا Compose على Android.
- Python 3.11 عبر Chaquopy في Ezoo بيختلف عن Python 3.14 slim في FetchJet، ومعاه اختلاف في الباكدجات ودعم curl_cffi وبيئة JS. ده تفسير محتمل لجزء من الفجوة. حجم Chaquopy والباكدجات لكل ABI محتاج APK فعلي. FetchJet عنده بالفعل خطوة تستبعد أجزاء غير مستخدمة من Python زي pip وTk والاختبارات.
- ضغط ملفات native مسار يستاهل القياس. تجربة Deflate على الـ entries نفسها، خارج عملية التوقيع والبناء، خفّضت مجموعها من 44.77 إلى 31.08 MiB، ومن 6.92 إلى 3.52 MiB لمجموعة FFmpeg جواها. ده فرق نظري قبل محاذاة APK، ومعاه تكلفة فك وتخزين بعد التثبيت. Python slim مضغوط أصلًا. الـ APK المقاس فيه نسخة yt-dlp واحدة في assets، بينما CI بيحط نسخة كمان في `res/raw` قبل البناء. لازم نفحص الـ APK الخارج من CI عشان نعرف لو R8/resource shrinker شال النسخة التانية.

مصادر FetchJet المحلية: `androidApp/build/outputs/apk/release/`، `androidApp/build.gradle.kts`، `sharedLogic/build.gradle.kts`، `.github/workflows/build.yml`. مصادر Ezoo: `android/app/build.gradle.kts`، `crates/android/Cargo.toml`، `crates/engine/Cargo.toml`.

## ٢. إعدادات Release

| البند | FetchJet | Ezoo |
| --- | --- | --- |
| Android R8 | Minify وResource Shrink شغالين مع `proguard-android-optimize.txt` وقواعد المشروع. ملفات mapping وusage موجودة محليًا | Minify مقفول في Release، ومفيش إعداد resource shrink |
| Android ABI | APK splits للـ arm64 وarmv7 وx86 وx86_64، من غير universal. مسار AAB منفصل والـ Play بيوزع الـ splits | `abiFilters` للـ arm64 وarmv7، و`assembleRelease` بيطلع APK واحد |
| Android strip | Gradle بيستثني `**/*.zip.so` من الـ strip لأنها أرشيفات. FFmpeg جاي كـ prebuilt، وحالة أقسام ELF نفسها محتاجة قياس لو هنعزل أثر الـ strip | Cargo Release فيه `strip=true` وthin LTO و`codegen-units=1`. FFmpeg بيتعمله `llvm-strip` صراحة |
| Android ضغط وتثبيت | الحزمة المقاسة فيها native Stored. الـ TTF ومعظم الموارد اللي واخدة حجم بالفعل Deflated | `useLegacyPackaging=true` لضغط ملفات JNI وتثبيتها على القرص، والـ FFmpeg بيتشغّل من مسار native |
| Desktop | المسار الرسمي Kotlin/Native core وC++/Slint host في Release ومعاه fjtorrent. Windows WiX بضغط CAB high وportable ZIP بضغط Optimal. Linux بيطلع deb وtar.gz وmacOS DMG | Rust/Slint وlibrqbit، نفس Cargo release profile. Windows Inno Setup بضغط `lzma2/max` وSolidCompression، ومعاه إصدار legacy منفصل |

R8 بيقلل الـ DEX والموارد القابلة للإزالة. الـ Python والـ FFmpeg والـ torrent native محتاجين قياس على مستوى الملفات؛ مقاساتهم بتفسّر ليه الأولوية عندنا هناك. مقارنة Desktop عادلة تقارن Windows x64 بنفس نوع الحزمة، وتحسب حجم أدوات الميديا لو اتنزّلت بعد التثبيت.

المصادر: FetchJet `androidApp/build.gradle.kts`، `androidApp/build/outputs/mapping/release/`، `.github/workflows/build.yml`، `desktopNative/packaging/{product.wxs,bundle.wxs,make-portable.ps1}`. Ezoo `Cargo.toml`، `android/build-rust.sh`، `tools/ffmpeg/build-android.sh`، `installer/ezoo.iss`.

## ٣. yt-dlp وFFmpeg

| المنصة | FetchJet | Ezoo |
| --- | --- | --- |
| Android yt-dlp | نسخة zip/Python مضمّنة كـ seed، بتتنقل لمجلد التطبيق وتتحدّث كبيانات. Python 3.14 slim وQuickJS مضمّنين، وتشغيل الأدوات بيمر عبر مسار NativeExec | Chaquopy Python 3.11 وyt-dlp وyt-dlp-ejs وpip deps كلهم جوه APK. استدعاء Python جوه عملية التطبيق لـ `extract_info(download=False)`. مسار البناء بيركّب نسخة وقت الـ build |
| Android FFmpeg | Gradle بينزّل الـ prebuilt المثبّت بالـ SHA-256 وقت البناء، وبيحزم FFmpeg وFFprobe ومكتباتهم مع APK. الـ pin الحالي 7.1.1-3 | CI بيبني FFmpeg 8.0.3 بقائمة صغيرة تبدأ بـ `--disable-everything` ويضم `libffmpeg.so` لكل ABI. static build، وFFprobe مقفول. النطاق يشمل remux وAAC/MP3 مع مجموعة محددة من البروتوكولات والفلاتر |
| Desktop | التطبيق بيجهّز الأدوات بعد التثبيت في مجلد أدوات المستخدم. مدير الأدوات بيفحص الـ checksum، وبيستخدم نسخة yt-dlp المفكوكة مرة، ويقدر يستخدم FFmpeg النظام. مسار JS يختلف حسب المنصة، ومنه Deno | مُثبّت Windows الرسمي بيضم yt-dlp وFFmpeg مخصص صغير. التطبيق يقدر ينزّل بديل لو ناقص ويحدّث الأدوات. بيستخدم كمان نسخة yt-dlp المفكوكة لما تتوفر. سكربت البناء المحلي فيه مسار fallback، فبيانات الـ CI هي المرجع للحزمة الرسمية |

الاتنين بيستخدموا yt-dlp لاستخراج روابط وصيغ، ومحركاتهم بتنزّل الملف في المسارات المدعومة. FetchJet عنده fallback لـ yt-dlp في مسارات ميديا. تقليص FFmpeg عندنا محتاج مطابقة عمليات merge وclip وprobe وإعادة الترميز والصيغ الفعلية قبل تغيير قائمة المكوّنات. الانتقال من تضمين أداة لتنزيلها بيأجّل تكلفتها وبيغيّر جاهزية الميديا أول تشغيل. في Android تحديث zip بتاع yt-dlp كبيانات مختلف عن طريقة تحميل أو تشغيل مكتبات native.

المصادر: FetchJet `tools-pins/ffmpeg-android.txt`، `RuntimeManager.kt`، `YTDLUpdater.kt`، `MediaExtractorToolManager.nativeDesktop.kt`، `MediaToolPaths.nativeDesktop.kt`. Ezoo `android/app/src/main/python/ezoo_video.py`، `.github/workflows/{android.yml,build.yml}`، `tools/ffmpeg/build-android.sh`، `crates/engine/src/{tools,ytdlp}.rs`.

## ٤. الذاكرة والخيوط وتعدد الاتصالات

| الجزء | FetchJet | Ezoo |
| --- | --- | --- |
| جدولة HTTP | Kotlin coroutines على `Dispatchers.IO`. Android Ktor/OkHttp، وDesktop Native بيستخدم محرك Ktor حسب المنصة. JVM مسار منفصل | Tokio runtime فيه ٤ worker threads للمحرك في Android و٤ في Windows. الطلبات async عبر reqwest، وفيه شغل blocking وخيوط تانية خارج الأربع |
| الكتابة والـ buffers | ملفات `.partN` وmanifest، وبعدها merge. `PartWriter` بيخصص 256 KiB للكاتب النشط، و`PieceDownloader` عنده 256 KiB في مسارات streaming و64 KiB في مسار تاني | `resp.chunk()` بيسلّم buffers من طبقة HTTP، وpositional writes في ملف جزئي واحد. الكود بيمسك قفل جدول القطع وقت الكتابة. ده بيوفّر merge لقطع HTTP، وأثر القفل على الديسك البطيء محتاج قياس |
| الاتصالات | حد 32، حسب حجم القطع والإعداد، وتقسيم ديناميكي للقطعة الكبيرة. `ConnectionTuner` و`HostLimits` موجودين، ومع 429/503 فيه خفض للسقف ورفع تدريجي | الافتراضي 32 والسقف 64. `JoinSet` وعمال async وتقسيم أكبر قطعة، إعادة فتح الاتصالات البطيئة، وحد متعلّم للمضيف لمدة 24 ساعة |
| الميديا | HLS فيه semaphore وبيانات حالة لكل segment، وفيه مسار بيقرأ segment كامل في الذاكرة. Python وFFmpeg على Android لازم يتحسبوا مع العمليات التابعة وقت القياس | Chaquopy داخل عملية Android، فـ Python ظاهر في ذاكرة التطبيق. FFmpeg عملية منفصلة، وDesktop clip server عنده runtime بخيطين وطلب send buffer ‏128 KiB |

عند 32 كاتب HTTP نشط في FetchJet، مصفوفات `PartWriter` وحدها حوالي 8 MiB لكل مهمة. ده حساب من الكود قبل buffers الشبكة وTLS وذاكرة العمليات والميديا. الأربع Tokio workers برضه تخص المجدول، والاتصالات async ممكن تزيد عن عدد خيوطه. الـ RSS/PSS وإجمالي الخيوط محتاجين قياس والتحميل شغال عشان نقارن.

المصادر: FetchJet `HttpChunk{Downloader,Workers,Files,Layout}.kt`، `ConnectionTuner.kt`، `HostLimits.kt`، `PieceDownloader.kt`، `HlsDownloader.kt`، `StreamHttpClient.nativeDesktop.kt`. Ezoo `crates/android/src/lib.rs` و`crates/app/src/main.rs`، و`crates/engine/src/{http_download,fileio,config,clipserve}.rs`.

## ترتيب الفجوات اللي تستاهل تجربة

| الأولوية | التجربة | معيار القرار |
| --- | --- | --- |
| ١ | قياس APK Ezoo الرسمي المطابق للمصدر مع FetchJet Release من CI، وتفصيل المكتبات والـ DEX والموارد والتكرار | حجم التحميل لنفس جهاز ARM، وإجمالي الحزمة، وحجم التطبيق والملفات بعد التثبيت |
| ٢ | اختبار ضغط native وتجربة تقليص الخطوط حسب اللغة أو حجم الخطوط الحالية | حجم APK مقابل مساحة التثبيت، وقت بدء التشغيل، سلامة NativeExec، وعرض النصوص العربية وباقي اللغات |
| ٣ | مقارنة Python وحزمة FFmpeg وتوزيع حجم مكتبات torrent قبل تغيير أي محرك | زمن أول inspect، التغطية الفعلية للمواقع والصيغ وFFprobe والقص والدمج والاستئناف |
| ٤ | مقارنة الكتابة المباشرة بالقطع الحالية على نفس الجهاز والسيرفر، واتصال واحد ثم 8 و32 ومع كذا مهمة | Android PSS لكل العمليات وDesktop working set، عدد الخيوط، CPU، سرعة النقل، وقت الدمج، وسلامة الاستئناف بعد قتل العملية |
| ٥ | قياس Desktop قبل وبعد تجهيز أدوات الميديا على نفس معماريّة Windows | حجم المُثبّت، مساحة التثبيت والأدوات، حجم تنزيل أول تشغيل، ووقت الجاهزية |

ملف `egm-brainstorm` ما ظهرش في أماكن المهارات اللي اتفحصت. التحليل اتعمل كمراجعة قراءة وقياس للحزم الموجودة. التغيير الوحيد هو التقرير.
