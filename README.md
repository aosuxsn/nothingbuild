# AI Screen Translator — Android Native Edition (v1.1.0 Liquid Glass + MCP)

แอปพลิเคชัน Android แบบ Native (Kotlin + Jetpack Compose + Material 3) ดีไซน์ **Liquid Glass** (7 Animated Rainbow Orbs + Optical Grid + ขอบ Specular Fresnel + ปรับความขุ่นกระจก 0–100% + โหมดมืด/สว่าง) สำหรับอ่านข้อความบนหน้าจอแบบเรียลไทม์ด้วย **Google ML Kit OCR** และแปลภาษาด้วย **AI Translation Engine + MCP (Model Context Protocol)**

### อัปเดต v2.3.2 (กรอบตรงตำแหน่ง + ข้อความหายเมื่อเลื่อน + คำแปลแม่นขึ้น)
- **ข้อความแปลค้างตำแหน่งเก่าเมื่อเลื่อนหน้าจอ**: ตรวจจับการเลื่อนแนวตั้งจากตารางความสว่างละเอียด (40×256 ช่อง เฉลี่ยพื้นที่) ได้ทุกระยะการเลื่อน (เดิมจับได้เฉพาะทีละ ~1/24 ของจอ และมองไม่เห็นข้อความบนพื้นเรียบ) โดยไม่นับพื้นที่ที่กรอบแปล/ปุ่มลอยของแอปทับอยู่ — เลื่อนเมื่อไหร่กรอบแปลเก่าหายทันที รอให้หน้านิ่ง ~0.26 วิแล้วสแกนใหม่
- **โหมดแปลทันที (INSTANT)** เดิมไม่มีตัวเฝ้าเลย กรอบจึงค้างตลอดไป ตอนนี้มีตัวเฝ้าเบา ๆ ที่ลบกรอบเมื่อหน้าเลื่อน/เปลี่ยน
- **กันวางกรอบผิดที่จากเวลาประมวลผล**: OCR + แปลใช้เวลาตั้งแต่ร้อยมิลลิวินาทีถึงหลายวินาที ก่อนวางกรอบจึงเทียบหน้าจอปัจจุบันกับเฟรมที่ OCR อีกครั้ง ถ้าเลื่อนหรือข้อความใต้กรอบเปลี่ยนแล้วจะไม่วาง (โหมดแปลทันทีลองแปลใหม่ให้อัตโนมัติ 1 ครั้ง)
- **กรอบไม่ตรง**: จัดข้อความแปลชิดซ้าย/กลาง/ขวาตามต้นฉบับ (ย่อหน้าเติบโตลงล่างจากบรรทัดแรก) เพิ่มขอบกรอบให้ปิดตัวอักษรเดิมมิด และไม่ตัดบรรทัดซ้ำเมื่อกรอบแคบกว่าที่คำนวณ
- **คำแปลมั่ว**: แก้การจับคู่แท็ก `[#N]` ที่ทำให้คำแปลของบล็อกถัดไปเลื่อนมาอยู่ผิดบล็อก, เลิกแก้คำภาษาไทยทั่วไปด้วยกฎสแลงโดยไม่จำเป็น (เช่น "บัญชีสำรองของ"), ตรวจคุณภาพ MyMemory (ไม่แสดงข้อความเตือน/ค่าความมั่นใจต่ำ), ต่อบรรทัดที่ตัดขึ้นบรรทัดใหม่ให้ถูกต้อง (จีนติดกัน/ขีดกลาง), แปลรายการเมนูสั้น ๆ ทีละบรรทัด, ล้าง HTML entity และเครื่องหมายเต็มความกว้าง, ตัวกรอง AI เข้มขึ้น (ตัวเลขต้องคงอยู่, ไม่มีโฆษณา/มาร์กดาวน์/คำอังกฤษที่แต่งเพิ่ม/ประโยคขาด)
- **Prompt แปล**: เรียงลำดับ "แม่นยำ → ตรงและเข้าใจง่าย → เป็นธรรมชาติ" พร้อมแนวภาษาไทยธรรมดา ไม่ฟุ่มเฟือย และลด temperature ของ AI ฟรีเหลือ 0.15
- เพิ่ม Unit Tests: `FineGridScrollDetectionTest`, `TranslationQualityHelpersTest`

