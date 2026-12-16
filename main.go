// TVoilà — lecteur IPTV pour Windows, avec enregistrement des flux.
// Créé par N1c-0s.
// Un seul fichier source, bibliothèque standard Go uniquement.
//
// Fonctionnement : l'application lance un petit serveur local (127.0.0.1)
// qui sert l'interface, relaie les flux (ce qui évite les blocages du
// navigateur) et enregistre les flux sur le disque. L'interface s'affiche
// dans une fenêtre d'application Microsoft Edge (déjà présent sur Windows).
package main

import (
	"bufio"
	"context"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

//go:embed web/*
var webFiles embed.FS

// Remplacée à la compilation (-ldflags "-X main.version=…").
var version = "dev"

// ---------------------------------------------------------------- config

// Config : réglages de l'interface (comptes, favoris, catégories masquées…),
// conservés tels quels ; seul le User-Agent est lu par le moteur.
type Config map[string]any

const defaultUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

var (
	cfgMu   sync.Mutex
	cfg     = Config{"userAgent": defaultUA, "favs": []any{}}
	cfgPath string
)

func appDir() string {
	d, err := os.UserConfigDir()
	if err != nil {
		d = "."
	}
	nd := filepath.Join(d, "TVoila")
	// Reprise des réglages de l'ancienne version (MonIPTV) au premier lancement.
	if _, err := os.Stat(nd); os.IsNotExist(err) {
		os.Rename(filepath.Join(d, "MonIPTV"), nd)
	}
	d = nd
	os.MkdirAll(d, 0o755)
	return d
}

func loadConfig() {
	cfgPath = filepath.Join(appDir(), "config.json")
	if b, err := os.ReadFile(cfgPath); err == nil {
		var c Config
		if json.Unmarshal(b, &c) == nil && c != nil {
			cfg = c
		}
	}
	if ua, _ := cfg["userAgent"].(string); ua == "" {
		cfg["userAgent"] = defaultUA
	}
}

func saveConfig() {
	b, _ := json.MarshalIndent(cfg, "", "  ")
	os.WriteFile(cfgPath, b, 0o600)
}

func userAgent() string {
	cfgMu.Lock()
	defer cfgMu.Unlock()
	ua, _ := cfg["userAgent"].(string)
	if ua == "" {
		return defaultUA
	}
	return ua
}

// ---------------------------------------------------------------- HTTP client

var client = &http.Client{
	Transport: &http.Transport{
		Proxy:                 http.ProxyFromEnvironment,
		DialContext:           (&net.Dialer{Timeout: 15 * time.Second}).DialContext,
		ResponseHeaderTimeout: 25 * time.Second,
		MaxIdleConnsPerHost:   8,
	},
}

func get(ctx context.Context, u string, hdr http.Header) (*http.Response, error) {
	if isStalker(u) { // portail MAC : on demande d'abord le lien de lecture
		real, err := realURL(ctx, u)
		if err != nil {
			return nil, err
		}
		u = real
	}
	req, err := http.NewRequestWithContext(ctx, "GET", u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", userAgent())
	for _, k := range []string{"Range"} {
		if v := hdr.Get(k); v != "" {
			req.Header.Set(k, v)
		}
	}
	return client.Do(req)
}

// ---------------------------------------------------------------- HLS helpers

var uriAttr = regexp.MustCompile(`URI="([^"]+)"`)

func resolve(base *url.URL, ref string) string {
	r, err := url.Parse(strings.TrimSpace(ref))
	if err != nil {
		return ref
	}
	return base.ResolveReference(r).String()
}

// Réécrit une playlist HLS pour que tous les segments passent par le relais local.
func rewriteM3U8(body string, base *url.URL, prefix string) string {
	var sb strings.Builder
	for _, line := range strings.Split(body, "\n") {
		l := strings.TrimRight(line, "\r")
		t := strings.TrimSpace(l)
		switch {
		case t == "":
			sb.WriteString(l)
		case strings.HasPrefix(t, "#"):
			sb.WriteString(uriAttr.ReplaceAllStringFunc(l, func(m string) string {
				inner := uriAttr.FindStringSubmatch(m)[1]
				return `URI="` + prefix + url.QueryEscape(resolve(base, inner)) + `"`
			}))
		default:
			sb.WriteString(prefix + url.QueryEscape(resolve(base, t)))
		}
		sb.WriteString("\n")
	}
	return sb.String()
}

func looksLikeM3U8(u, ctype string, peek []byte) bool {
	ct := strings.ToLower(ctype)
	return strings.Contains(ct, "mpegurl") ||
		strings.HasSuffix(strings.ToLower(strings.SplitN(u, "?", 2)[0]), ".m3u8") ||
		strings.HasPrefix(string(peek), "#EXTM3U")
}

// ---------------------------------------------------------------- relais (proxy)

func handleProxy(w http.ResponseWriter, r *http.Request) { proxyWith(w, r, "/proxy?u=") }

// proxyWith relaie un flux ; prefix est l'adresse locale donnée aux segments HLS.
func proxyWith(w http.ResponseWriter, r *http.Request, prefix string) {
	target := r.URL.Query().Get("u")
	if !strings.HasPrefix(target, "http://") && !strings.HasPrefix(target, "https://") {
		http.Error(w, "adresse invalide", 400)
		return
	}
	resp, err := get(r.Context(), target, r.Header)
	if err != nil {
		http.Error(w, err.Error(), 502)
		return
	}
	defer resp.Body.Close()

	br := bufio.NewReaderSize(resp.Body, 64*1024)
	peek, _ := br.Peek(7)
	if looksLikeM3U8(target, resp.Header.Get("Content-Type"), peek) {
		b, _ := io.ReadAll(io.LimitReader(br, 20<<20))
		out := rewriteM3U8(string(b), resp.Request.URL, prefix)
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "no-cache")
		w.WriteHeader(resp.StatusCode)
		io.WriteString(w, out)
		return
	}
	for _, k := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"} {
		if v := resp.Header.Get(k); v != "" {
			w.Header().Set(k, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	flusher, _ := w.(http.Flusher)
	buf := make([]byte, 64*1024)
	for {
		n, err := br.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				return
			}
			if flusher != nil {
				flusher.Flush()
			}
		}
		if err != nil {
			return
		}
	}
}

// ---------------------------------------------------------------- enregistrements

type Recording struct {
	ID      int64  `json:"id"`
	Name    string `json:"name"`
	Path    string `json:"path"`
	Bytes   int64  `json:"bytes"`
	Running bool   `json:"running"`
	Error   string `json:"error"`
	Started string `json:"started"`
	cancel  context.CancelFunc
}

var (
	recMu  sync.Mutex
	recs   []*Recording
	recSeq int64
)

func recordDir() string {
	d := filepath.Join(videosDir(), "TVoila")
	os.MkdirAll(d, 0o755)
	return d
}

var badChars = regexp.MustCompile(`[^\p{L}\p{N} ._-]+`)

func safeName(s string) string {
	s = strings.TrimSpace(badChars.ReplaceAllString(s, " "))
	if len(s) > 60 {
		s = s[:60]
	}
	if s == "" {
		s = "flux"
	}
	return s
}

type counter struct {
	w io.Writer
	n *int64
}

func (c counter) Write(p []byte) (int, error) {
	n, err := c.w.Write(p)
	atomic.AddInt64(c.n, int64(n))
	return n, err
}

func startRecording(name, src string) *Recording {
	ext := ".ts"
	low := strings.ToLower(strings.SplitN(src, "?", 2)[0])
	for _, e := range []string{".mp4", ".mkv", ".avi", ".mov", ".webm"} {
		if strings.HasSuffix(low, e) {
			ext = e
		}
	}
	file := filepath.Join(recordDir(), safeName(name)+" "+time.Now().Format("2006-01-02 15h04m05")+ext)
	ctx, cancel := context.WithCancel(context.Background())
	rec := &Recording{ID: atomic.AddInt64(&recSeq, 1), Name: name, Path: file, Running: true,
		Started: time.Now().Format("15:04"), cancel: cancel}
	recMu.Lock()
	recs = append([]*Recording{rec}, recs...)
	recMu.Unlock()

	go func() {
		err := record(ctx, src, file, &rec.Bytes)
		recMu.Lock()
		rec.Running = false
		if err != nil && !errors.Is(err, context.Canceled) {
			rec.Error = err.Error()
		}
		recMu.Unlock()
	}()
	return rec
}

func record(ctx context.Context, src, file string, n *int64) error {
	f, err := os.Create(file)
	if err != nil {
		return err
	}
	defer f.Close()
	out := counter{f, n}

	resp, err := get(ctx, src, http.Header{})
	if err != nil {
		return err
	}
	br := bufio.NewReaderSize(resp.Body, 64*1024)
	peek, _ := br.Peek(7)
	if !looksLikeM3U8(src, resp.Header.Get("Content-Type"), peek) {
		// Flux direct (TS, MP4…) : copie simple jusqu'à la fin ou l'arrêt.
		defer resp.Body.Close()
		if resp.StatusCode >= 400 {
			return fmt.Errorf("le serveur a répondu %s", resp.Status)
		}
		_, err = io.Copy(out, br)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return err
	}
	body, _ := io.ReadAll(br)
	resp.Body.Close()
	return recordHLS(ctx, string(body), resp.Request.URL, out)
}

// Télécharge les segments HLS dans l'ordre et les met bout à bout.
func recordHLS(ctx context.Context, body string, base *url.URL, out io.Writer) error {
	// Playlist « maître » : on prend la meilleure qualité.
	if strings.Contains(body, "#EXT-X-STREAM-INF") {
		best, bestBW := "", -1
		lines := strings.Split(body, "\n")
		bwRe := regexp.MustCompile(`BANDWIDTH=(\d+)`)
		for i, l := range lines {
			if strings.HasPrefix(l, "#EXT-X-STREAM-INF") {
				bw := 0
				if m := bwRe.FindStringSubmatch(l); m != nil {
					fmt.Sscan(m[1], &bw)
				}
				for j := i + 1; j < len(lines); j++ {
					t := strings.TrimSpace(lines[j])
					if t != "" && !strings.HasPrefix(t, "#") {
						if bw > bestBW {
							best, bestBW = resolve(base, t), bw
						}
						break
					}
				}
			}
		}
		if best == "" {
			return errors.New("playlist HLS sans flux")
		}
		u, _ := url.Parse(best)
		base, body = u, ""
	}

	seen := map[string]bool{}
	var order []string
	for {
		if body == "" {
			resp, err := get(ctx, base.String(), http.Header{})
			if err != nil {
				return err
			}
			b, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			base, body = resp.Request.URL, string(b)
		}
		if strings.Contains(body, "#EXT-X-KEY") && !strings.Contains(body, "METHOD=NONE") {
			return errors.New("ce flux est chiffré, il ne peut pas être enregistré")
		}
		target := 6.0
		if m := regexp.MustCompile(`#EXT-X-TARGETDURATION:(\d+)`).FindStringSubmatch(body); m != nil {
			fmt.Sscan(m[1], &target)
		}
		// Segment d'initialisation éventuel (fMP4).
		if m := regexp.MustCompile(`#EXT-X-MAP:.*URI="([^"]+)"`).FindStringSubmatch(body); m != nil {
			u := resolve(base, m[1])
			if !seen[u] {
				seen[u] = true
				if err := copySegment(ctx, u, out); err != nil {
					return err
				}
			}
		}
		for _, l := range strings.Split(body, "\n") {
			t := strings.TrimSpace(l)
			if t == "" || strings.HasPrefix(t, "#") {
				continue
			}
			u := resolve(base, t)
			if seen[u] {
				continue
			}
			seen[u] = true
			order = append(order, u)
			if len(order) > 2000 { // évite que la mémoire grossisse indéfiniment
				delete(seen, order[0])
				order = order[1:]
			}
			if err := copySegment(ctx, u, out); err != nil {
				if ctx.Err() != nil {
					return ctx.Err()
				}
				continue // un segment raté n'arrête pas l'enregistrement
			}
		}
		if strings.Contains(body, "#EXT-X-ENDLIST") {
			return nil // vidéo à la demande terminée
		}
		body = ""
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(time.Duration(target/2*1000) * time.Millisecond):
		}
	}
}

