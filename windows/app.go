package main

import (
	"archive/zip"
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	_ "embed" // 👈 مهم جداً لدمج الملف
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"

	"github.com/go-toast/toast" // 👈 مكتبة الإشعارات
	"github.com/wailsapp/wails/v2/pkg/runtime"
)

// 👈 هنسحب ملف الـ ico بتاعك ندمجه جوه البرنامج
//go:embed build/windows/icon.ico
var appIconBytes []byte

// App struct
type App struct {
	ctx context.Context
}

// NewApp creates a new App application struct
func NewApp() *App {
	return &App{}
}

// startup is called when the app starts.
func (a *App) startup(ctx context.Context) {
	a.ctx = ctx
	a.StartAuthServer()

	// 🎵 استمع لطلبات تحميل الصوت من JS
	// JS → runtime.EventsEmit('download_surah', {reciterId, reciterName, surahNum, audioUrl})
	runtime.EventsOn(ctx, "download_surah", func(optionalData ...interface{}) {
		if len(optionalData) == 0 {
			return
		}
		data, ok := optionalData[0].(map[string]interface{})
		if !ok {
			return
		}

		reciterId, _ := data["reciterId"].(string)
		reciterName, _ := data["reciterName"].(string)
		audioUrl, _ := data["audioUrl"].(string)

		var surahNum int
		switch v := data["surahNum"].(type) {
		case float64:
			surahNum = int(v)
		case int:
			surahNum = v
		}

		if reciterId == "" || surahNum == 0 || audioUrl == "" {
			runtime.EventsEmit(ctx, "audio_download_result", map[string]interface{}{
				"ok": false, "error": "بيانات ناقصة",
			})
			return
		}

		err := a.DownloadSurahAudio(reciterId, reciterName, surahNum, audioUrl)
		if err != nil {
			runtime.EventsEmit(ctx, "audio_download_result", map[string]interface{}{
				"ok": false, "error": err.Error(),
			})
		} else {
			runtime.EventsEmit(ctx, "audio_download_result", map[string]interface{}{
				"ok": true, "surahNum": surahNum, "reciterId": reciterId,
			})
		}
	})
}

func (a *App) onBeforeClose(ctx context.Context) bool {
	// إخطار واجهة الجافاسكريبت إن المستخدم ضغط اختصار الإغلاق (زرار X)
	runtime.EventsEmit(a.ctx, "window_close_requested")
	return true // يمنع إغلاق الويندوز نهائياً بحيث يشتغل في الخلفية أو الميني بلاير
}

// 🚀 إرجاع إصدار الويندوز الحالي للفرونت إند
func (a *App) GetWindowsVersion() string {
	return "1.0.0" // 💡 غير الرقم ده لما تيجي تطلع تحديث Exe جديد
}

// --- [ كوبري تسجيل الدخول السري + خادم الصوتيات ] ---
func (a *App) StartAuthServer() {
	mux := http.NewServeMux()

	mux.HandleFunc("/auth", func(w http.ResponseWriter, r *http.Request) {
		htmlContent, err := os.ReadFile("auth-bridge.html")
		if err != nil {
			html := `<!DOCTYPE html>
			<html dir="rtl">
			<head><meta charset="utf-8"><title>المصادقة</title></head>
			<body style="background:#f8f9fa; text-align:center; padding:50px; font-family:Arial;">
				<h2>تمت المصادقة بنجاح</h2>
				<p>يمكنك إغلاق هذه النافذة والعودة للتطبيق.</p>
				<script>
					fetch('http://127.0.0.1:43210/send?url=' + encodeURIComponent(window.location.href))
						.then(() => setTimeout(() => window.close(), 1500));
				</script>
			</body>
			</html>`
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.Write([]byte(html))
			return
		}

		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(htmlContent)
	})

	mux.HandleFunc("/send", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		fullUrl := r.URL.Query().Get("url")

		runtime.WindowShow(a.ctx)
		runtime.EventsEmit(a.ctx, "supabase_auth_success", fullUrl)
		w.WriteHeader(http.StatusOK)
	})

	// 🎵 خادم الملفات الصوتية المحلية
	// URL: http://127.0.0.1:43210/audio?path=/absolute/path/to/file.mp3
	mux.HandleFunc("/audio", func(w http.ResponseWriter, r *http.Request) {
		// CORS للـ WebView
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, OPTIONS")

		if r.Method == "OPTIONS" {
			w.WriteHeader(http.StatusOK)
			return
		}

		filePath := r.URL.Query().Get("path")
		if filePath == "" {
			http.Error(w, "missing path", http.StatusBadRequest)
			return
		}

		// أمان: الملف لازم يكون جوه ~/.sunnah_pro
		homeDir, _ := os.UserHomeDir()
		allowedBase := filepath.Join(homeDir, ".sunnah_pro")
		absPath, err := filepath.Abs(filePath)
		if err != nil || !strings.HasPrefix(absPath, allowedBase) {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}

		// التحقق من وجود الملف
		info, err := os.Stat(absPath)
		if err != nil || info.IsDir() {
			http.Error(w, "not found", http.StatusNotFound)
			return
		}

		// خدمة الملف مع دعم Range requests (للسيك في الصوت)
		w.Header().Set("Content-Type", "audio/mpeg")
		w.Header().Set("Accept-Ranges", "bytes")

		f, err := os.Open(absPath)
		if err != nil {
			http.Error(w, "cannot open", http.StatusInternalServerError)
			return
		}
		defer f.Close()

		http.ServeContent(w, r, info.Name(), info.ModTime(), f)
	})

	go http.ListenAndServe("127.0.0.1:43210", mux)
}

