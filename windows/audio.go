package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/wailsapp/wails/v2/pkg/runtime"
)

// ======================================================
//  🎵 AUDIO OFFLINE SYSTEM — نظام الصوتيات أوفلاين
//  بنية الفولدرات:
//  ~/.sunnah_pro/audio/reciters/{reciterId}/
//      meta.json          ← قائمة السور المحملة
//      surah/001.mp3      ← السور الكاملة
//      ayah/001/001.mp3   ← الآيات الفردية
// ======================================================

// AudioMeta — ما يُحفظ في meta.json لكل قارئ
type AudioMeta struct {
	ReciterId    string            `json:"reciterId"`
	ReciterName  string            `json:"reciterName"`
	DownloadedAt string            `json:"downloadedAt"`
	Surahs       map[string]bool   `json:"surahs"`  // "001" → true
	Ayahs        map[string]bool   `json:"ayahs"`   // "001/001" → true
}

// AudioDownloadProgress — حدث التقدم المُرسل للـ Frontend
type AudioDownloadProgress struct {
	ReciterId string  `json:"reciterId"`
	Type      string  `json:"type"`      // "surah" أو "ayah"
	Key       string  `json:"key"`       // "001" أو "001/001"
	Percent   float64 `json:"percent"`
	Done      bool    `json:"done"`
	Error     string  `json:"error,omitempty"`
}

// getAudioBase — مسار الـ folder الأساسي للصوتيات
func getAudioBase() string {
	homeDir, _ := os.UserHomeDir()
	return filepath.Join(homeDir, ".sunnah_pro", "audio", "reciters")
}

// getReciterDir — مسار فولدر القارئ
func getReciterDir(reciterId string) string {
	return filepath.Join(getAudioBase(), reciterId)
}

// getMetaPath — مسار ملف meta.json للقارئ
func getMetaPath(reciterId string) string {
	return filepath.Join(getReciterDir(reciterId), "meta.json")
}

// loadMeta — يقرأ meta.json أو ينشئ واحد جديد
func loadMeta(reciterId string) AudioMeta {
	meta := AudioMeta{
		ReciterId: reciterId,
		Surahs:    make(map[string]bool),
		Ayahs:     make(map[string]bool),
	}
	data, err := os.ReadFile(getMetaPath(reciterId))
	if err != nil {
		return meta
	}
	json.Unmarshal(data, &meta)
	if meta.Surahs == nil { meta.Surahs = make(map[string]bool) }
	if meta.Ayahs == nil  { meta.Ayahs  = make(map[string]bool) }
	return meta
}

// saveMeta — يحفظ meta.json
func saveMeta(reciterId string, meta AudioMeta) {
	meta.DownloadedAt = time.Now().Format(time.RFC3339)
	data, _ := json.MarshalIndent(meta, "", "  ")
	os.WriteFile(getMetaPath(reciterId), data, 0644)
}

// downloadFile — دالة مساعدة داخلية تحمّل ملف مع ميزة استكمال التحميل (Resume)
func downloadFile(url, destPath string, onProgress func(percent float64)) error {
	tmpPath := destPath + ".tmp"
	var offset int64

	// التحقق من وجود ملف مؤقت جزئي لاستكماله
	if info, err := os.Stat(tmpPath); err == nil {
		offset = info.Size()
	}

	req, err := http.NewRequest("GET", url, nil)
	if err != nil {
		return err
	}

	if offset > 0 {
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-", offset))
	}

	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	// 200 معناها السيرفر مابيدعمش الاستكمال وبدأ من الأول
	// 206 معناها استكمال التحميل ناجح
	if resp.StatusCode == 200 {
		offset = 0
	} else if resp.StatusCode != 206 && resp.StatusCode != 200 {
		return fmt.Errorf("HTTP %d للرابط: %s", resp.StatusCode, url)
	}

	os.MkdirAll(filepath.Dir(destPath), os.ModePerm)

	flag := os.O_CREATE | os.O_WRONLY
	if offset > 0 {
		flag |= os.O_APPEND
	} else {
		flag |= os.O_TRUNC
	}

	out, err := os.OpenFile(tmpPath, flag, 0644)
	if err != nil {
		return err
	}

	total := resp.ContentLength
	if total > 0 {
		total += offset
	}

	downloaded := offset

	buf := make([]byte, 32*1024)
	for {
		n, err := resp.Body.Read(buf)
		if n > 0 {
			out.Write(buf[:n])
			downloaded += int64(n)
			if total > 0 && onProgress != nil {
				onProgress(float64(downloaded) / float64(total) * 100)
			}
		}
		if err == io.EOF {
			break
		}
		if err != nil {
			out.Close()
			return err
		}
	}
	out.Close()

	// بعد الاكتمال بنجاح، نغير اسم الملف للمسار النهائي
	return os.Rename(tmpPath, destPath)
}