func copySegment(ctx context.Context, u string, out io.Writer) error {
	resp, err := get(ctx, u, http.Header{})
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return fmt.Errorf("segment : %s", resp.Status)
	}
	_, err = io.Copy(out, resp.Body)
	return err
}

// ---------------------------------------------------------------- API

// Messages d'erreur compréhensibles.
func friendly(err error) string {
	e := strings.ToLower(err.Error())
	switch {
	case strings.Contains(e, "no such host"):
		return "serveur introuvable (vérifie l'adresse)"
	case strings.Contains(e, "connection refused"):
		return "le serveur refuse la connexion (vérifie le port)"
	case strings.Contains(e, "timeout") || strings.Contains(e, "deadline"):
		return "le serveur ne répond pas (délai dépassé)"
	case strings.Contains(e, "certificate") || strings.Contains(e, "tls"):
		return "problème de certificat HTTPS, essaie avec http://"
	case strings.Contains(e, "unsupported protocol") || strings.Contains(e, "invalid"):
		return "adresse invalide"
	case strings.Contains(e, "connection reset") || strings.Contains(e, "eof"):
		return "le serveur a coupé la connexion"
	}
	return "connexion impossible (" + err.Error() + ")"
}

func friendlyStatus(code int) string {
	switch {
	case code == 401 || code == 403:
		return fmt.Sprintf("accès refusé par le serveur (code %d) : identifiants, abonnement expiré ou trop de connexions", code)
	case code == 404:
		return "adresse introuvable sur le serveur (code 404)"
	case code == 512 || code == 513 || code == 884:
		return fmt.Sprintf("le fournisseur bloque cette connexion (code %d)", code)
	case code >= 500:
		return fmt.Sprintf("le serveur du fournisseur a un problème (code %d)", code)
	}
	return fmt.Sprintf("le serveur a répondu avec le code %d", code)
}

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(v)
}