### อัปเดต v2.3.1 (แก้แอปเด้ง + ปุ่มใหม่ + พื้นหลังใหม่)
- **แก้แอปเด้งทันทีเมื่อเริ่มแปล / ไม่มีปุ่มลอยขึ้นบนหน้าจอ**: สาเหตุคือ `lateinit params` ใน `FloatingOverlayController` ถูกเรียกก่อนกำหนดค่า (ขนาดปุ่มเริ่มต้น 56dp ไม่ตรงกับ 58dp ของ `LiquidFloatingMenuView` จึงเรียก callback ทุกครั้ง) — ตอนนี้ใช้ค่า nullable + ลำดับการสร้างที่ถูกต้อง และถ้า `addView` ล้มเหลวจะแจ้ง Toast เรื่องสิทธิ์ "แสดงทับแอปอื่น"
- **เพิ่มความทนทาน**: `CoroutineExceptionHandler` ใน Service/App, `startForeground` ก่อนเสมอ, ป้องกัน exception ใน `createVirtualDisplay`, live loop ลองใหม่เมื่อพัง, ครอบ AGSL shader ด้วย try/catch พร้อม fallback, ย้ายการเริ่ม MCP server ออกจาก main thread
- **ปุ่มใหม่บนหน้า Dashboard** (แสดงเมื่อบริการทำงานอยู่): `แปลหน้าจอทันที` และ `แสดงปุ่มลอย` (รีเซ็ตตำแหน่งปุ่มลอย)
- **พื้นหลังใหม่แบบ Aurora**: ไล่สีกลางคืน/กลางวัน + กลุ่มแสงออโรร่า 5 ก้อนเคลื่อนไหวช้า ๆ + ดาวระยิบ (โหมดมืด) พร้อมพื้นหลังหน้าต่างและ status/navigation bar ให้เข้ากัน

### ไฮไลต์อัปเดต v1.1.0
- **ธีม Liquid Glass**: พื้นหลัง 7 Orbs + Optical Grid, การ์ดกระจกขอบ Specular Rim, สวิตช์/สไลเดอร์สปริงเด้ง, สลับโหมดมืด/สว่าง และปรับความขุ่นกระจก (`Glass Frost` 0–100%) ได้สด ๆ
- **เชื่อมต่อ MCP (Model Context Protocol)**: รองรับ Streamable HTTP (JSON-RPC 2.0 + SSE `text/event-stream`, `Mcp-Session-Id`, `initialize`, `tools/list`, `tools/call`, `resources/read`) ทั้งโหมดเสริมบริบทให้ AI และโหมดแปลตรงผ่าน MCP Tool พร้อมเข้ารหัส Bearer Token แยกต่อเซิร์ฟเวอร์
- **แก้บัค AI + Max Tokens ไม่จำกัด**: กรอง Gemini 2.5 thinking parts (`thought: true`), กู้คืนคำแปลจาก JSON ที่ถูกตัดกลางทาง, OpenAI HTTP 400 fallback (`response_format` / `max_completion_tokens`), Auto URL normalization, ทดสอบ API ด้วยค่า Draft ล่าสุดทันที และตั้งค่า **Max Tokens เท่าไหร่ก็ได้** (หรือเว้นว่าง/0 = ไม่จำกัด)
- **ตั้งค่าภาษาแอป & ภาษาแปลได้อิสระ**: เปลี่ยนภาษา UI แอปทันที (ไทย / อังกฤษ / จีนตัวย่อ / จีนตัวเต็ม / ญี่ปุ่น / ตามระบบ) และเลือกได้ทั้งภาษาต้นทางและภาษาปลายทางกว่า 12 ภาษา พร้อมปุ่มสลับภาษา (`Swap`)

---

## ความสามารถหลัก (Key Features)