// --- [ 1. دالة التحميل العادية للداتا ] ---
func (a *App) DownloadPackage(url string, fileName string) error {
	fmt.Printf("📥 بدأ تحميل الحزمة: %s من الرابط: %s\n", fileName, url)

	homeDir, _ := os.UserHomeDir()
	destDir := filepath.Join(homeDir, ".sunnah_pro", "data")
	os.MkdirAll(destDir, os.ModePerm)
	destPath := filepath.Join(destDir, fileName)

	resp, err := http.Get(url)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	out, err := os.Create(destPath)
	if err != nil {
		return err
	}
	defer out.Close()

	contentLength := resp.ContentLength
	if contentLength <= 0 {
		contentLength = 0
	}

	counter := &WriteCounter{
		Total: uint64(contentLength),
		App:   a,
		Name:  fileName,
		Event: "download_progress",
	}

	_, err = io.Copy(out, io.TeeReader(resp.Body, counter))

	if err == nil {
		// ✅ إرسال حدث الاكتمال للـ Frontend
		runtime.EventsEmit(a.ctx, "download_complete", map[string]interface{}{
			"name":    fileName,
			"success": true,
		})

		// 🔔 إشعار Windows ديناميكي بناءً على اسم الملف
		title, body := getDownloadNotificationText(fileName)
		go a.ShowNativeNotification(title, body)
		fmt.Printf("✅ اكتمل تحميل: %s\n", fileName)
	} else {
		// ❌ إرسال حدث الفشل
		runtime.EventsEmit(a.ctx, "download_complete", map[string]interface{}{
			"name":    fileName,
			"success": false,
			"error":   err.Error(),
		})
		fmt.Printf("❌ فشل تحميل: %s — %v\n", fileName, err)
	}

	return err
}

// getDownloadNotificationText — يعطي عنوان ورسالة مناسبة لكل نوع حزمة
func getDownloadNotificationText(fileName string) (string, string) {
	switch fileName {
	case "hadith.sunnah":
		return "اكتمل تحميل الأحاديث 🌙",
			"تم تحميل الموسوعة الحديثية وأصبحت جاهزة للعمل بدون إنترنت"
	case "tranzlet.sunnah":
		return "اكتمل تحميل الترجمات 🌍",
			"تم تحميل حزمة الترجمات وأصبحت جاهزة للعمل بدون إنترنت"
	case "tafsir.sunnah":
		return "اكتمل تحميل التفاسير 📚",
			"تم تحميل حزمة التفاسير وأصبحت جاهزة للعمل بدون إنترنت"
	case "quran.data":
		return "اكتمل تحميل بيانات القرآن 📖",
			"تم تحميل قاعدة بيانات القرآن وأصبحت جاهزة للعمل بدون إنترنت"
	default:
		return "اكتمل التحميل ✅",
			fmt.Sprintf("تم تحميل الحزمة بنجاح وأصبحت جاهزة للعمل أوفلاين")
	}
}