// ──────────────────────────────────────────────
//  📥 1. تحميل سورة كاملة
// ──────────────────────────────────────────────

// DownloadSurahAudio — يحمّل mp3 سورة كاملة للقارئ
// reciterId: معرّف القارئ (مثلاً "Alafasy_128kbps")
// reciterName: اسمه بالعربي (للـ meta)
// surahNum: رقم السورة 1-114
// audioUrl: رابط الـ mp3 على السيرفر
func (a *App) DownloadSurahAudio(reciterId, reciterName string, surahNum int, audioUrl string) error {
	key := fmt.Sprintf("%03d", surahNum)
	destPath := filepath.Join(getReciterDir(reciterId), "surah", key+".mp3")

	// لو موجود أصلاً مش محتاجين نحمله
	if _, err := os.Stat(destPath); err == nil {
		runtime.EventsEmit(a.ctx, "audio_download_progress", AudioDownloadProgress{
			ReciterId: reciterId, Type: "surah", Key: key,
			Percent: 100, Done: true,
		})
		return nil
	}

	fmt.Printf("🎵 تحميل سورة %s للقارئ %s\n", key, reciterId)

	err := downloadFile(audioUrl, destPath, func(percent float64) {
		runtime.EventsEmit(a.ctx, "audio_download_progress", AudioDownloadProgress{
			ReciterId: reciterId, Type: "surah", Key: key,
			Percent: percent, Done: false,
		})
	})

	if err != nil {
		runtime.EventsEmit(a.ctx, "audio_download_progress", AudioDownloadProgress{
			ReciterId: reciterId, Type: "surah", Key: key,
			Percent: 0, Done: true, Error: err.Error(),
		})
		return err
	}

	// تحديث الـ meta
	meta := loadMeta(reciterId)
	meta.ReciterName = reciterName
	meta.Surahs[key] = true
	saveMeta(reciterId, meta)

	runtime.EventsEmit(a.ctx, "audio_download_progress", AudioDownloadProgress{
		ReciterId: reciterId, Type: "surah", Key: key,
		Percent: 100, Done: true,
	})

	fmt.Printf("✅ اكتملت سورة %s للقارئ %s\n", key, reciterId)
	return nil
}

// ──────────────────────────────────────────────
//  📥 2. تحميل آية واحدة (للتفسير والتلاوة)
// ──────────────────────────────────────────────

// DownloadAyahAudio — يحمّل mp3 آية واحدة
// surahNum: رقم السورة, ayahNum: رقم الآية
// audioUrl: رابط الـ mp3 (عادةً everyayah.com)
func (a *App) DownloadAyahAudio(reciterId string, surahNum, ayahNum int, audioUrl string) error {
	surahKey := fmt.Sprintf("%03d", surahNum)
	ayahKey  := fmt.Sprintf("%03d", ayahNum)
	key := surahKey + "/" + ayahKey
	destPath := filepath.Join(getReciterDir(reciterId), "ayah", surahKey, ayahKey+".mp3")

	if _, err := os.Stat(destPath); err == nil {
		return nil // موجود أصلاً
	}

	err := downloadFile(audioUrl, destPath, nil)
	if err != nil {
		return err
	}

	meta := loadMeta(reciterId)
	meta.Ayahs[key] = true
	saveMeta(reciterId, meta)
	return nil
}

// ──────────────────────────────────────────────
//  🔍 3. التحقق والحصول على المسار المحلي
// ──────────────────────────────────────────────

// GetLocalSurahPath — يرجع المسار المحلي للسورة لو محملة، وإلا ""
func (a *App) GetLocalSurahPath(reciterId string, surahNum int) string {
	key := fmt.Sprintf("%03d", surahNum)
	destPath := filepath.Join(getReciterDir(reciterId), "surah", key+".mp3")
	if _, err := os.Stat(destPath); err == nil {
		// Wails يخدم الملفات المحلية عبر بروتوكول خاص
		// نرجع المسار المطلق — سيتحوّل لـ URL في الـ JS
		return destPath
	}
	return ""
}