### 1. Screen Capture Engine (Android MediaProjection API)
- รองรับ **Android 10 – Android 16 (API 29 – 36)** และสถาปัตยกรรม **ARM64 (`arm64-v8a`)**
- ขออนุญาตผู้ใช้ผ่านระบบ `MediaProjection` ทุกครั้ง (รองรับข้อกำหนด single-use token และการลงทะเบียน `MediaProjection.Callback` ก่อน `createVirtualDisplay()` บน Android 14–16)
- ทำงานผ่าน **Foreground Service (`foregroundServiceType="mediaProjection"`)** พร้อม Notification แสดงสถานะและปุ่ม **หยุดการทำงาน / สลับโหมดสด** ทันที
- **เคารพการป้องกันของแอปอื่น**: ไม่ข้าม `FLAG_SECURE` และจะแสดงแบนเนอร์แจ้งเตือนทันทีเมื่อตรวจพบหน้าจอที่มีการป้องกัน
- **ไม่ใช้ Accessibility Service** เพื่ออ่านหรือควบคุมแอปอื่น

### 2. OCR Intelligence (Google ML Kit Latin + Chinese)
- รองรับ **English**, **Chinese Simplified (简体中文)**, **Chinese Traditional (繁體中文)** และโหมด **Auto Detect / Mixed Language** ที่ประมวลผลร่วมกันทั้ง Latin และ Chinese Recognizer
- จัดเรียงกล่องข้อความตามลำดับการอ่านจริง (บนลงล่าง ซ้ายไปขวา)
- กรองกล่องข้อความซ้อนทับ (IoU Deduplication) และปรับความคมชัด/ขยายภาพอัตโนมัติสำหรับข้อความขนาดเล็ก (Small Text Boost)
- แจ้งเตือนเมื่อข้อความมีความมั่นใจต่ำและ **ไม่สร้างข้อความขึ้นมาเอง** เมื่ออ่านไม่ออก

### 3. Natural AI Translation Engine & Context Memory
- รองรับการแปล **English → ไทย**, **Chinese Simplified → ไทย**, **Chinese Traditional → ไทย**
- ออกแบบ Prompt ให้ปฏิบัติตาม **Translation Quality Rules ครบทั้ง 10 ข้อ** เข้าใจบริบท แสลง สำนวน ภาษาอินเทอร์เน็ต น้ำเสียงผู้พูด ประชดประชัน และวัฒนธรรม
- เลือกสไตล์การแปลได้ 5 แบบ (ค่าเริ่มต้น: **Natural**):
  - `Natural` (ภาษาพูดธรรมชาติ)
  - `Casual` (ภาษาคุยทั่วไป / แชต)
  - `Formal` (ภาษาสุภาพ)
  - `Gaming` (ภาษาเกม)
  - `Literal` (แปลตรงความหมาย)
- **Context Memory**: เก็บบริบทบทสนทนาระยะสั้น (สูงสุด 8 เทิร์น) เพื่อให้ประโยคต่อเนื่องอย่าง *"Why did you leave?"* → *"I had no choice."* แปลเชื่อมโยงกันอย่างเป็นธรรมชาติ พร้อมปุ่ม **ล้างบริบท (Clear Context)** ทุกจุด

### 4. โหมดการแปลทั้ง 2 รูปแบบ + Smart Gaming Translator
- **Mode A — Instant Floating Overlay**:
  - ปุ่มลอยลากได้ ดูดขอบอัตโนมัติ ปรับขนาด (44–76dp) และความโปร่งใสได้
  - กดแปลทั้งหน้าจอ หรือใช้ **Select Area** ลากกรอบสีฟ้าเลือกเฉพาะพื้นที่ข้อความที่ต้องการ
  - การ์ดผลแปลแสดงข้อความต้นฉบับ, คำแปลภาษาไทย, ภาษาที่ตรวจพบ, คำแปลทางเลือก, ปุ่มคัดลอก, แปลใหม่, ล้างบริบท และปิด
