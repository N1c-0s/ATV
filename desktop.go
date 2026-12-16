package main

// Petites différences entre Windows et Linux (et macOS) : navigateur de la fenêtre,
// dossier Vidéos, ouverture d'un dossier ou d'une adresse.

import (
	"bufio"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
)

// Navigateurs capables d'ouvrir une « fenêtre d'application » (--app), par ordre de préférence.
func findBrowserUnix() string {
	names := []string{"chromium", "chromium-browser", "google-chrome-stable", "google-chrome", "microsoft-edge-stable",
		"microsoft-edge", "brave-browser", "vivaldi-stable", "vivaldi", "opera"}
	if runtime.GOOS == "darwin" {
		for _, p := range []string{"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
			"/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge", "/Applications/Chromium.app/Contents/MacOS/Chromium"} {
			if _, err := os.Stat(p); err == nil {
				return p
			}
		}
	}
	for _, n := range names {
		if p, err := exec.LookPath(n); err == nil {
			return p
		}
	}
	for _, p := range []string{"/snap/bin/chromium", "/var/lib/flatpak/exports/bin/org.chromium.Chromium"} {
		if _, err := os.Stat(p); err == nil {
			return p
		}
	}
	return ""
}

// Profil de la fenêtre. Chromium en « snap » n'a pas le droit d'écrire dans ~/.config :
// on lui donne un dossier dans son propre espace.
func windowProfile(browser string) string {
	if strings.Contains(browser, "/snap/") {
		if home, err := os.UserHomeDir(); err == nil {
			d := filepath.Join(home, "snap", "chromium", "common", "tvoila-fenetre")
			os.MkdirAll(d, 0o755)
			return d
		}
	}
	return filepath.Join(appDir(), "fenetre")
}

// Dossier Vidéos de l'utilisateur (« Vidéos » sur un système en français).
func videosDir() string {
	home, _ := os.UserHomeDir()
	if runtime.GOOS == "linux" {
		if out, err := exec.Command("xdg-user-dir", "VIDEOS").Output(); err == nil {
			if d := strings.TrimSpace(string(out)); d != "" && d != home {
				return d
			}
		}
		cfg := os.Getenv("XDG_CONFIG_HOME")
		if cfg == "" {
			cfg = filepath.Join(home, ".config")
		}
		if f, err := os.Open(filepath.Join(cfg, "user-dirs.dirs")); err == nil {
			defer f.Close()
			sc := bufio.NewScanner(f)
			for sc.Scan() {
				l := strings.TrimSpace(sc.Text())
				if strings.HasPrefix(l, "XDG_VIDEOS_DIR=") {
					v := strings.Trim(strings.TrimPrefix(l, "XDG_VIDEOS_DIR="), `"`)
					v = strings.Replace(v, "$HOME", home, 1)
					if v != "" && v != home {
						return v
					}
				}
			}
		}
		if _, err := os.Stat(filepath.Join(home, "Vidéos")); err == nil {
			return filepath.Join(home, "Vidéos")
		}
	}
	if runtime.GOOS == "darwin" {
		return filepath.Join(home, "Movies")
	}
	return filepath.Join(home, "Videos")
}

// Ouvre un dossier ou une adresse avec l'application par défaut du système.
func openPath(p string) error {
	switch runtime.GOOS {
	case "windows":
		if strings.HasPrefix(p, "http") {
			return exec.Command("rundll32", "url.dll,FileProtocolHandler", p).Start()
		}
		return exec.Command("explorer", p).Start()
	case "darwin":
		return exec.Command("open", p).Start()
	default:
		return exec.Command("xdg-open", p).Start()
	}
}