// GetLocalAyahPath — يرجع المسار المحلي للآية لو محملة، وإلا ""
func (a *App) GetLocalAyahPath(reciterId string, surahNum, ayahNum int) string {
	surahKey := fmt.Sprintf("%03d", surahNum)
	ayahKey  := fmt.Sprintf("%03d", ayahNum)
	destPath := filepath.Join(getReciterDir(reciterId), "ayah", surahKey, ayahKey+".mp3")
	if _, err := os.Stat(destPath); err == nil {
		return destPath
	}
	return ""
}

// GetReciterMeta — يرجع meta.json كـ JSON string
func (a *App) GetReciterMeta(reciterId string) string {
	meta := loadMeta(reciterId)
	data, err := json.Marshal(meta)
	if err != nil {
		return "{}"
	}
	return string(data)
}

// GetDownloadedSurahsCount — عدد السور المحملة للقارئ
func (a *App) GetDownloadedSurahsCount(reciterId string) int {
	meta := loadMeta(reciterId)
	return len(meta.Surahs)
}

// DeleteSurahAudio — حذف سورة من الهارد
func (a *App) DeleteSurahAudio(reciterId string, surahNum int) error {
	key := fmt.Sprintf("%03d", surahNum)
	destPath := filepath.Join(getReciterDir(reciterId), "surah", key+".mp3")

	if err := os.Remove(destPath); err != nil && !os.IsNotExist(err) {
		return err
	}

	meta := loadMeta(reciterId)
	delete(meta.Surahs, key)
	saveMeta(reciterId, meta)
	return nil
}

// DeleteReciterAudio — حذف كل ملفات قارئ بالكامل
func (a *App) DeleteReciterAudio(reciterId string) error {
	dir := getReciterDir(reciterId)
	return os.RemoveAll(dir)
}

// GetAudioStorageInfo — معلومات التخزين (عدد الملفات والحجم الكلي)
func (a *App) GetAudioStorageInfo() string {
	type StorageInfo struct {
		TotalFiles int   `json:"totalFiles"`
		TotalBytes int64 `json:"totalBytes"`
		Reciters   []struct {
			Id     string `json:"id"`
			Name   string `json:"name"`
			Surahs int    `json:"surahs"`
			Bytes  int64  `json:"bytes"`
		} `json:"reciters"`
	}

	info := StorageInfo{}
	base := getAudioBase()

	entries, err := os.ReadDir(base)
	if err != nil {
		data, _ := json.Marshal(info)
		return string(data)
	}

	for _, entry := range entries {
		if !entry.IsDir() { continue }
		reciterId := entry.Name()
		meta := loadMeta(reciterId)

		var sizeBytes int64
		filepath.Walk(filepath.Join(base, reciterId), func(p string, fi os.FileInfo, err error) error {
			if err == nil && !fi.IsDir() {
				sizeBytes += fi.Size()
				info.TotalFiles++
			}
			return nil
		})
		info.TotalBytes += sizeBytes

		info.Reciters = append(info.Reciters, struct {
			Id     string `json:"id"`
			Name   string `json:"name"`
			Surahs int    `json:"surahs"`
			Bytes  int64  `json:"bytes"`
		}{
			Id:     reciterId,
			Name:   meta.ReciterName,
			Surahs: len(meta.Surahs),
			Bytes:  sizeBytes,
		})
	}

	data, _ := json.Marshal(info)
	return string(data)
}

// ReadLocalFile — يقرأ ملف محلي ويرجعه كـ base64 string
// محمي بـ path traversal check
func (a *App) ReadLocalFile(filePath string) (string, error) {
	homeDir, _ := os.UserHomeDir()
	allowedBase := filepath.Join(homeDir, ".sunnah_pro")
	absPath, err := filepath.Abs(filePath)
	if err != nil {
		return "", fmt.Errorf("مسار غير صالح")
	}
	// أمان: الملف لازم يكون جوه allowed base
	if !strings.HasPrefix(absPath, allowedBase) {
		return "", fmt.Errorf("وصول مرفوض")
	}
	data, err := os.ReadFile(absPath)
	if err != nil {
		return "", err
	}
	return base64.StdEncoding.EncodeToString(data), nil
}