func readJSON(r *http.Request, v any) error {
	return json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(v)
}

var lastPing atomic.Int64

func api(mux *http.ServeMux) {
	mux.HandleFunc("/api/info", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, map[string]string{"platform": runtime.GOOS, "version": version, "author": "N1c-0s"})
	})
	mux.HandleFunc("/api/ping", func(w http.ResponseWriter, r *http.Request) {
		lastPing.Store(time.Now().Unix())
	})
	mux.HandleFunc("/api/config", func(w http.ResponseWriter, r *http.Request) {
		cfgMu.Lock()
		defer cfgMu.Unlock()
		if r.Method == "POST" {
			var c Config
			if err := readJSON(r, &c); err != nil {
				http.Error(w, err.Error(), 400)
				return
			}
			if c == nil {
				c = Config{}
			}
			if ua, _ := c["userAgent"].(string); ua == "" {
				c["userAgent"] = defaultUA
			}
			cfg = c
			saveConfig()
		}
		writeJSON(w, cfg)
	})
	mux.HandleFunc("/api/playlist", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ URL string }
		if readJSON(r, &p) != nil || p.URL == "" {
			http.Error(w, "adresse manquante", 400)
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 3*time.Minute)
		defer cancel()
		resp, err := get(ctx, p.URL, http.Header{})
		if err != nil {
			http.Error(w, friendly(err), 502)
			return
		}
		defer resp.Body.Close()
		if resp.StatusCode >= 400 {
			http.Error(w, friendlyStatus(resp.StatusCode), 502)
			return
		}
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		if resp.ContentLength > 0 {
			w.Header().Set("X-Total", fmt.Sprint(resp.ContentLength))
		}
		flusher, _ := w.(http.Flusher)
		buf := make([]byte, 256*1024)
		var total int64
		for total < 300<<20 {
			n, err := resp.Body.Read(buf)
			if n > 0 {
				w.Write(buf[:n])
				total += int64(n)
				if flusher != nil {
					flusher.Flush()
				}
			}
			if err != nil {
				return
			}
		}
	})
	mux.HandleFunc("/api/record/start", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ Name, URL string }
		if readJSON(r, &p) != nil || p.URL == "" {
			http.Error(w, "flux manquant", 400)
			return
		}
		writeJSON(w, startRecording(p.Name, p.URL))
	})
	mux.HandleFunc("/api/record/stop", func(w http.ResponseWriter, r *http.Request) {
		var p struct{ ID int64 }
		readJSON(r, &p)
		recMu.Lock()
		for _, rc := range recs {
			if rc.ID == p.ID {
				rc.cancel()
			}
		}
		recMu.Unlock()
	})
	mux.HandleFunc("/api/record/list", func(w http.ResponseWriter, r *http.Request) {
		recMu.Lock()
		out := make([]Recording, 0, len(recs))
		for _, rc := range recs {
			c := *rc
			c.Bytes = atomic.LoadInt64(&rc.Bytes)
			c.cancel = nil
			out = append(out, c)
		}
		recMu.Unlock()
		writeJSON(w, out)
	})
	mux.HandleFunc("/api/openfolder", func(w http.ResponseWriter, r *http.Request) {
		openPath(recordDir())
	})
}

