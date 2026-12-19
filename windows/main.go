package main

import (
	"embed"

	"github.com/wailsapp/wails/v2"
	"github.com/wailsapp/wails/v2/pkg/options"
	"github.com/wailsapp/wails/v2/pkg/options/assetserver"
	"github.com/wailsapp/wails/v2/pkg/options/windows" // السطر ده ضفناه عشان نتحكم في الويندوز
)

//go:embed all:frontend
var assets embed.FS

func main() {
	// Create an instance of the app structure
	app := NewApp()

	// Create application with options
	err := wails.Run(&options.App{
		Title:  "sunnah-pro",
		Width:  1024,
		Height: 768,
		MinWidth:  800,
		MinHeight: 600,
		AssetServer: &assetserver.Options{
			Assets: assets,
		},
		BackgroundColour: &options.RGBA{R: 27, G: 38, B: 54, A: 1},
		OnStartup:        app.startup,
		Bind: []interface{}{
			app,
		},
		// التعديل: إخفاء البرنامج في الخلفية عند الإغلاق (X) بدلاً من قفله تماماً
		HideWindowOnClose: true,
		// التعديل بتاعنا هنا: بنجبر الويندوز يفتح البرنامج بحجم 80%
		Windows: &windows.Options{
			ZoomFactor: 0.8,
		},
	})

	if err != nil {
		println("Error:", err.Error())
	}
}