// 🚀 --- [ دالة التحديث الصامت للويندوز (الوحش) ] --- 🚀
func (a *App) DownloadAndInstallUpdate(url string) error {
	fmt.Printf("🔥 جاري تحميل تحديث البرنامج من: %s\n", url)

	// بنحفظ ملف التثبيت في مجلد الـ Temp عشان مياخدش مساحة على الفاضي
	// اسم فريد بالوقت — لو تحديث قديم لسه شغال مقفولش الملف الجديد
	tempDir := os.TempDir()
	exePath := filepath.Join(tempDir, fmt.Sprintf("SunnahPro_Update_%d.exe", time.Now().UnixNano()))

	resp, err := http.Get(url)
	if err != nil {
		fmt.Printf("❌ خطأ في تحميل التحديث: %v\n", err)
		return err
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		fmt.Printf("❌ فشل تحميل التحديث: HTTP %d\n", resp.StatusCode)
		return fmt.Errorf("update download failed: HTTP %d", resp.StatusCode)
	}

	out, err := os.Create(exePath)
	if err != nil {
		return err
	}

	// إعداد عداد التحميل عشان نبعت النسبة للواجهة
	contentLength := resp.ContentLength
	counter := &WriteCounter{
		Total: uint64(contentLength),
		App:   a,
		Name:  "app_update",
		Event: "update_progress", // حدث مخصص للـ Progress bar بتاع التحديث
	}

	// تحميل الملف بالكامل
	_, err = io.Copy(out, io.TeeReader(resp.Body, counter))
	out.Close() // لازم نقفل الملف قبل ما نشغله
	if err != nil {
		return err
	}

	fmt.Println("✅ تم التحميل. جاري بدء التثبيت الصامت والانتحار...")

	// 💥 تشغيل ملف الـ NSIS بوضع صامت (/S) وفصله عن البرنامج الحالي
	cmd := exec.Command("cmd", "/C", "start", exePath, "/S")
	err = cmd.Start()
	if err != nil {
		fmt.Printf("❌ فشل تشغيل المثبت: %v\n", err)
		return err
	}

	// انتحار البرنامج الحالي فوراً عشان المثبت يقدر يستبدل الملفات
	os.Exit(0)
	return nil
}

// --- [ 2. دالة قراءة وفك تشفير الداتا ] ---
func (a *App) GetJsonData(packageName string, filePathInZip string) string {
	homeDir, _ := os.UserHomeDir()
	fullPath := filepath.Join(homeDir, ".sunnah_pro", "data", packageName)

	ciphertext, err := os.ReadFile(fullPath)
	if err != nil {
		return `{"error": "ملف الداتا غير موجود"}`
	}

	key := []byte("SunnahPro_SuperSecretKey_2026!!!")
	block, _ := aes.NewCipher(key)
	gcm, _ := cipher.NewGCM(block)

	nonceSize := gcm.NonceSize()
	nonce, ciphertext := ciphertext[:nonceSize], ciphertext[nonceSize:]

	plaintext, err := gcm.Open(nil, nonce, ciphertext, nil)
	if err != nil {
		return `{"error": "فشل فك التشفير"}`
	}

	zipReader, err := zip.NewReader(bytes.NewReader(plaintext), int64(len(plaintext)))
	if err != nil {
		return `{"error": "خطأ في حزمة البيانات"}`
	}

	for _, f := range zipReader.File {
		if f.Name == filePathInZip || filepath.Base(f.Name) == filePathInZip {
			rc, err := f.Open()
			if err != nil {
				return `{"error": "فشل فتح الملف"}`
			}
			defer rc.Close()
			content, _ := io.ReadAll(rc)
			return string(content)
		}
	}

	return `{"error": "الملف مش جوه الخزنة"}`
}

func (a *App) OpenBrowser(url string) {
	runtime.BrowserOpenURL(a.ctx, url)
}

// --- [ أدوات مساعدة للتحميل ] ---
type WriteCounter struct {
	Total      uint64
	Downloaded uint64
	App        *App
	Name       string
	Event      string // عشان نقدر نبعت أحداث مختلفة
}

func (wc *WriteCounter) Write(p []byte) (int, error) {
	n := len(p)
	wc.Downloaded += uint64(n)

	if wc.Total > 0 {
		percent := int(float64(wc.Downloaded) / float64(wc.Total) * 100)
		runtime.EventsEmit(wc.App.ctx, wc.Event, map[string]interface{}{
			"name":    wc.Name,
			"percent": percent,
		})
	}

	return n, nil
}