func activeRecordings() bool {
	recMu.Lock()
	defer recMu.Unlock()
	for _, rc := range recs {
		if rc.Running {
			return true
		}
	}
	return false
}

// ---------------------------------------------------------------- fenêtre

func findBrowser() string {
	if runtime.GOOS != "windows" {
		return findBrowserUnix()
	}
	var c []string
	for _, env := range []string{"ProgramFiles(x86)", "ProgramFiles", "LocalAppData"} {
		if d := os.Getenv(env); d != "" {
			c = append(c,
				filepath.Join(d, `Microsoft\Edge\Application\msedge.exe`),
				filepath.Join(d, `Google\Chrome\Application\chrome.exe`))
		}
	}
	for _, p := range c {
		if _, err := os.Stat(p); err == nil {
			return p
		}
	}
	return ""
}

// Ouvre la fenêtre de l'application et attend qu'elle soit fermée.
func openWindow(addr string) {
	if browser := findBrowser(); browser != "" {
		cmd := exec.Command(browser,
			"--app="+addr,
			"--user-data-dir="+windowProfile(browser),
			"--class=TVoila", // Linux : regroupe la fenêtre avec l'icône du raccourci
			"--window-size=1360,840",
			"--no-first-run", "--no-default-browser-check",
			"--autoplay-policy=no-user-gesture-required",
			"--disable-features=msEdgeSidebarV2,msHubApps,Translate",
		)
		if cmd.Start() == nil {
			cmd.Wait()
			return
		}
	}
	// Pas d'Edge/Chrome : on ouvre le navigateur par défaut.
	if runtime.GOOS == "windows" {
		exec.Command("rundll32", "url.dll,FileProtocolHandler", addr).Start()
	} else if err := openPath(addr); err != nil {
		fmt.Println("Ouvrez", addr)
	}
}