- **Mode B — Continuous Live Translation**:
  - ระบบซับไตเติลลอยแบบเรียลไทม์ ตรวจจับเฉพาะข้อความใหม่/เปลี่ยนแปลง ไม่แปลข้อความซ้ำ
  - ประหยัด CPU และแบตเตอรี่ด้วย **Visual Frame Change Detection**, **Text Hash Deduplication**, **LRU Cache**, **Debounce**, **Rate Limiting** และ **Stale Job Cancellation**
  - เลือกโปรไฟล์ประสิทธิภาพได้ 3 ระดับ: `Battery Saver`, `Balanced` (แนะนำ), `Performance`
- **Smart Gaming Translator**:
  - จำแนกประเภทข้อความในเกม (Dialogue, Quest, Item, Skill, Character Info, Menu, System Message)
  - พจนานุกรมคำศัพท์เกม (**Gaming Glossary** บันทึกใน Room Database) เพื่อรักษาชื่อเฉพาะและศัพท์แฟนตาซีให้สม่ำเสมอ

### 5. AI Provider System & Security
- สถาปัตยกรรม `AiTranslationProvider` แยกอิสระ รองรับ:
  - **Google Gemini API** (ส่งคีย์ผ่าน Header `x-goog-api-key`)
  - **OpenAI-Compatible API** (รองรับ OpenAI, DeepSeek, OpenRouter, Groq, Ollama/vLLM)
  - **Custom Translation / Backend Proxy Endpoint** (แนะนำสำหรับ Production เพื่อเก็บ Secret ไว้ฝั่ง Server)
- **Demo Mode แยกชัดเจนจาก API Mode**: หากยังไม่มี API Key แอปจะแสดงขั้นตอนการตั้งค่าและไม่ปลอมผลลัพธ์ว่าเป็นคำแปลจาก AI จริง
- **การปกป้อง API Key**: เข้ารหัสเก็บในเครื่องด้วย **Android Keystore (AES-256-GCM)**, ไม่ฝังคีย์ในซอร์สโค้ด, ไม่แสดงคีย์ในหน้าจอหรือ Log

### 6. Database & Premium Dark Glassmorphism UI
- บันทึกประวัติการแปลใน **Room Database** (ค้นหา, ปักดาวรายการโปรด, คัดลอก, ลบรายรายการ, ลบทั้งหมด และปิดการบันทึกได้)
- ออกแบบ UI ระดับ Premium Dark Glassmorphism (Deep Black, Dark Graphite, Electric Blue, Soft Glow) ครบทุกหน้าจอ: Dashboard, Translation, History, Settings

---

## โครงสร้างโปรเจกต์ (Project Architecture — MVVM)

```text
AIScreenTranslator/
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   └── java/com/aiscreentranslator/
│       │       ├── AiScreenTranslatorApp.kt       # Dependency Container & Runtime State Bus
│       │       ├── MainActivity.kt                # Navigation Shell & Permission Launchers
│       │       ├── domain/
│       │       │   ├── model/TranslationModels.kt # Domain models, Enums, Errors, Settings
│       │       │   ├── ocr/OcrPostProcessor.kt    # Spatial sort, Dedup, Script detect, Hashing
│       │       │   ├── capture/FrameChangeDetector.kt # Grid luma diff & FLAG_SECURE frame check
│       │       │   ├── translation/
│       │       │   │   ├── ContextMemoryManager.kt
│       │       │   │   ├── GamingGlossaryManager.kt
│       │       │   │   └── PromptBuilder.kt
│       │       │   └── live/LiveTranslationCoordinator.kt
│       │       ├── data/
│       │       │   ├── ocr/MlKitOcrEngine.kt      # ML Kit Latin + Chinese dual-pass OCR
│       │       │   ├── ai/
│       │       │   │   ├── AiTranslationProvider.kt
│       │       │   │   ├── GeminiTranslationProvider.kt
│       │       │   │   ├── OpenAiCompatibleProvider.kt
│       │       │   │   ├── CustomEndpointProvider.kt
│       │       │   │   ├── DemoTranslationProvider.kt
│       │       │   │   └── TranslationEngine.kt
│       │       │   └── local/
│       │       │       ├── db/ (AppDatabase, Entities, Daos)
│       │       │       └── preferences/ (SecureCredentialStore, SettingsRepository)
│       │       ├── service/
│       │       │   ├── PermissionHelper.kt
│       │       │   ├── ScreenCaptureManager.kt
│       │       │   ├── ScreenCapturePermissionActivity.kt
│       │       │   ├── ScreenTranslatorForegroundService.kt
│       │       │   └── overlay/
│       │       │       ├── AreaSelectionOverlayView.kt
│       │       │       └── FloatingOverlayController.kt
│       │       └── ui/
│       │           ├── theme/ (Color, Type, Theme, GlassComponents)
│       │           ├── viewmodel/TranslatorViewModel.kt
│       │           ├── dashboard/DashboardScreen.kt
│       │           ├── translate/TranslationScreen.kt
│       │           ├── history/HistoryScreen.kt
│       │           └── settings/SettingsScreen.kt
│       ├── test/        # JVM Unit Tests + MockWebServer API Integration Tests
│       └── androidTest/ # Room DB & Service State Instrumented Tests
├── gradle/libs.versions.toml
├── build.gradle.kts
└── settings.gradle.kts
```