// --- [ دالة إشعارات الويندوز ] ---
func (a *App) ShowNativeNotification(title string, message string) {
	homeDir, _ := os.UserHomeDir()
	destDir := filepath.Join(homeDir, ".sunnah_pro")
	os.MkdirAll(destDir, os.ModePerm)
	iconPath := filepath.Join(destDir, "icon.ico")

	if _, err := os.Stat(iconPath); os.IsNotExist(err) {
		os.WriteFile(iconPath, appIconBytes, 0644)
	}

	notification := toast.Notification{
		AppID:   "Sunnah Pro",
		Title:   title,
		Message: message,
		Icon:    iconPath,
	}
	notification.Push()
}

// SendNotification — دالة عامة يستدعيها الـ JS مباشرة لإرسال إشعار ويندوز
// window.go.main.App.SendNotification(title, body)
func (a *App) SendNotification(title string, body string) {
	go a.ShowNativeNotification(title, body)
}

// 🚀 --- [ دوال نافذة الأذان بحجم الموبايل في وضع الخلفية ] --- 🚀

// إظهار نافذة الأذان في وضع طولي (شبه الموبايل) وجعلها دائماً في المقدمة
func (a *App) ShowAdhanWindow() {
	// إزالة قيود الحجم الأدنى عشان نقدر نصغره لحجم موبايل
	runtime.WindowSetMinSize(a.ctx, 1, 1)
	// منع المستخدم من تغيير حجم شاشة الأذان عشان التصميم ميبوظش
	runtime.WindowSetMaxSize(a.ctx, 380, 650)
	// تعديل الحجم ليكون شبه شاشة تليفون
	runtime.WindowSetSize(a.ctx, 380, 650)

	// جعل النافذة فوق كل البرامج للفت الانتباه للأذان
	runtime.WindowSetAlwaysOnTop(a.ctx, true)
	// إظهار النافذة
	runtime.WindowShow(a.ctx)
	// تنبيه الواجهة علشان تحدد موقعها وتلغي تجميد الشاشة
	runtime.EventsEmit(a.ctx, "adhan_window_shown")
}

// إخفاء البرنامج للعمل في الخلفية فقط بدون استهلاك شريط المهام (يستخدم زر X أو زر مخصص لإخفاء الأذان)
func (a *App) HideAppToBackground() {
	// إيقاف الواجهة لتوفير 100% من استهلاك المعالج وكارت الشاشة
	runtime.EventsEmit(a.ctx, "app_hidden")

	// إعادة قيود الحجم الأصلي
	runtime.WindowSetMinSize(a.ctx, 800, 600)
	// إلغاء الحد الأقصى للحجم
	runtime.WindowSetMaxSize(a.ctx, 0, 0)
	// إعادة حجم النافذة للوضع الافتراضي
	runtime.WindowSetSize(a.ctx, 1024, 768)
	// إلغاء وضع "دائماً في المقدمة"
	runtime.WindowSetAlwaysOnTop(a.ctx, false)
	// إخفاء النافذة تماماً لتصبح شغالة فقط في الـ Task Manager
	runtime.WindowHide(a.ctx)
}

// استعادة التطبيق من الخلفية للواجهة العادية
func (a *App) RestoreAppFromBackground() {
	// تفعيل الواجهة مجدداً
	runtime.EventsEmit(a.ctx, "app_restored")

	// إعادة قيود الحجم الأصلي
	runtime.WindowSetMinSize(a.ctx, 800, 600)
	// إلغاء الحد الأقصى للحجم
	runtime.WindowSetMaxSize(a.ctx, 0, 0)
	// إعادة حجم النافذة للوضع الافتراضي
	runtime.WindowSetSize(a.ctx, 1024, 768)
	// التوسيط
	runtime.WindowCenter(a.ctx)
	// إلغاء وضع "دائماً في المقدمة"
	runtime.WindowSetAlwaysOnTop(a.ctx, false)
	// العرض مجدداً
	runtime.WindowShow(a.ctx)
}

// تصغير النافذة لمشغل الأذان المصغر في الزاوية اليمنى
func (a *App) SwitchToMiniPlayerWindow() {
	runtime.WindowSetMinSize(a.ctx, 1, 1)
	runtime.WindowSetMaxSize(a.ctx, 320, 90)
	runtime.WindowSetSize(a.ctx, 320, 90)
	runtime.WindowSetAlwaysOnTop(a.ctx, true)
	runtime.WindowShow(a.ctx)
	// إشعار الجافاسكريبت لتعديل موقعه للزاوية اليمنى
	runtime.EventsEmit(a.ctx, "mini_player_shown")
}