func main() {
	loadConfig()

	// Une seule copie de TVoilà à la fois : si elle tourne déjà (par exemple en
	// arrière-plan pour un enregistrement programmé), on rouvre simplement sa fenêtre.
	instFile := filepath.Join(appDir(), "instance.txt")
	if b, err := os.ReadFile(instFile); err == nil {
		old := "http://" + strings.TrimSpace(string(b)) + "/"
		c := http.Client{Timeout: 1500 * time.Millisecond}
		if resp, err := c.Get(old + "api/info"); err == nil {
			resp.Body.Close()
			if resp.StatusCode == 200 {
				openWindow(old)
				return
			}
		}
	}

	loadResume()
	loadSchedules()

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		panic(err)
	}
	addr := "http://" + ln.Addr().String() + "/"
	os.WriteFile(instFile, []byte(ln.Addr().String()), 0o600)
	defer os.Remove(instFile)

	mux := http.NewServeMux()
	sub, _ := fs.Sub(webFiles, "web")
	mux.Handle("/", http.FileServer(http.FS(sub)))
	mux.HandleFunc("/proxy", handleProxy)
	api(mux)
	ffAPI(mux)
	resumeAPI(mux)
	scheduleAPI(mux)
	castAPI(mux)
	diagAPI(mux)
	stalkerAPI(mux)

	// Protection : seules les requêtes venant de notre propre fenêtre sont acceptées.
	host := ln.Addr().String()
	guard := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Host != host {
			http.Error(w, "interdit", 403)
			return
		}
		if o := r.Header.Get("Origin"); o != "" && o != "http://"+host {
			http.Error(w, "interdit", 403)
			return
		}
		mux.ServeHTTP(w, r)
	})
	go http.Serve(ln, guard)

	lastPing.Store(time.Now().Unix())
	openWindow(addr)
	waitForPings()
}

// Après la fermeture de la fenêtre, TVoilà reste en arrière-plan tant qu'un
// enregistrement est en cours ou programmé, puis se ferme toute seule.
func waitForPings() {
	for {
		time.Sleep(10 * time.Second)
		if time.Since(time.Unix(lastPing.Load(), 0)) > 3*time.Minute && !activeRecordings() && !hasPendingSchedules() && !castActive() {
			return
		}
	}
}

// Une TV regarde quelque chose via TVoilà : on reste actif.
func castActive() bool {
	cast.Lock()
	defer cast.Unlock()
	return cast.on && time.Since(cast.lastSeen) < time.Minute && cast.play != nil
}