---

## วิธีติดตั้งและ Build โปรเจกต์

### ข้อกำหนดเครื่องพัฒนา
- **Android Studio** Ladybug / Meerkat ขึ้นไป
- **JDK 17 หรือ 21**
- **Android SDK** Platform 35/36 (`compileSdk = 36`, `minSdk = 29`, `targetSdk = 35`)

### คำสั่ง Build และรันทดสอบ
```bash
# รัน Unit Tests ทั้งหมด (OCR, Prompt/Context, MockWebServer AI Providers, Live Pipeline)
./gradlew testDebugUnitTest

# Build ไฟล์ Debug APK สำหรับติดตั้งบนมือถือ Android
./gradlew assembleDebug
# ไฟล์ APK จะอยู่ที่: app/build/outputs/apk/debug/app-debug.apk

# Build และรัน Android Instrumented Tests (ต้องเชื่อมต่ออุปกรณ์/Emulator)
./gradlew assembleDebugAndroidTest
./gradlew connectedDebugAndroidTest
```

---

## วิธีตั้งค่า AI API Key เพื่อใช้งานจริง
1. เปิดแอปแล้วไปที่แท็บ **ตั้งค่า AI**
2. เลือกผู้ให้บริการที่ต้องการ:
   - **Google Gemini API**: Endpoint `https://generativelanguage.googleapis.com/v1beta`, Model แนะนำ `gemini-2.5-flash`
   - **OpenAI-Compatible API**: Endpoint `https://api.openai.com/v1/chat/completions`, Model แนะนำ `gpt-4o-mini`
   - **Custom / Backend Proxy**: ระบุ Endpoint ของ Backend Proxy ที่จัดการคีย์ฝั่งเซิร์ฟเวอร์ แล้วเปิด **Backend Proxy Mode**
3. กรอก API Key แล้วกด **บันทึกการตั้งค่า** จากนั้นกด **ทดสอบ API** เพื่อยืนยันการเชื่อมต่อ
4. กลับไปหน้า **แดชบอร์ด** อนุญาตสิทธิ์แสดงหน้าต่างลอย (Overlay) และการแจ้งเตือน แล้วกด **Start Translation**

---

## การรับประกันความเป็นส่วนตัวและความปลอดภัย
- **ไม่บันทึกภาพหน้าจออัตโนมัติ**: Bitmap จาก `MediaProjection` ถูกอ่านในหน่วยความจำและรีไซเคิลทันทีหลังจบ OCR
- **ส่งเฉพาะข้อความที่ OCR อ่านได้**: ไม่ส่งภาพหน้าจอไปยังเซิร์ฟเวอร์ AI โดยไม่จำเป็น
- **หยุดได้ทันที**: มีทั้งปุ่มหยุดในแอป, ปุ่มหยุดบนปุ่มลอย และปุ่มหยุดบน Notification
- **เข้ารหัส API Key**: ใช้ `AndroidKeyStore` AES-256-GCM และปิด Auto Backup สำหรับไฟล์ตั้งค่าและฐานข้อมูล
